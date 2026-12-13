package io.github.joroizin.callrecorder.audio

import io.github.joroizin.callrecorder.shell.CaptureStream
import kotlin.math.log10

/** What a direct capture contained, measured on the raw signal before any gain. */
data class DirectStats(
    val durationMs: Long,
    /** How long the other party's side carried real audio rather than digital silence. */
    val farEndActiveMs: Long,
    /** Average level in dBFS of your side, or of the whole call when the phone mixed both. */
    val nearLevelDb: Float,
    /** Average level in dBFS of the other party; equals [nearLevelDb] for a mixed capture. */
    val farLevelDb: Float,
    /** False when the stream broke off before the recorder asked it to stop. */
    val completed: Boolean,
    /**
     * The longest pause in the stream once audio had started flowing. Before a call connects the
     * phone delivers nothing at all, which is expected; a long pause afterwards means the capture
     * dropped out in the middle of the call.
     */
    val longestStallMs: Long = 0,
    /** How long your side carried real audio; the same as [farEndActiveMs] for a mixed capture. */
    val nearEndActiveMs: Long = farEndActiveMs,
)

/**
 * Turns the raw direct-capture stream into the samples that get encoded, and measures it on the
 * way through.
 *
 * A split capture has you on channel 0 and the other party on channel 1. Each side is levelled
 * on its own, then they are either kept apart (stereo: you left, them right) or summed to mono.
 * A mixed capture is a single channel and is only levelled.
 *
 * Pure Kotlin, no Android dependencies.
 */
class DirectMixer(
    private val format: CaptureStream.Format,
    separateChannels: Boolean,
    maxGainDb: Float,
) {
    private val channels = format.channels
    val outputChannels: Int = if (channels == 2 && separateChannels) 2 else 1

    private val gains: Array<GainProcessor>? =
        if (maxGainDb > 0f) Array(channels) { GainProcessor(format.sampleRate, maxGainDb) } else null
    private var scratch = Array(channels) { ShortArray(0) }

    private var frames = 0L
    private val sumSquares = DoubleArray(channels)
    private val activeFrames = LongArray(channels)

    /**
     * Processes [count] interleaved frames from [input] and writes the result to [output], which
     * must hold at least `count * outputChannels` samples. Returns the number of samples written.
     */
    fun process(input: ShortArray, count: Int, output: ShortArray): Int {
        if (count <= 0) return 0
        if (scratch[0].size < count) scratch = Array(channels) { ShortArray(count) }
        for (c in 0 until channels) {
            val channel = scratch[c]
            var squares = 0.0
            var j = c
            for (i in 0 until count) {
                val v = input[j]
                channel[i] = v
                squares += v.toDouble() * v
                j += channels
            }
            sumSquares[c] += squares
            if (squares / count >= ACTIVE_MEAN_SQUARE) activeFrames[c] += count.toLong()
            gains?.get(c)?.process(channel, count)
        }
        frames += count

        if (channels == 1) {
            System.arraycopy(scratch[0], 0, output, 0, count)
            return count
        }
        val near = scratch[0]
        val far = scratch[1]
        if (outputChannels == 2) {
            for (i in 0 until count) {
                output[2 * i] = near[i]
                output[2 * i + 1] = far[i]
            }
            return count * 2
        }
        for (i in 0 until count) {
            output[i] = (near[i] + far[i]).coerceIn(-32768, 32767).toShort()
        }
        return count
    }

    fun stats(completed: Boolean, longestStallMs: Long = 0): DirectStats {
        val far = channels - 1
        return DirectStats(
            longestStallMs = longestStallMs,
            durationMs = frames * 1000L / format.sampleRate,
            farEndActiveMs = activeFrames[far] * 1000L / format.sampleRate,
            nearLevelDb = levelDb(0),
            farLevelDb = levelDb(far),
            completed = completed,
            nearEndActiveMs = activeFrames[0] * 1000L / format.sampleRate,
        )
    }

    private fun levelDb(channel: Int): Float {
        val meanSquare = if (frames > 0) sumSquares[channel] / frames / (32768.0 * 32768.0) else 0.0
        return (10.0 * log10(meanSquare + 1e-12)).toFloat()
    }

    private companion object {
        /**
         * A block counts as real audio above roughly -55 dBFS. A dead capture path delivers
         * digital silence, far below this; speech and ringback tones are far above it.
         */
        const val ACTIVE_MEAN_SQUARE = 58.0 * 58.0
    }
}

/** Which of the two recordings of one call to keep. */
enum class Keep(val mic: Boolean, val direct: Boolean, val label: String) {
    MIC(true, false, "the standard quality (microphone) recording"),
    DIRECT(false, true, "the high quality recording"),
    BOTH(true, true, "both recordings"),
    NONE(false, false, "nothing"),
}

/**
 * With direct capture on, a call is recorded twice: through the microphone as always, and from
 * the call audio itself. The microphone take is the safety net and is dropped once the direct
 * take is known to be good.
 *
 * @param micMs length of the microphone recording, or null if there is none worth keeping
 * @param direct what the direct capture contained, or null if there is none worth keeping
 * @param directStartDelayMs how long after the microphone the direct capture was up and running
 * @param nearFromMicrophone your side of the direct take comes from a microphone the capture
 * process opened next to the calling app's (internet calls), not from the phone's call audio
 */
fun chooseRecording(
    micMs: Long?,
    direct: DirectStats?,
    directStartDelayMs: Long = 0,
    nearFromMicrophone: Boolean = false,
): Keep = when {
    direct == null -> if (micMs != null) Keep.MIC else Keep.NONE
    // The other party is missing: the capture path was not live (this happens with some
    // call types). The microphone at least picked them up from the earpiece.
    direct.farEndActiveMs < MIN_FAR_END_MS -> if (micMs != null) Keep.MIC else Keep.DIRECT
    micMs == null -> Keep.DIRECT
    // Good audio, but it came up late, dropped out or broke off, so it does not replace the full
    // recording. The two lengths are deliberately not compared: the direct stream only starts
    // flowing when the call connects, so it is naturally shorter by the time spent ringing.
    !direct.completed || directStartDelayMs > MAX_MISSING_MS || direct.longestStallMs > MAX_MISSING_MS -> Keep.BOTH
    // You are not in it. Where your side is a microphone that Android can silence in favour of
    // another recorder, that means it was not heard, and the microphone recording is the only
    // one with your voice. (You may also just not have said a word: then nothing is lost by
    // keeping both.) The phone's call audio is not judged this way: it is silent whenever you
    // are, for every call that is not answered.
    nearFromMicrophone && direct.nearEndActiveMs < MIN_NEAR_END_MS -> Keep.BOTH
    else -> Keep.DIRECT
}

private const val MIN_FAR_END_MS = 1_000L

/** A short "hello" is enough to show that your side was live. */
private const val MIN_NEAR_END_MS = 300L
private const val MAX_MISSING_MS = 3_000L
