@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import androidx.media3.common.Effect
import br.com.riseedit.StabilizationEffect
import br.com.riseedit.color.AdjustmentLayersEffect
import br.com.riseedit.color.ColorAdjustEffect
import br.com.riseedit.core.AdjustmentLayer
import br.com.riseedit.core.AdjustmentPass
import br.com.riseedit.core.AdjustmentStack
import br.com.riseedit.core.Clip
import br.com.riseedit.core.ColorAdjust
import br.com.riseedit.core.Correction
import br.com.riseedit.core.FrameBackground
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.MotionSmoother
import br.com.riseedit.core.Timeline
import br.com.riseedit.core.TransformKeyframe
import br.com.riseedit.core.color.ColorGrade

/** Converts a GL timestamp back to the source clock of the stream registered with Media3. */
internal data class PreviewFrameClock(
    val rendererOffsetUs: Long,
    val windowOffsetUs: Long,
    val sinkAdjustmentUs: Long,
    val clipStartMs: Long,
    val clipEndMs: Long
) {
    fun sourceMs(presentationTimeUs: Long): Long {
        val windowTimeUs = presentationTimeUs - sinkAdjustmentUs - rendererOffsetUs + windowOffsetUs
        return (clipStartMs + windowTimeUs / 1_000).coerceIn(clipStartMs, clipEndMs)
    }
}

internal class PreviewStreamEffects(
    val colorAt: (Long) -> Pair<ColorAdjust, ColorGrade>,
    val adjustmentsAt: (Long) -> List<AdjustmentPass>,
    val stabilizationAt: (Long) -> StabilizationEffect.Frame?,
    val canvasAt: (Long) -> PreviewCanvasFrame
) {
    fun asEffects(stages: Set<PreviewEffectStage>): List<Effect> = buildList {
        if (PreviewEffectStage.Stabilization in stages) {
            add(PreviewEffectStage.Stabilization.track(StabilizationEffect.live(stabilizationAt)))
        }
        if (PreviewEffectStage.Color in stages) {
            add(PreviewEffectStage.Color.track(ColorAdjustEffect.live(colorAt)))
        }
        if (PreviewEffectStage.Adjustments in stages) {
            add(PreviewEffectStage.Adjustments.track(AdjustmentLayersEffect.live(adjustmentsAt)))
        }
        if (PreviewEffectStage.Canvas in stages) {
            add(PreviewEffectStage.Canvas.track(PreviewCanvasEffect(canvasAt)))
        }
    }
}

/** Main-thread edits publish one immutable snapshot. Each GL stream holds its own clip key. */
internal class PreviewRenderState {
    private data class Motion(val analysis: MotionAnalysis, val corrections: List<Correction>)

    private data class ClipState(
        val timeline: PreviewTimeline,
        val index: Int,
        val motion: Motion?
    ) {
        val clip: Clip get() = timeline.clips[index]
        fun projectMs(sourceMs: Long) =
            timeline.globalPosition(index, sourceMs - clip.startMs, placeholder = false)
    }

    private data class Snapshot(
        val clips: Map<PreviewSlot, ClipState> = emptyMap(),
        val layers: List<AdjustmentLayer> = emptyList(),
        val ratio: Float = 0f,
        val background: FrameBackground = FrameBackground()
    )

    private data class Draft(
        val projectId: String,
        val clipId: String,
        val transform: TransformKeyframe
    )

    @Volatile
    private var draft: Draft? = null

    @Volatile
    private var snapshot = Snapshot()

    fun update(
        timeline: PreviewTimeline,
        slots: List<PreviewSlot>,
        analyses: Map<String, MotionAnalysis>,
        layers: List<AdjustmentLayer>,
        ratio: Float = 0f,
        background: FrameBackground = FrameBackground()
    ) {
        val previous = snapshot
        val next = slots.withIndex().associate { (index, slot) ->
            val clip = timeline.clips[index]
            val motion = motionFor(clip, analyses[clip.uri], previous.clips[slot])
            slot to ClipState(timeline, index, motion)
        }
        snapshot = Snapshot(next, layers.toList(), ratio, background)
    }

    fun setDraft(projectId: String?, clipId: String?, transform: TransformKeyframe?): Boolean {
        val next = if (projectId != null && clipId != null && transform != null) {
            Draft(projectId, clipId, transform)
        } else {
            null
        }
        if (draft == next) return false
        draft = next
        return true
    }

    private fun motionFor(clip: Clip, analysis: MotionAnalysis?, previous: ClipState?): Motion? {
        if (!clip.stabilization.enabled || analysis == null) return null
        val previousMotion = previous?.motion
        if (previousMotion?.analysis === analysis &&
            previous.clip.stabilization == clip.stabilization
        ) {
            return previousMotion
        }
        return Motion(
            analysis,
            MotionSmoother.corrections(analysis, clip.stabilization, clip.startMs, clip.endMs)
        )
    }

    fun bind(slot: PreviewSlot, clock: PreviewFrameClock): PreviewStreamEffects? {
        var last = snapshot
        if (slot !in last.clips) return null
        // These callbacks run on the stream's GL thread. Retired streams drain with the
        // last values they saw while their own slot was still in the edit.
        fun activeSnapshot(): Snapshot {
            val current = snapshot
            if (slot in current.clips) last = current
            return last
        }
        return PreviewStreamEffects(
            colorAt = { us ->
                val clip = activeSnapshot().clips.getValue(slot).clip
                clip.colorAt(clock.sourceMs(us))
            },
            adjustmentsAt = { us ->
                val current = activeSnapshot()
                val position = current.clips.getValue(slot).projectMs(clock.sourceMs(us))
                AdjustmentStack.at(current.layers, position)
            },
            stabilizationAt = { us ->
                val clip = activeSnapshot().clips.getValue(slot)
                clip.stabilizationAt(clock.sourceMs(us))
            },
            canvasAt = { us ->
                canvasFrame(activeSnapshot(), slot, clock.sourceMs(us))
            }
        )
    }

    private fun canvasFrame(
        current: Snapshot,
        slot: PreviewSlot,
        sourceMs: Long
    ): PreviewCanvasFrame {
        val state = current.clips.getValue(slot)
        val clip = state.clip
        val key =
            draft?.takeIf { it.projectId == slot.projectId && it.clipId == slot.id }?.transform
                ?: Timeline.keyframe(clip, sourceMs)
        val local = state.projectMs(sourceMs) - state.timeline.starts[state.index]
        val fade = minOf(clip.fadeMs, clip.durationMs / 2)
        val gain = if (fade > 0) {
            (minOf(local, clip.durationMs - local).toFloat() / fade).coerceIn(0f, 1f)
        } else {
            1f
        }
        return PreviewCanvasFrame(current.ratio, current.background, clip.orientation, key, gain)
    }

    private fun ClipState.stabilizationAt(sourceMs: Long): StabilizationEffect.Frame? {
        val tracked = motion ?: return null
        if (tracked.corrections.isEmpty()) return null
        return StabilizationEffect.Frame(
            MotionSmoother.at(tracked.corrections, sourceMs),
            tracked.analysis,
            clip.stabilization.warpAmount
        )
    }
}
