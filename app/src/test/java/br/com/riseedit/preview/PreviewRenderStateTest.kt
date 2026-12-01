package br.com.riseedit.preview

import br.com.riseedit.core.AdjustmentLayer
import br.com.riseedit.core.BackgroundKind
import br.com.riseedit.core.Clip
import br.com.riseedit.core.ColorAdjust
import br.com.riseedit.core.FrameBackground
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.MotionSample
import br.com.riseedit.core.Pose
import br.com.riseedit.core.SpeedPoint
import br.com.riseedit.core.Stabilization
import br.com.riseedit.core.TransformKeyframe
import br.com.riseedit.core.color.ColorKey
import br.com.riseedit.core.color.ColorKeyGroup
import br.com.riseedit.core.color.ColorKeyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PreviewRenderStateTest {
    @Test
    fun rendererClockAccountsForClipTrimAndNonzeroSeek() {
        // Start playback at source 700 ms inside a clip beginning at source 500 ms.
        val firstClock = PreviewFrameClock(10_000_000, -500_000, -10_700_000, 500, 1_500)
        // The next clip starts at 1,600 ms in the same file, but has a different renderer offset.
        val nextClock = PreviewFrameClock(9_900_000, -1_600_000, -10_700_000, 1_600, 2_600)
        assertEquals(700L, firstClock.sourceMs(0))
        assertEquals(1_600L, nextClock.sourceMs(800_000))
        assertEquals(1_950L, nextClock.sourceMs(1_150_000))
        assertEquals(2_600L, nextClock.sourceMs(3_000_000))
    }

    @Test
    fun effectsReadTheirOwnTrimAndMapAdjustmentLayersThroughSpeed() {
        val first = clip("first", 500, 1_500).copy(
            adjustments = ColorAdjust(exposure = -0.5f),
            stabilization = Stabilization(enabled = true)
        )
        val next = clip("next", 1_600, 2_600).copy(
            speedPoints = listOf(SpeedPoint(1_600, 2.0), SpeedPoint(2_000, 1.0)),
            colorKeys = ColorKeyframes(
                mapOf(
                    ColorKeyGroup.BASIC to listOf(
                        ColorKey(1_600, ColorAdjust(exposure = 0.25f)),
                        ColorKey(2_000, ColorAdjust(exposure = 0.75f))
                    )
                )
            )
        )
        val analysis = MotionAnalysis(
            640,
            360,
            listOf(MotionSample(500, Pose()), MotionSample(1_500, Pose(1.0)))
        )
        val layer =
            AdjustmentLayer(id = "layer", startMs = 1_200, adjust = ColorAdjust(exposure = 0.5f))
        val slots = listOf(slot(first), slot(next))
        val state = PreviewRenderState().apply {
            update(
                PreviewTimeline(listOf(first, next)),
                slots,
                mapOf(first.uri to analysis),
                listOf(layer)
            )
        }
        val firstEffects = requireNotNull(state.bind(slots[0], relativeClock(first)))
        val nextEffects = requireNotNull(state.bind(slots[1], relativeClock(next)))

        assertEquals(0.75f, nextEffects.colorAt(400_000).first.exposure)
        assertEquals(-0.5f, firstEffects.colorAt(900_000).first.exposure)
        assertSame(analysis, firstEffects.stabilizationAt(500_000)?.analysis)
        assertNull(nextEffects.stabilizationAt(400_000))
        assertEquals(emptyList<String>(), nextEffects.adjustmentsAt(397_000).map { it.layerId })
        assertEquals(listOf("layer"), nextEffects.adjustmentsAt(400_000).map { it.layerId })
    }

    @Test
    fun queuedFramesKeepTheirOriginalClipWhenTheSourceSlotIsReplaced() {
        val clip = clip("take", 500, 1_500).copy(adjustments = ColorAdjust(exposure = 0.25f))
        val slot = slot(clip)
        val state = PreviewRenderState().apply {
            update(PreviewTimeline(listOf(clip)), listOf(slot), emptyMap(), emptyList())
        }
        val queued = requireNotNull(state.bind(slot, relativeClock(clip)))
        val recolored = clip.copy(adjustments = ColorAdjust(exposure = 0.5f))
        state.update(PreviewTimeline(listOf(recolored)), listOf(slot), emptyMap(), emptyList())
        assertEquals(0.5f, queued.colorAt(0).first.exposure)

        val replacement = clip.copy(startMs = 800, adjustments = ColorAdjust(exposure = 1f))
        state.update(
            PreviewTimeline(listOf(replacement)),
            listOf(slot(replacement)),
            emptyMap(),
            emptyList()
        )
        assertEquals(0.5f, queued.colorAt(0).first.exposure)
        assertNull(state.bind(slot, relativeClock(clip)))
    }

    @Test
    fun canvasEditsUpdateTheExistingStreamsAndScopeDraftsToTheirClip() {
        val first = clip("take", 500, 1_500)
        val second = clip("next", 1_500, 2_500)
        val slots = listOf(slot(first), slot(second))
        val timeline = PreviewTimeline(listOf(first, second))
        val state = PreviewRenderState()
        state.update(timeline, slots, emptyMap(), emptyList())
        val firstEffects = requireNotNull(state.bind(slots[0], relativeClock(first)))
        val nextEffects = requireNotNull(state.bind(slots[1], relativeClock(second)))
        val background = FrameBackground(kind = BackgroundKind.BLUR)
        val draft = TransformKeyframe(0, x = 0.3f, scale = 1.5f)
        state.update(timeline, slots, emptyMap(), emptyList(), 1f, background)
        state.setDraft("project", first.id, draft)

        val frame = firstEffects.canvasAt(300_000)
        assertEquals(1f, frame.ratio)
        assertEquals(background, frame.background)
        assertEquals(draft, frame.transform)
        assertEquals(0f, nextEffects.canvasAt(0).transform.x)
        state.setDraft(null, null, null)
        assertEquals(0f, firstEffects.canvasAt(300_000).transform.x)
    }

    private fun clip(id: String, start: Long, end: Long) =
        Clip(id, "file:///same-source.mp4", id, 3_000, start, end)

    private fun slot(clip: Clip) =
        PreviewSlot("project", clip.id, clip.uri, clip.startMs, clip.endMs, null)

    private fun relativeClock(clip: Clip) = PreviewFrameClock(0, 0, 0, clip.startMs, clip.endMs)
}
