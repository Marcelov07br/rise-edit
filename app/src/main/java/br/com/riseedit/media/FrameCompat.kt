@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.media

import android.content.Context
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.effect.DefaultVideoFrameProcessor

/**
 * 0.19.2: compatibility mode for Media3's GL frame pipeline.
 *
 * By default Media3 pairs every decoded frame on its SurfaceTexture with a frame "registered"
 * by the player/Transformer (ExternalTextureManager.pendingFrames). Some ROMs deliver extra
 * or early frame callbacks; the queue is then empty and `Queue.element()` throws a bare
 * NoSuchElementException (error 7001 in playback, 5001 in export) and the picture freezes.
 * `setRequireRegisteringAllInputFrames(false)` makes Media3 re-use the last registered frame
 * info instead. Turned on per device after the first such failure and remembered.
 */
object FrameCompat {
    private const val PREFS = "rise_compat"
    private const val KEY = "tolerantFrames"

    @Volatile
    var tolerant: Boolean = false
        private set

    fun load(context: Context) {
        tolerant = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false) ||
            proactive(android.os.Build.VERSION.SDK_INT)
    }

    /**
     * 0.21: both field reports of 7001/NoSuchElement (S26 on Android 17, a Xiaomi custom ROM)
     * failed on the very first Fiel attempt, so learning "after the 1st failure" always cost
     * one broken preview. From SDK 37 (Android 17) the tolerant mode starts on. Media3 1.9.0
     * ExternalTextureManager: with automaticReregistration every SurfaceTexture callback
     * enqueues lastRegisteredFrame, so `pendingFrames.element()` can no longer run empty;
     * the cost is reusing the previous FrameInfo (same stream → same format/offset).
     */
    fun proactive(sdk: Int): Boolean = sdk >= 37

    fun enable(context: Context) {
        tolerant = true
        context.getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        ).edit().putBoolean(KEY, true).apply()
    }

    /** Null = Media3 default; otherwise the tolerant processor. */
    fun factory(): VideoFrameProcessor.Factory? = if (tolerant) tolerantFactory() else null

    /** Cache the displayed input so paused edits can replay it through the same graph. */
    fun previewFactory(tolerant: Boolean): VideoFrameProcessor.Factory =
        processorBuilder(tolerant)
            .setEnableReplayableCache(true)
            .build()

    fun tolerantFactory(): VideoFrameProcessor.Factory =
        processorBuilder(tolerant = true).build()

    private fun processorBuilder(tolerant: Boolean) =
        DefaultVideoFrameProcessor.Factory.Builder().apply {
            if (tolerant) setRequireRegisteringAllInputFrames(false)
        }

    /** The frame-registration signature: an empty-queue NoSuchElementException in the cause chain. */
    fun isFrameRegistrationFailure(error: Throwable?): Boolean {
        var c = error
        var depth = 0
        while (c != null && depth++ < 16) {
            if (c is NoSuchElementException) return true
            c = c.cause.takeIf { it !== c }
        }
        return false
    }
}
