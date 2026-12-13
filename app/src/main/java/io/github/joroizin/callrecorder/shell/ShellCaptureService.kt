package io.github.joroizin.callrecorder.shell

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.system.exitProcess

/**
 * The only code of this app that runs with elevated privileges, and only when the user turned on
 * "high quality recording" and Shizuku is running.
 *
 * Shizuku starts this class in a separate process as the ADB shell user (UID 2000). Unlike an
 * ordinary app, the shell user holds CAPTURE_AUDIO_OUTPUT, so it may open the call audio sources
 * (VOICE_UPLINK / VOICE_DOWNLINK / VOICE_CALL) and read the call itself instead of the
 * microphone. That is the same route scrcpy uses to capture device audio over adb. Internet
 * calls have no such sources; for those see [PlaybackCapture].
 *
 * The process does one thing: read PCM from those sources and write it into a pipe. It touches no
 * files, opens no sockets and keeps nothing; it exits when the app lets go of it.
 */
class ShellCaptureService(context: Context?) : IShellCapture.Stub() {

    /** Used by Shizuku versions that do not pass a context. */
    @Suppress("unused")
    constructor() : this(null)

    private class Capture(
        val format: CaptureStream.Format,
        val records: List<AudioRecord>,
        val playback: PlaybackCapture? = null,
    ) {
        /** The write end of the pipe, so that stopping can close it even if the pump is stuck. */
        @Volatile
        var out: OutputStream? = null
    }

    internal val shellContext: Context? = (context ?: systemContext())?.let { ShellContext(it) }
    private val lock = Any()
    private var capture: Capture? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var error: String? = null

    /**
     * The app calls this from its own process, and for the length of that call Android treats
     * this thread as acting for the app: permission checks made "for the caller" are answered
     * for the app, which holds none of the shell's permissions. The audio policy behind
     * [PlaybackCapture] makes such a check before it hands out its recorder, and gave none.
     * So the capture is opened under this process's own identity. The service is only ever
     * handed to this app.
     */
    override fun start(mode: Int): ParcelFileDescriptor? {
        val caller = Binder.clearCallingIdentity()
        try {
            return synchronized(lock) { open(mode) }
        } finally {
            Binder.restoreCallingIdentity(caller)
        }
    }

    private fun open(mode: Int): ParcelFileDescriptor? {
        stopLocked()
        error = null
        val context = shellContext ?: return fail("no context in the capture process")
        val opened = (if (mode == CaptureStream.MODE_INTERNET) openInternet(context) else openPhone(context))
            ?: return null
        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: IOException) {
            close(opened)
            return fail("pipe: $e")
        }
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        opened.out = out
        capture = opened
        running = true
        thread = Thread({ pump(opened, out) }, "ShellCapture").apply { start() }
        Log.i(TAG, "capturing mode $mode, ${opened.format.describe}, as uid ${Process.myUid()}")
        return pipe[0]
    }

    override fun stop() = synchronized(lock) { stopLocked() }

    override fun lastError(): String? = error

    override fun destroy() {
        try {
            stop()
        } finally {
            exitProcess(0)
        }
    }

    private fun fail(message: String): ParcelFileDescriptor? {
        error = message
        Log.w(TAG, message)
        return null
    }

    private fun stopLocked() {
        running = false
        val current = capture
        // The phone delivers no call audio while no call is connected, so the pump can be parked
        // in read() indefinitely. Stopping the recorders wakes it up.
        current?.records?.forEach { r -> runCatching { r.stop() } }
        thread?.let { t ->
            try {
                t.join(2_000)
            } catch (_: InterruptedException) {
            }
        }
        // Whatever the pump is doing, the app must see the end of the stream now, and the phone's
        // audio routing must be back to normal.
        runCatching { current?.out?.close() }
        current?.playback?.close()
        thread = null
        capture = null
    }

    // ---- opening the call audio --------------------------------------------------------------

    /**
     * Prefers the two directions of the call as separate streams, so each side can be levelled
     * on its own, and falls back to the phone's own mix of both. A high sample rate is tried
     * first: it costs nothing when the call is narrowband and keeps the extra bandwidth of
     * HD-voice calls when the phone provides it.
     */
    private fun openPhone(context: Context): Capture? {
        var lastFailure = "no capture configuration worked"
        for (split in booleanArrayOf(true, false)) {
            for (rate in SAMPLE_RATES) {
                val sources = if (split) {
                    intArrayOf(MediaRecorder.AudioSource.VOICE_UPLINK, MediaRecorder.AudioSource.VOICE_DOWNLINK)
                } else {
                    intArrayOf(MediaRecorder.AudioSource.VOICE_CALL)
                }
                val records = ArrayList<AudioRecord>()
                try {
                    for (source in sources) records += record(context, source, rate)
                    val layout = if (split) CaptureStream.LAYOUT_SPLIT else CaptureStream.LAYOUT_MIXED
                    return Capture(CaptureStream.Format(rate, records.size, layout), records)
                } catch (e: Exception) {
                    lastFailure = "${if (split) "uplink+downlink" else "voice call"} @ $rate Hz: $e"
                    Log.w(TAG, lastFailure)
                    records.forEach { release(it) }
                }
            }
        }
        fail(lastFailure)
        return null
    }

    /**
     * An internet call: your side from the microphone, the other side from what the calling app
     * plays. The voice-communication microphone source is tried first because it is the one the
     * calling app itself uses, with the echo of the other person already removed.
     *
     * The calling app has the microphone open at the same time, see [record] for how the two
     * are kept from getting in each other's way.
     */
    private fun openInternet(context: Context): Capture? {
        val rate = PLAYBACK_SAMPLE_RATE
        val playback = try {
            PlaybackCapture.open(context, rate)
        } catch (e: Throwable) {
            fail("playback capture: $e")
            return null
        }
        var lastFailure: Exception? = null
        for (source in MIC_SOURCES) {
            try {
                val mic = record(context, source, rate, microphone = true)
                return Capture(CaptureStream.Format(rate, 2, CaptureStream.LAYOUT_SPLIT), listOf(mic, playback.record), playback)
            } catch (e: Exception) {
                lastFailure = e
                Log.w(TAG, "microphone source $source: $e")
            }
        }
        release(playback.record)
        playback.close()
        fail("microphone: $lastFailure")
        return null
    }

    private fun close(capture: Capture) {
        capture.records.forEach { release(it) }
        capture.playback?.close()
    }

    /**
     * @param microphone the source is a microphone, which the calling app is recording as well.
     * When several recorders want the microphone, Android lets only one "privacy sensitive"
     * recorder hear it and feeds the others silence, and a recorder of the voice-communication
     * source counts as privacy sensitive unless it says otherwise. Left at that, this recorder
     * and the calling app's compete: either the other person stops hearing you, or your side of
     * the recording is silent. Declared not privacy sensitive, it records next to the calling
     * app, which the shell user is allowed to do. The call audio sources do not take the setting.
     */
    @SuppressLint("MissingPermission") // held by the shell user, not by the app
    private fun record(context: Context, source: Int, rate: Int, microphone: Boolean = false): AudioRecord {
        val minBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBytes > 0) { "rate not supported" }
        val record = AudioRecord.Builder()
            .setContext(context)
            .setAudioSource(source)
            .apply { if (microphone) setPrivacySensitive(false) }
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBytes * 4, rate)) // at least 0.5 s
            .build()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "not initialized" }
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "did not start" }
        } catch (e: Exception) {
            release(record)
            throw e
        }
        return record
    }

    private fun release(record: AudioRecord) {
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    // ---- streaming ---------------------------------------------------------------------------

    private fun pump(capture: Capture, out: OutputStream) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val records = capture.records
        val channels = records.size
        val block = capture.format.sampleRate / 50 // 20 ms
        val samples = Array(channels) { ShortArray(block) }
        val bytes = ByteBuffer.allocate(block * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        try {
            out.write(CaptureStream.header(capture.format))
            while (running) {
                var frames = block
                for (c in 0 until channels) {
                    val n = records[c].read(samples[c], 0, block)
                    if (n < 0) {
                        if (running) error = "AudioRecord.read returned $n"
                        return
                    }
                    frames = min(frames, n)
                }
                if (frames == 0) continue
                bytes.clear()
                for (i in 0 until frames) {
                    for (c in 0 until channels) bytes.putShort(samples[c][i])
                }
                out.write(bytes.array(), 0, frames * channels * 2)
            }
        } catch (_: IOException) {
            // The app closed its end of the pipe: nothing left to do.
        } catch (e: Exception) {
            error = e.toString()
            Log.w(TAG, "capture failed", e)
        } finally {
            close(capture)
            runCatching { out.close() }
        }
    }

    /**
     * Android attributes an audio capture to a (uid, package) pair and rejects pairs that do not
     * belong together. The context Shizuku provides names this app's package, which does not
     * match the shell UID the process runs as, so capture is attributed to the shell itself.
     */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        private val uid = Process.myUid()

        // Shizuku can also be started with root instead of adb; that route is untested.
        private val owner = if (uid == Process.ROOT_UID) "root" else "com.android.shell"

        override fun getPackageName(): String = owner

        override fun getOpPackageName(): String = owner

        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(uid).setPackageName(owner).build()

        // Android 14+: the default (non-virtual) device.
        override fun getDeviceId(): Int = 0

        override fun getApplicationContext(): Context = this
    }

    private companion object {
        const val TAG = "CallRecShell"
        val SAMPLE_RATES = intArrayOf(48_000, 16_000)

        /** The most Android allows for a privileged playback capture. */
        const val PLAYBACK_SAMPLE_RATE = 16_000
        val MIC_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )

        /** The process is started by app_process, not as an app, so it has no context of its own. */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        fun systemContext(): Context? = try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val current = activityThread.getMethod("currentActivityThread").invoke(null)
                ?: activityThread.getMethod("systemMain").invoke(null)
            activityThread.getMethod("getSystemContext").invoke(current) as? Context
        } catch (e: Exception) {
            Log.w(TAG, "no system context", e)
            null
        }
    }
}
