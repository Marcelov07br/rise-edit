@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

/** Events from a replaced player may still be queued on the main thread. */
internal class PreviewPlayerEvents(
    private val isCurrent: () -> Boolean,
    private val onError: (PlaybackException) -> Unit,
    private val onFrame: () -> Unit,
    private val onSurface: () -> Unit,
    private val onPlaying: () -> Unit,
    private val onTransition: () -> Unit
) : Player.Listener {
    override fun onPlayerError(error: PlaybackException) {
        if (isCurrent()) onError(error)
    }

    override fun onRenderedFirstFrame() {
        if (isCurrent()) onFrame()
    }

    override fun onSurfaceSizeChanged(width: Int, height: Int) {
        if (isCurrent() && width > 0 && height > 0) onSurface()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isCurrent()) onPlaying()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (isCurrent()) onTransition()
    }
}
