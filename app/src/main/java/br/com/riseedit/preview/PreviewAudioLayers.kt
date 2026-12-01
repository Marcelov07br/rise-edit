package br.com.riseedit.preview

import br.com.riseedit.core.AudioClip
import br.com.riseedit.core.Project
import br.com.riseedit.core.timeline.AudioSchedule
import br.com.riseedit.diagnostics.Diagnostics
import kotlin.math.abs

/** The pool owns audio outputs. The video playhead is the clock for their position and gain. */
internal class PreviewAudioLayers(private val createOutput: () -> PreviewAudioOutput) {
    private val mounted = mutableMapOf<String, AudioSlot>()
    private val spare = ArrayDeque<PreviewAudioOutput>()
    private val failures = mutableMapOf<String, AudioSchedule.Item>()
    private var schedule: AudioSchedule.Window? = null
    private var projectId: String? = null
    private var durationMs = 0L
    private var audio = emptyList<AudioClip>()

    fun update(project: Project, projectDurationMs: Long) {
        if (projectId != project.id) {
            release()
            failures.clear()
            projectId = project.id
        }
        if (schedule != null && durationMs == projectDurationMs && audio == project.audio) return
        durationMs = projectDurationMs
        audio = project.audio
        schedule = AudioSchedule.Window(project)
        failures.keys.retainAll(audio.map { it.id }.toSet())
    }

    fun tick(positionMs: Long, playing: Boolean, muted: Boolean, timelineSpeed: Float) {
        sync(positionMs, playing, muted, timelineSpeed, seeking = false)
    }

    /** Aligns the outputs to an explicit seek before any of them can resume. */
    fun seek(positionMs: Long) {
        pause()
        sync(positionMs, playing = false, muted = true, timelineSpeed = 1f, seeking = true)
    }

    private fun sync(
        positionMs: Long,
        playing: Boolean,
        muted: Boolean,
        timelineSpeed: Float,
        seeking: Boolean
    ) {
        if (audio.isEmpty() && mounted.isEmpty()) return
        for ((id, slot) in mounted) {
            if (slot.output.failed) failures[id] = slot.item
        }
        val wanted = schedule?.around(positionMs).orEmpty().asSequence()
            .filter { it.endMs > positionMs || it.audio.id in mounted }
            .filterNot { failures[it.audio.id]?.sameMedia(it) == true }
            .take(MAX_OUTPUTS)
            .toList()
        recycleExcept(wanted.mapTo(mutableSetOf()) { it.audio.id })
        for (item in wanted) {
            val id = item.audio.id
            try {
                val slot = mounted.getOrPut(id) {
                    AudioSlot(spare.removeFirstOrNull() ?: createOutput())
                }
                slot.sync(item, positionMs, playing, muted, timelineSpeed, seeking)
            } catch (error: RuntimeException) {
                failures[id] = item
                mounted.remove(id)?.output?.let { runCatching { it.release() } }
                Diagnostics.log("áudio", "falha ao preparar a faixa $id na prévia", error)
            }
        }
    }

    private fun recycleExcept(kept: Set<String>) {
        val entries = mounted.iterator()
        while (entries.hasNext()) {
            val (id, slot) = entries.next()
            if (id in kept) continue
            slot.output.clear()
            spare.addLast(slot.output)
            entries.remove()
        }
    }

    fun pause() = mounted.values.forEach { it.silence() }

    /** Processing and editor exit give the codecs back to the device. */
    fun release() {
        mounted.values.forEach { it.output.release() }
        spare.forEach { it.release() }
        mounted.clear()
        spare.clear()
    }

    private companion object {
        const val MAX_OUTPUTS = 6
    }
}

private class AudioSlot(val output: PreviewAudioOutput) {
    lateinit var item: AudioSchedule.Item
        private set
    private var correction = 1f
    private var realignAfterMs = 0L

    fun sync(
        next: AudioSchedule.Item,
        positionMs: Long,
        playing: Boolean,
        muted: Boolean,
        timelineSpeed: Float,
        seeking: Boolean
    ) {
        val cue = next.cueAt(positionMs)
        val target = cue?.let { it.sourceMs - next.audio.startMs } ?: 0L
        updateMedia(next, target, positionMs, seeking)
        if (cue == null || !playing || !output.ready) {
            silence()
            return
        }
        val gain = if (muted) 0f else cue.gain.coerceIn(0f, 1f)
        follow(target, positionMs, gain, timelineSpeed)
    }

    private fun updateMedia(
        next: AudioSchedule.Item,
        target: Long,
        positionMs: Long,
        seeking: Boolean
    ) {
        if (!::item.isInitialized || !item.sameMedia(next)) {
            silence()
            output.load(next, target)
            realignAfterMs = 0L
        } else if (seeking || item.audio.offsetMs != next.audio.offsetMs) {
            align(target, positionMs)
        }
        item = next
    }

    private fun follow(target: Long, positionMs: Long, gain: Float, timelineSpeed: Float) {
        val drift = target - output.positionMs
        val magnitude = abs(drift)
        val seekThreshold = if (output.running) HARD_MS else DRIFT_MS
        if (positionMs >= realignAfterMs && magnitude >= seekThreshold) {
            align(target, positionMs)
            return
        }
        val threshold = if (correction == 1f) DRIFT_MS else SETTLED_MS
        correction = when {
            magnitude < threshold -> 1f
            drift > 0 -> 1.03f
            else -> 0.97f
        }
        output.play(gain, timelineSpeed * correction)
    }

    fun silence() {
        correction = 1f
        output.pause()
    }

    private fun align(target: Long, positionMs: Long) {
        silence()
        if (output.positionMs != target) output.seek(target)
        // Let a seek finish and the audio sink establish its clock before trying again.
        realignAfterMs = positionMs + REALIGN_INTERVAL_MS
    }

    private companion object {
        const val DRIFT_MS = 40L
        const val SETTLED_MS = 15L
        const val HARD_MS = 100L
        const val REALIGN_INTERVAL_MS = 500L
    }
}

private fun AudioSchedule.Item.sameMedia(other: AudioSchedule.Item): Boolean =
    audio.uri == other.audio.uri &&
        audio.startMs == other.audio.startMs &&
        durationMs == other.durationMs

internal interface PreviewAudioOutput {
    val positionMs: Long
    val ready: Boolean
    val running: Boolean
    val failed: Boolean

    fun load(item: AudioSchedule.Item, positionMs: Long)
    fun seek(positionMs: Long)
    fun play(gain: Float, speed: Float)
    fun pause()
    fun clear()
    fun release()
}
