package io.github.joroizin.callrecorder.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Plays one recording at a time; state is observable from Compose. */
class PlayerController {
    var currentId by mutableStateOf<Long?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var positionMs by mutableIntStateOf(0)
        private set
    var durationMs by mutableIntStateOf(0)
        private set

    private var player: MediaPlayer? = null

    fun toggleCurrent(id: Long): Boolean {
        if (currentId != id || player == null) return false
        if (prepared) {
            if (isPlaying) pause() else resume()
        }
        return true
    }

    private var prepared = false

    /** Opening the recording happens on a worker; MediaPlayer itself stays on the UI thread. */
    fun play(id: Long, descriptor: ParcelFileDescriptor) {
        release()
        try {
            val mp = MediaPlayer()
            player = mp
            currentId = id
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(descriptor.fileDescriptor)
            mp.setOnPreparedListener {
                if (player === it) {
                    prepared = true
                    durationMs = it.duration
                    resume()
                }
            }
            mp.setOnCompletionListener {
                if (player === it) {
                    isPlaying = false
                    positionMs = 0
                    it.seekTo(0)
                }
            }
            mp.setOnErrorListener { failed, _, _ ->
                if (player === failed) release()
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            release()
        }
    }

    fun seekTo(id: Long, ms: Int) {
        if (currentId != id || !prepared) return
        player?.seekTo(ms)
        positionMs = ms
    }

    fun pause() {
        player?.takeIf { it.isPlaying }?.pause()
        isPlaying = false
    }

    private fun resume() {
        player?.start()
        isPlaying = player != null
    }

    /** Called periodically while playing to refresh [positionMs]. */
    fun tick() {
        val mp = player ?: return
        if (isPlaying) positionMs = mp.currentPosition
    }

    fun release() {
        player?.release()
        player = null
        prepared = false
        currentId = null
        isPlaying = false
        positionMs = 0
        durationMs = 0
    }
}
