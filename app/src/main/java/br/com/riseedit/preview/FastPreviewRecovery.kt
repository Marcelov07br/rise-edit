@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import br.com.riseedit.diagnostics.Diagnostics
import br.com.riseedit.media.FrameCompat

/** Session policy for recovery of the fast player's GL graph. */
internal class FastPreviewRecovery(
    private val context: Context,
    private val onMessage: (String) -> Unit
) {
    var effects = PreviewEffectStage.entries.toSet()
        private set

    fun recover(error: Exception, usesFrameCompat: Boolean?, restart: () -> Unit): Boolean {
        if (effects.isEmpty() || !isEffectFailure(error)) return false
        val stage = PreviewEffectStage.fromError(error)
        val code = (error as? PlaybackException)?.errorCode
        if (code == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED &&
            stage == null &&
            usesFrameCompat == false &&
            FrameCompat.isFrameRegistrationFailure(error)
        ) {
            FrameCompat.enable(context)
            Diagnostics.log("prévia", "rápida: repetindo com registro compatível de quadros")
            restart()
            return true
        }
        val affected = if (stage == null) effects else setOf(stage)
        effects = effects - affected
        val labels = affected.joinToString { it.label }
        Diagnostics.log("prévia", "rápida: recursos desativados ($labels)", error)
        restart()
        onMessage("Efeitos indisponíveis na prévia Rápida · $labels")
        return true
    }

    private fun isEffectFailure(error: Throwable): Boolean {
        val code = (error as? PlaybackException)?.errorCode
        if (code != null && code in 7000..7999) return true
        var cause: Throwable = error
        repeat(16) {
            if (cause is VideoFrameProcessingException || cause is GlUtil.GlException) return true
            cause = cause.cause ?: return false
        }
        return false
    }
}
