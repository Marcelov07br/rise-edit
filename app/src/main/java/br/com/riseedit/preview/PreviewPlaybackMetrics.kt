@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import br.com.riseedit.diagnostics.Diagnostics

/** Measures the player notifications, leaving playback decisions to PreviewEngine. */
internal class PreviewPlaybackMetrics private constructor(
    private val player: Player,
    private val mode: PreviewQuality
) : Player.Listener {
    private data class PendingFrame(val cut: Boolean, val itemIndex: Int, val startedMs: Long)

    private var pending: PendingFrame? = null

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
        val differentItem = oldPosition.mediaItemIndex != newPosition.mediaItemIndex
        val seek = reason == Player.DISCONTINUITY_REASON_SEEK &&
            (differentItem || oldPosition.positionMs != newPosition.positionMs)
        val cut = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && differentItem
        pending = if (seek || cut) {
            PendingFrame(cut, newPosition.mediaItemIndex, SystemClock.elapsedRealtime())
        } else {
            null
        }
    }

    override fun onRenderedFirstFrame() {
        val request = pending ?: return
        if (request.itemIndex != player.currentMediaItemIndex) return
        pending = null
        val elapsedMs = SystemClock.elapsedRealtime() - request.startedMs
        if (elapsedMs <= MAX_WAIT_MS) {
            Diagnostics.performance.firstFrame(mode, request.cut, elapsedMs)
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_IDLE ||
            playbackState == Player.STATE_ENDED
        ) {
            pending = null
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        pending = null
        if (error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED) {
            Diagnostics.performance.frameProcessingError(mode)
        }
    }

    companion object {
        private const val MAX_WAIT_MS = 5_000L

        fun attach(player: Player) {
            val mode = if (player is ExoPlayer) PreviewQuality.Fast else PreviewQuality.Faithful
            player.addListener(PreviewPlaybackMetrics(player, mode))
            if (player is ExoPlayer) player.addAnalyticsListener(DecoderMetrics)
        }
    }

    private object DecoderMetrics : AnalyticsListener {
        override fun onVideoEnabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters
        ) {
            Diagnostics.performance.decoderEnabled(decoderCounters)
        }

        override fun onVideoDisabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters
        ) {
            Diagnostics.performance.decoderDisabled(decoderCounters)
        }
    }
}
