package io.github.joroizin.callrecorder.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import io.github.joroizin.callrecorder.data.Boost
import io.github.joroizin.callrecorder.data.DiagLog
import java.io.File
import kotlin.math.log10
import kotlin.math.max

/**
 * Captures the microphone with the VOICE_RECOGNITION source and writes an .m4a file.
 *
 * VOICE_RECOGNITION is not a stylistic choice: besides HOTWORD (system-only) it is the single
 * audio source that Android's AudioPolicyService leaves un-silenced for an accessibility service
 * while a call is active. Any other source records digital silence during a call.
 */
class CallRecorder(
    private val context: Context,
    private val file: File,
    private val boost: Boost,
    private val bitrate: Int,
) {
    data class Result(
        val durationMs: Long,
        /** 0..100: how much of the recording Android reported as silenced by policy. */
        val silencedPercent: Int,
        /** Average level of the raw microphone signal in dBFS, before any gain. */
        val inputLevelDb: Float,
        val error: String?,
    )

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var sampleRate = 0

    @Volatile
    private var running = false

    /**
     * Level of the last second or so of the raw microphone signal in dBFS, NaN before the first
     * measurement. May be read at any time; it is there for the diagnostic log.
     */
    @Volatile
    var recentLevelDb = Float.NaN
        private set

    // Written by the recording thread, read only after it has been joined.
    private var frames = 0L
    private var sumSquares = 0.0
    private var polls = 0
    private var silencedPolls = 0
    private var error: String? = null

    /** Opens the microphone and starts recording. Returns false if capture could not start. */
    @SuppressLint("MissingPermission") // the caller checks RECORD_AUDIO
    fun start(): Boolean {
        for (rate in SAMPLE_RATES) {
            val minBytes = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBytes <= 0) continue
            var candidate: AudioRecord? = null
            try {
                candidate = AudioRecord.Builder()
                    .setContext(context)
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(max(minBytes * 4, rate)) // at least 0.5 s
                    .build()
                check(candidate.state == AudioRecord.STATE_INITIALIZED) { "not initialized" }
                candidate.startRecording()
                check(candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "did not start" }
                record = candidate
                sampleRate = rate
                break
            } catch (e: Exception) {
                DiagLog.log("AudioRecord @$rate Hz failed: $e")
                candidate?.release()
            }
        }
        val r = record ?: return false
        DiagLog.log("recorder started: $sampleRate Hz, boost=$boost, bitrate=$bitrate")
        running = true
        thread = Thread({ loop(r) }, "CallRecorder").apply { start() }
        return true
    }

    /** Stops recording, finalizes the file and reports what was captured. Blocks briefly. */
    fun stop(): Result {
        running = false
        thread?.join(10_000)
        thread = null
        val durationMs = if (sampleRate > 0) frames * 1000L / sampleRate else 0L
        val meanSquare = if (frames > 0) sumSquares / frames / (32768.0 * 32768.0) else 0.0
        val levelDb = (10.0 * log10(meanSquare + 1e-12)).toFloat()
        val silenced = when {
            frames > 0 && sumSquares == 0.0 -> 100 // pure digital silence
            polls > 0 -> silencedPolls * 100 / polls
            else -> 0
        }
        return Result(durationMs, silenced, levelDb, error)
    }

    private fun loop(r: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var writer: M4aWriter? = null
        try {
            writer = M4aWriter(file, sampleRate, bitrate)
            val gain = if (boost == Boost.OFF) null else GainProcessor(sampleRate, boost.maxGainDb)
            val buffer = ShortArray(sampleRate / 50) // 20 ms
            var sincePoll = sampleRate // poll on the first chunk
            var lastSilenced: Boolean? = null
            var recentSquares = 0.0
            var recentFrames = 0
            while (running) {
                val n = r.read(buffer, 0, buffer.size)
                if (n < 0) {
                    error = "AudioRecord.read returned $n"
                    break
                }
                if (n == 0) continue
                var squares = 0.0
                for (i in 0 until n) {
                    val v = buffer[i].toDouble()
                    squares += v * v
                }
                sumSquares += squares
                recentSquares += squares
                recentFrames += n
                frames += n
                sincePoll += n
                if (sincePoll >= sampleRate) {
                    sincePoll = 0
                    recentLevelDb =
                        (10.0 * log10(recentSquares / recentFrames / (32768.0 * 32768.0) + 1e-12)).toFloat()
                    recentSquares = 0.0
                    recentFrames = 0
                    val silenced = r.activeRecordingConfiguration?.isClientSilenced == true
                    polls++
                    if (silenced) silencedPolls++
                    if (silenced != lastSilenced) {
                        DiagLog.log("capture silenced by system: $silenced")
                        lastSilenced = silenced
                    }
                }
                gain?.process(buffer, n)
                writer.write(buffer, n)
            }
        } catch (e: Exception) {
            error = e.toString()
            DiagLog.log("recorder failed: $e")
        } finally {
            try {
                writer?.finish()
            } catch (e: Exception) {
                if (error == null) error = "finalize: $e"
                DiagLog.log("finalize failed: $e")
            }
            try {
                r.stop()
            } catch (_: IllegalStateException) {
            }
            r.release()
        }
    }

    private companion object {
        val SAMPLE_RATES = intArrayOf(48_000, 44_100, 16_000)
    }
}
