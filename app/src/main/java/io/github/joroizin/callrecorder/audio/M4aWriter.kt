package io.github.joroizin.callrecorder.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Encodes 16-bit PCM to AAC-LC and writes it into an .m4a container. With two [channels] the
 * samples are interleaved (left, right, left, ...).
 */
class M4aWriter(file: File, private val sampleRate: Int, bitrate: Int, private val channels: Int = 1) {

    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxerStarted = false
    private var framesQueued = 0L
    private var lastPtsUs = -1L

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun write(samples: ShortArray, length: Int) {
        var offset = 0
        val end = length - length % channels
        while (offset < end) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index)!!
                buffer.clear()
                val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                // Whole frames only, so a stereo pair is never split across two buffers.
                val n = min(shorts.remaining(), end - offset).let { it - it % channels }
                shorts.put(samples, offset, n)
                codec.queueInputBuffer(index, 0, n * 2, ptsUs(), 0)
                framesQueued += n / channels
                offset += n
            }
            drain(endOfStream = false)
        }
    }

    /** Flushes the encoder and finalizes the file. Must be called exactly once. */
    fun finish() {
        try {
            var queued = false
            for (attempt in 0 until 50) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, ptsUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    queued = true
                    break
                }
                drain(endOfStream = false)
            }
            if (queued) drain(endOfStream = true)
        } finally {
            try {
                codec.stop()
            } catch (_: IllegalStateException) {
            }
            codec.release()
            try {
                if (muxerStarted) muxer.stop()
            } finally {
                muxer.release()
            }
        }
    }

    private fun ptsUs() = framesQueued * 1_000_000L / sampleRate

    private fun drain(endOfStream: Boolean) {
        var idleRounds = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++idleRounds > 200) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                index >= 0 -> {
                    val out = codec.getOutputBuffer(index)!!
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0 && muxerStarted) {
                        // MediaMuxer rejects timestamps that go backwards.
                        if (info.presentationTimeUs <= lastPtsUs) info.presentationTimeUs = lastPtsUs + 1
                        lastPtsUs = info.presentationTimeUs
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        muxer.writeSampleData(track, out, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
    }
}
