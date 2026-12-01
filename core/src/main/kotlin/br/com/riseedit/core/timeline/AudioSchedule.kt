package br.com.riseedit.core.timeline

import br.com.riseedit.core.AudioClip
import br.com.riseedit.core.Project
import br.com.riseedit.core.audibleAudio
import kotlin.math.min

/**
 * Audio timing shared with the export: a clip starts at its offset, ends at the project boundary
 * if necessary, and applies its fade envelope over the playable duration.
 */
object AudioSchedule {
    data class Cue(val sourceMs: Long, val gain: Float)

    class Item internal constructor(val audio: AudioClip, val durationMs: Long) {
        val endMs get() = audio.offsetMs + durationMs

        fun cueAt(globalMs: Long): Cue? = cue(audio, durationMs, globalMs)
    }

    /** Keeps the live items first, then the nearest upcoming and recently played items. */
    class Window(project: Project) {
        private val projectMs = project.durationMs
        private val items = layers(project).asSequence()
            .filter { it.volume > 0f }
            .sortedBy { it.offsetMs }
            .map { Item(it, playableMs(it, projectMs)) }
            .toList()

        fun around(globalMs: Long): List<Item> {
            val position = globalMs.coerceIn(0, projectMs)
            val start = (position - LOOK_BEHIND_MS).coerceAtLeast(0)
            val end = position + minOf(projectMs - position, LOOK_AHEAD_MS)
            val nearby = items.asSequence().takeWhile { it.audio.offsetMs <= end }
                .filter { it.endMs > start }
                .toList()
            val (recent, remaining) = nearby.partition { it.endMs <= position }
            return remaining + recent.sortedByDescending { it.endMs }
        }
    }

    fun playableMs(audio: AudioClip, projectMs: Long) =
        min(audio.durationMs, projectMs - audio.offsetMs).coerceAtLeast(0)

    fun at(audio: AudioClip, projectMs: Long, globalMs: Long): Cue? =
        cue(audio, playableMs(audio, projectMs), globalMs)

    private fun cue(audio: AudioClip, durationMs: Long, globalMs: Long): Cue? {
        val local = globalMs - audio.offsetMs
        if (audio.muted || local !in 0 until durationMs) return null
        val fade = min(audio.fadeMs, durationMs / 2)
        val env = if (fade <= 0) {
            1f
        } else {
            minOf(1f, local.toFloat() / fade, (durationMs - local).toFloat() / fade)
        }
        return Cue(audio.startMs + local, audio.volume * env)
    }

    /** Items the preview must mount (same filter as the export). */
    fun layers(project: Project) = project.audibleAudio()

    private const val LOOK_BEHIND_MS = 2_000L
    private const val LOOK_AHEAD_MS = 5_000L
}
