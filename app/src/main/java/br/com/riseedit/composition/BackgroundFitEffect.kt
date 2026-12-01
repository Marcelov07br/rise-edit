@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.composition

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import br.com.riseedit.core.BackgroundKind
import br.com.riseedit.core.FrameBackground
import br.com.riseedit.core.FrameFormat
import br.com.riseedit.core.Orientation
import br.com.riseedit.core.TransformKeyframe
import kotlin.math.cos
import kotlin.math.sin

/**
 * 0.24.0 Formato → Fundo: fits each frame into [ratio] (like Presentation LAYOUT_SCALE_TO_FIT)
 * and fills the bars with a solid color or a blurred, cover-scaled copy of the same frame.
 * One pass; the blur samples a 24-tap disc over the frame's own texture.
 */
internal class BackgroundFitEffect(
    private val ratio: Float,
    private val background: FrameBackground
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(ratio, background, useHdr)

    private class Program(
        private val ratio: Float,
        private val bg: FrameBackground,
        useHdr: Boolean
    ) : BaseGlShaderProgram(useHdr, 1) {
        private val pass = BackgroundFitPass()
        private var rect = floatArrayOf(0f, 0f, 1f, 1f)

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val (w, h) = FrameFormat.fitCanvas(inputWidth, inputHeight, ratio)
            rect = FrameFormat.contentRect(inputWidth, inputHeight, w, h)
            return Size(w, h)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                pass.draw(inputTexId, rect, bg)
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
}

/** Foreground geometry in source coordinates, used by the preview's editable canvas. */
internal data class FramePlacement(
    val sourceAspect: Float,
    val orientation: Orientation,
    val transform: TransformKeyframe,
    val gain: Float
)

/** The same FIT background shader is used by the export and the editable preview canvas. */
internal class BackgroundFitPass {
    private val program = try {
        GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        }
    } catch (error: GlUtil.GlException) {
        throw VideoFrameProcessingException(error)
    }

    fun draw(
        inputTexId: Int,
        rect: FloatArray,
        bg: FrameBackground,
        placement: FramePlacement? = null
    ) {
        program.use()
        program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        program.setFloatsUniform("uRect", rect)
        setPlacement(placement)
        program.setFloatUniform("uMode", if (bg.kind == BackgroundKind.BLUR) 1f else 0f)
        val c = if (bg.kind == BackgroundKind.BLACK) 0 else bg.color
        program.setFloatsUniform(
            "uColor",
            floatArrayOf((c shr 16 and 0xFF) / 255f, (c shr 8 and 0xFF) / 255f, (c and 0xFF) / 255f)
        )
        program.setFloatUniform("uBlur", 0.01f + 0.07f * bg.blur.coerceIn(0f, 1f))
        program.setFloatUniform("uDim", bg.dim.coerceIn(0f, 1f))
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun setPlacement(placement: FramePlacement?) {
        if (placement == null) {
            program.setFloatsUniform("uTransform", IDENTITY_TRANSFORM)
            program.setFloatsUniform("uScaleAspectOpacity", IDENTITY_SCALE)
            program.setFloatUniform("uGain", 1f)
            return
        }
        val (aspect, orientation, key, gain) = placement
        val angle = Math.toRadians((key.rotation + orientation.rotationDegrees).toDouble())
        val inverse = 1f / key.scale.coerceAtLeast(0.001f)
        val sx = if (orientation.flipHorizontal) -inverse else inverse
        val sy = if (orientation.flipVertical) -inverse else inverse
        program.setFloatsUniform(
            "uTransform",
            floatArrayOf(key.x * 0.5f, key.y * 0.5f, cos(angle).toFloat(), sin(angle).toFloat())
        )
        program.setFloatsUniform("uScaleAspectOpacity", floatArrayOf(sx, sy, aspect, key.opacity))
        program.setFloatUniform("uGain", gain)
    }

    fun release() = program.delete()

    private companion object {
        val IDENTITY_TRANSFORM = floatArrayOf(0f, 0f, 1f, 0f)
        val IDENTITY_SCALE = floatArrayOf(1f, 1f, 1f, 1f)
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTex;
void main() {
  gl_Position = aFramePosition;
  vTex = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
        const val FRAGMENT = """
precision highp float;
uniform sampler2D uTexSampler;
uniform vec4 uRect; // left, bottom, width, height of the content (0..1)
uniform float uMode; // 0 color, 1 blur
uniform vec3 uColor;
uniform float uBlur;
uniform float uDim;
uniform vec4 uTransform; // translation in source fractions, cosine, sine
uniform vec4 uScaleAspectOpacity;
uniform float uGain;
varying vec2 vTex;
vec3 background() {
  if (uMode < 0.5) {
    return uColor;
  }
  // Cover-scale: the content fills the whole canvas (crop), then blur.
  vec2 uv = 0.5 + (vTex - 0.5) * min(uRect.z, uRect.w) / uRect.zw;
  vec3 sum = vec3(0.0);
  float total = 0.0;
  for (int ring = 1; ring <= 3; ring++) {
    float r = uBlur * float(ring) / 3.0;
    for (int i = 0; i < 8; i++) {
      float a = 6.2831853 * (float(i) + 0.5 * float(ring)) / 8.0;
      vec2 p = clamp(uv + r * vec2(cos(a), sin(a)), 0.0, 1.0);
      sum += texture2D(uTexSampler, p).rgb;
      total += 1.0;
    }
  }
  return sum / total * (1.0 - uDim) * uGain;
}
void main() {
  vec2 d = (vTex - uRect.xy) / uRect.zw - 0.5 - uTransform.xy;
  float c = uTransform.z, s = uTransform.w, aspect = uScaleAspectOpacity.z;
  vec2 local = 0.5 + vec2(c*d.x + s*d.y/aspect, -s*d.x*aspect + c*d.y) * uScaleAspectOpacity.xy;
  if (local.x >= 0.0 && local.x <= 1.0 && local.y >= 0.0 && local.y <= 1.0) {
    vec4 video = texture2D(uTexSampler, local);
    video.rgb *= uGain;
    float opacity = uScaleAspectOpacity.w;
    gl_FragColor = opacity >= 1.0 ? video : vec4(mix(background(), video.rgb, opacity), 1.0);
    return;
  }
  gl_FragColor = vec4(background(), 1.0);
}
"""
    }
}
