@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import br.com.riseedit.core.Clip
import br.com.riseedit.core.Correction
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.MotionSmoother
import br.com.riseedit.core.Pose
import br.com.riseedit.core.Stabilization

/**
 * Rise stabilization as one GL pass: the rigid correction (translate/rotate/zoom — same matrix
 * the former MatrixTransformation produced) plus, when [Stabilization.method] is WARP, a
 * per-line rolling-shutter straightening driven by the measured frame-to-frame velocity.
 * Each instance resolves corrections for the input clip and the frame's source time.
 */
internal class StabilizationEffect private constructor(private val resolve: (Long) -> Frame?) :
    GlEffect {
    /** One clip in the export composition: corrections keyed by composition time. */
    constructor(
        clip: Clip,
        analysis: MotionAnalysis,
        timelineStartMs: Long
    ) : this(staticResolver(clip, analysis, timelineStartMs))

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(resolve, useHdr)

    /** What the pass draws for one frame; null = identity (pass-through copy). */
    internal data class Frame(
        val correction: Correction,
        val analysis: MotionAnalysis,
        val warpAmount: Double
    )

    companion object {
        fun live(resolve: (Long) -> Frame?) = StabilizationEffect(resolve)
    }

    private class Program(private val resolve: (Long) -> Frame?, useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, 1) {
        private var inputAspect = 1f
        private val program = try {
            GlProgram(Shaders.VERTEX, Shaders.FRAGMENT).apply {
                setBufferAttribute(
                    "aFramePosition",
                    GlUtil.getNormalizedCoordinateBounds(),
                    GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
                )
            }
        } catch (error: GlUtil.GlException) {
            throw VideoFrameProcessingException(error)
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            inputAspect = inputWidth.toFloat() / inputHeight
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                program.use()
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                val frame = resolve(presentationTimeUs)
                    ?.takeIf { it.analysis.matchesAspect(inputAspect.toDouble()) }
                if (frame == null) {
                    program.setFloatUniform("uZoom", 1f)
                    program.setFloatUniform("uAngle", 0f)
                    program.setFloatsUniform("uShift", IDENTITY_SHIFT)
                    program.setFloatsUniform("uWarp", IDENTITY_WARP)
                    program.setFloatUniform("uWarpOn", 0f)
                    program.setFloatUniform("uAspect", 1f)
                } else {
                    val (correction, analysis, warpAmount) = frame
                    val pose = correction.pose
                    program.setFloatUniform("uZoom", correction.zoom.toFloat())
                    program.setFloatUniform("uAngle", pose.angle.toFloat())
                    // NDC shift, same convention as the former MatrixTransformation.
                    program.setFloatsUniform(
                        "uShift",
                        floatArrayOf(
                            (2 * pose.x / analysis.width).toFloat(),
                            (-2 * pose.y / analysis.height).toFloat()
                        )
                    )
                    program.setFloatsUniform(
                        "uWarp",
                        warpUniforms(correction.velocity, analysis, warpAmount, inputAspect)
                    )
                    program.setFloatUniform("uWarpOn", if (warpAmount > 0.0) 1f else 0f)
                    program.setFloatUniform(
                        "uAspect",
                        inputAspect
                    )
                }
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                program.delete()
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }
        }
    }
}

/** Corrections are immutable per clip: compute once, interpolate per frame afterwards. */
private fun staticResolver(
    clip: Clip,
    analysis: MotionAnalysis,
    timelineStartMs: Long
): (Long) -> StabilizationEffect.Frame {
    val corrections =
        MotionSmoother.corrections(analysis, clip.stabilization, clip.startMs, clip.endMs)
    val warpAmount = clip.stabilization.warpAmount
    return { us ->
        // Media3 1.9.0: Transformer shifts buffers by offsetToCompositionTimeUs
        // (SequenceRenderersFactory) and Transformer by totalDurationUs (SequenceAssetLoader):
        // per-item effects see composition time, so subtract the clip's timeline start.
        val sourceTime = clip.sourceAt(us / 1000 - timelineStartMs)
        StabilizationEffect.Frame(MotionSmoother.at(corrections, sourceTime), analysis, warpAmount)
    }
}

/**
 * Displacement over the sensor readout → per-line shear in the texture's UV coordinates:
 * x = horizontal shear, y = vertical shear, z = angular skew (small-angle rotation ≈ shear),
 * all already scaled by the rolling-shutter amount. Top edge (captured first) shifts opposite
 * to the bottom edge, straightening the jello/wobble a rigid transform cannot.
 */
internal fun warpUniforms(
    velocity: Pose,
    analysis: MotionAnalysis,
    amount: Double,
    inputAspect: Float
): FloatArray = floatArrayOf(
    (velocity.x * amount / analysis.width).toFloat(),
    (velocity.y * amount / analysis.height).toFloat(),
    (velocity.angle * amount / (2 * inputAspect)).toFloat()
)

private val IDENTITY_SHIFT = floatArrayOf(0f, 0f)
private val IDENTITY_WARP = floatArrayOf(0f, 0f, 0f)

private object Shaders {
    const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTex;
void main() {
  gl_Position = aFramePosition;
  vTex = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
    val FRAGMENT = """
precision highp float;
uniform sampler2D uTexSampler;
uniform float uZoom;
uniform float uAngle;
uniform vec2 uShift;
uniform vec3 uWarp;
uniform float uWarpOn;
uniform float uAspect;
varying vec2 vTex;
void main() {
  vec2 uv = vec2(vTex.x, 1.0 - vTex.y);              // y-down image coordinates
  vec2 n = vec2(uv.x * 2.0 - 1.0, 1.0 - 2.0 * uv.y); // NDC, y-up (former matrix space)
  float c = cos(uAngle);
  float s = sin(uAngle);
  // Inverse of the former MatrixTransformation (which moved vertices input→output): here we
  // look up, for each output pixel, where it came from in the input.
  vec2 d = (n - uShift) / uZoom;
  vec2 r = vec2(
      c * d.x - s * d.y / uAspect,
      s * d.x * uAspect + c * d.y
  );
  vec2 outUv = vec2(r.x * 0.5 + 0.5, 0.5 - r.y * 0.5);
  if (uWarpOn > 0.5) {
    float dt = 0.5 - outUv.y; // top line captured first: negative above center
    outUv.x += (uWarp.x + uWarp.z) * dt;
    outUv.y += uWarp.y * dt;
  }
  // Outside the frame → black instead of clamped (stretched) edge pixels.
  if (outUv.x < 0.0 || outUv.x > 1.0 || outUv.y < 0.0 || outUv.y > 1.0) {
    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
  } else {
    // Back to GL texture space (y-up) before sampling, or the frame flips vertically.
    gl_FragColor = texture2D(uTexSampler, vec2(outUv.x, 1.0 - outUv.y));
  }
}
"""
}
