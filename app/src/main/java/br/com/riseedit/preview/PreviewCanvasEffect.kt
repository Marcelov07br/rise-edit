@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.content.Context
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import br.com.riseedit.composition.BackgroundFitPass
import br.com.riseedit.composition.FramePlacement
import br.com.riseedit.core.FrameBackground
import br.com.riseedit.core.FrameFormat
import br.com.riseedit.core.Orientation
import br.com.riseedit.core.ScaleMode
import br.com.riseedit.core.TransformKeyframe

internal data class PreviewCanvasFrame(
    val ratio: Float,
    val background: FrameBackground,
    val orientation: Orientation,
    val transform: TransformKeyframe,
    val gain: Float
)

/** The view maps this normalized canvas onto the current output rectangle. */
internal class PreviewCanvasEffect(private val source: (Long) -> PreviewCanvasFrame) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(source, useHdr)

    private class Program(private val source: (Long) -> PreviewCanvasFrame, useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, 1) {
        private val pass = BackgroundFitPass()
        private val rect = FloatArray(4)
        private var sourceAspect = 1f

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            sourceAspect = inputWidth.toFloat() / inputHeight
            // Keep the texture size stable when users change format while paused.
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val frame = source(presentationTimeUs)
                val ratio = frame.ratio.takeIf { it > 0f } ?: sourceAspect
                val mode = frame.orientation.scaleMode
                val (width, height) = FrameFormat.previewContentSize(sourceAspect, ratio, mode)
                rect[0] = (1f - width) / 2
                rect[1] = (1f - height) / 2
                rect[2] = width
                rect[3] = height
                val bg = if (mode == ScaleMode.FIT) frame.background else BLACK
                val placement =
                    FramePlacement(sourceAspect, frame.orientation, frame.transform, frame.gain)
                pass.draw(inputTexId, rect, bg, placement)
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                pass.release()
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }
        }
    }

    private companion object {
        val BLACK = FrameBackground()
    }
}
