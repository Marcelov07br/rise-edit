@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import br.com.riseedit.core.timeline.AudioSchedule
import br.com.riseedit.diagnostics.Diagnostics

internal class ExoPreviewAudioOutput(context: Context) : PreviewAudioOutput {
    private val player = ExoPlayer.Builder(context).build().apply {
        // A detached audio item can point to the original video file.
        trackSelectionParameters = trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        volume = 0f
        addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val id = currentMediaItem?.mediaId
                Diagnostics.log(
                    "áudio",
                    "falha na prévia da faixa $id: ${error.errorCodeName}",
                    error
                )
            }
        })
    }

    override val positionMs get() = player.currentPosition
    override val ready get() = player.playbackState == Player.STATE_READY
    override val running get() = player.playWhenReady
    override val failed get() = player.playerError != null

    override fun load(item: AudioSchedule.Item, positionMs: Long) {
        val audio = item.audio
        val trim = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(audio.startMs)
            .setEndPositionMs(audio.startMs + item.durationMs)
            .build()
        val media = MediaItem.Builder().setUri(audio.uri).setMediaId(audio.id)
            .setClippingConfiguration(trim)
            .build()
        player.setMediaItem(media, positionMs)
        player.prepare()
    }

    override fun seek(positionMs: Long) = player.seekTo(positionMs)

    override fun play(gain: Float, speed: Float) {
        if (player.playbackParameters.speed != speed) {
            player.playbackParameters = PlaybackParameters(speed)
        }
        if (player.volume != gain) player.volume = gain
        if (!running) player.play()
    }

    override fun pause() {
        if (running) player.pause()
        if (player.volume != 0f) player.volume = 0f
        if (player.playbackParameters.speed != 1f) {
            player.playbackParameters = PlaybackParameters.DEFAULT
        }
    }

    override fun clear() {
        pause()
        player.clearMediaItems()
    }

    override fun release() = player.release()
}
