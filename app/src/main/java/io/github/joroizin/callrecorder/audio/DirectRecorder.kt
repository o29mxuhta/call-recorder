package io.github.joroizin.callrecorder.audio

import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import io.github.joroizin.callrecorder.data.DiagLog
import io.github.joroizin.callrecorder.shell.CaptureStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Encodes the call audio that the Shizuku capture service streams through a pipe into an .m4a
 * file. The privileged process only produces raw PCM; levelling, mixing, encoding and the file
 * itself all stay in the app.
 */
class DirectRecorder(
    private val file: File,
    /** Bits per second for one channel; a stereo file gets twice this. */
    private val bitratePerChannel: Int,
    private val separateChannels: Boolean,
    private val maxGainDb: Float,
    /** Called on the reader thread if the stream ends although nobody asked it to. */
    private val onLost: () -> Unit = {},
) {
    data class Result(
        val format: CaptureStream.Format?,
        /** Null when no audio was received at all. */
        val stats: DirectStats?,
        val error: String?,
    )

    private var input: InputStream? = null
    private var thread: Thread? = null

    @Volatile
    private var stopRequested = false

    // Written by the reader thread, read only after it has been joined.
    private var format: CaptureStream.Format? = null
    private var mixer: DirectMixer? = null
    private var endedOnRequest = false
    private var longestStallMs = 0L
    private var error: String? = null

    /** Starts reading [pipe], the descriptor returned by the capture service. Takes ownership. */
    fun start(pipe: ParcelFileDescriptor) {
        val stream = ParcelFileDescriptor.AutoCloseInputStream(pipe)
        input = stream
        thread = Thread({ read(stream) }, "DirectRecorder").apply { start() }
    }

    /**
     * Finishes the recording. [stopCapture] must make the capture service close the pipe; the
     * rest of the stream is then drained and the file finalized.
     *
     * Blocks until that is done, but never for long: the other process is not trusted to answer.
     * The caller still has the microphone recording to finish, and that must not wait on it.
     */
    fun stop(stopCapture: () -> Unit): Result {
        stopRequested = true
        // A call into another process can hang if that process does; keep it off this thread.
        Thread({
            try {
                stopCapture()
            } catch (e: Exception) {
                DiagLog.log("high quality: stop request failed: $e")
            }
        }, "DirectStop").apply { isDaemon = true }.start()

        val reader = thread
        thread = null
        reader?.join(8_000)
        if (reader?.isAlive == true) {
            // The service never closed the pipe; closing our end is the last thing left to try.
            runCatching { input?.close() }
            reader.join(3_000)
        }
        if (reader?.isAlive == true) {
            // Still stuck, so the file was never finalized: there is no usable recording.
            DiagLog.log("high quality: the stream did not end; giving up on it")
            return Result(format, null, "capture did not stop")
        }
        return Result(format, mixer?.stats(completed = endedOnRequest, longestStallMs = longestStallMs), error)
    }

    private fun read(stream: InputStream) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var writer: M4aWriter? = null
        try {
            val header = ByteArray(CaptureStream.HEADER_BYTES)
            var got = 0
            while (got < header.size) {
                val n = stream.read(header, got, header.size - got)
                if (n < 0) {
                    error = "capture ended before it started"
                    return
                }
                got += n
            }
            val f = CaptureStream.parse(header)
            if (f == null) {
                error = "unexpected stream header"
                return
            }
            format = f
            val m = DirectMixer(f, separateChannels, maxGainDb)
            mixer = m
            writer = M4aWriter(file, f.sampleRate, bitratePerChannel * m.outputChannels, m.outputChannels)

            val frameBytes = f.channels * 2
            val blockFrames = f.sampleRate / 50 // 20 ms
            val bytes = ByteArray(blockFrames * frameBytes)
            val samples = ShortArray(blockFrames * f.channels)
            val out = ShortArray(blockFrames * m.outputChannels)
            var filled = 0
            var lastAudioAt = 0L // 0 until the call connects and audio starts to flow
            while (true) {
                val n = stream.read(bytes, filled, bytes.size - filled)
                val now = SystemClock.elapsedRealtime()
                if (lastAudioAt != 0L) longestStallMs = max(longestStallMs, now - lastAudioAt)
                if (n < 0) break
                lastAudioAt = now
                filled += n
                val frames = filled / frameBytes
                if (frames == 0) continue
                val used = frames * frameBytes
                ByteBuffer.wrap(bytes, 0, used).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    .get(samples, 0, frames * f.channels)
                writer.write(out, m.process(samples, frames, out))
                // Keep the bytes of a frame that has not arrived completely yet.
                filled -= used
                if (filled > 0) System.arraycopy(bytes, used, bytes, 0, filled)
            }
            endedOnRequest = stopRequested
            if (!endedOnRequest) onLost()
        } catch (e: Exception) {
            // Closing the stream from stop() also lands here; that is not worth reporting twice.
            if (error == null && !stopRequested) error = e.toString()
            if (!stopRequested) onLost()
            DiagLog.log("high quality: reader stopped: $e")
        } finally {
            try {
                writer?.finish()
            } catch (e: Exception) {
                if (error == null) error = "finalize: $e"
                DiagLog.log("high quality: finalize failed: $e")
            }
            runCatching { stream.close() }
        }
    }
}
