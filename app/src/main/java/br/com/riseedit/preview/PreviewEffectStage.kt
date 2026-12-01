@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.content.Context
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.util.concurrent.Executor

internal enum class PreviewEffectStage(val label: String) {
    Color("cor do clipe"),
    Adjustments("camadas de ajuste"),
    Stabilization("estabilização"),
    Canvas("enquadramento e fundo");

    fun track(effect: GlEffect): GlEffect = object : GlEffect by effect {
        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
            val program = try {
                effect.toGlShaderProgram(context, useHdr)
            } catch (error: Exception) {
                throw VideoFrameProcessingException(Failure(this@PreviewEffectStage, error))
            }
            return object : GlShaderProgram by program {
                override fun setErrorListener(
                    executor: Executor,
                    errorListener: GlShaderProgram.ErrorListener
                ) {
                    program.setErrorListener(executor) { error ->
                        errorListener.onError(
                            VideoFrameProcessingException(
                                Failure(this@PreviewEffectStage, error),
                                error.presentationTimeUs
                            )
                        )
                    }
                }
            }
        }
    }

    private class Failure(val stage: PreviewEffectStage, cause: Exception) : Exception(cause)

    companion object {
        fun fromError(error: Throwable): PreviewEffectStage? {
            var cause: Throwable? = error
            repeat(16) {
                if (cause == null) return null
                (cause as? Failure)?.let { return it.stage }
                cause = cause?.cause
            }
            return null
        }
    }
}
