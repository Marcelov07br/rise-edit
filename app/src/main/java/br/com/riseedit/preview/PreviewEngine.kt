@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.content.Context
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import br.com.riseedit.core.Clip
import br.com.riseedit.core.MediaFault
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.Project
import br.com.riseedit.core.TransformKeyframe
import br.com.riseedit.diagnostics.ColorDiagnostics
import br.com.riseedit.diagnostics.Diagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Main-thread owner of the editor's player and playhead. */
@MainThread
class PreviewEngine(
    context: Context,
    scope: CoroutineScope,
    private val onChanged: () -> Unit,
    private val onMessage: (String) -> Unit
) {
    private val context = context.applicationContext
    private val recovery = FastPreviewRecovery(this.context, onMessage)
    private var preview = FastPreview(this.context, recovery.effects)
    private var project = Project()
    private var timeline = PreviewTimeline(project.clips)
    private var analyses = emptyMap<String, MotionAnalysis>()
    private var suppliedFaults = emptyMap<String, MediaFault>()
    private val runtimeFaults = mutableMapOf<String, MediaFault>()
    private val playback = MutableStateFlow(PlayheadSnapshot(project.id))
    internal val playhead = playback.asStateFlow()
    private var playing = false
    private var muted = false
    private var scrubbing = false
    private var released = false
    private var scrubTarget: Long? = null
    private var reservedPositionMs: Long? = null
    private val scrubber =
        ScrubSeeker({ ms -> guard { preview.seek(ms) } }, SystemClock::elapsedRealtime)
    private val scrubPendingState = mutableStateOf(false)
    val isScrubbing get() = scrubbing
    val scrubPending get() = scrubPendingState.value
    val player: ExoPlayer get() = preview.player
    internal val rendersCanvas get() = preview.rendersCanvas
    internal val limitedEffects get() = recovery.effects.size < PreviewEffectStage.entries.size
    val positionMs: Long get() = reservedPositionMs ?: scrubTarget?.takeIf { scrubbing }
        ?: preview.positionMs
    val durationMs: Long get() = timeline.durationMs
    val activeClip: Clip? get() = project.clips.getOrNull(playback.value.clipIndex)
    val activeSourceMs: Long get() = playback.value.sourceMs
    val fault: MediaFault? get() = playback.value.fault

    init {
        listen(player)
    }

    private val ticker = scope.launch(Dispatchers.Main.immediate) {
        while (isActive) {
            updatePlayback()
            delay(33)
        }
    }

    fun update(
        project: Project,
        analyses: Map<String, MotionAnalysis>,
        faults: Map<String, MediaFault>,
        positionMs: Long
    ) {
        if (released) return
        pruneFaults(project)
        this.project = project
        timeline = PreviewTimeline(project.clips)
        this.analyses = analyses.toMap()
        suppliedFaults = faults.toMap()
        if (project.clips.isEmpty()) playing = false
        val position = positionMs.coerceIn(0, timeline.durationMs)
        if (reservedPositionMs != null) {
            reservedPositionMs = position
        } else {
            guard { prepare(position) }
        }
        publishPlayhead()
    }

    private fun pruneFaults(next: Project) {
        if (project.id != next.id) {
            runtimeFaults.clear()
            scrubber.reset()
            scrubTarget = null
            return
        }
        val oldUris = project.clips.associate { it.id to project.previewUri(it) }
        val newUris = next.clips.associate { it.id to next.previewUri(it) }
        runtimeFaults.keys.retainAll { newUris[it] != null && newUris[it] == oldUris[it] }
    }

    private fun prepare(positionMs: Long) {
        preview.update(project, suppliedFaults + runtimeFaults, analyses, positionMs)
        preview.scrubbing(scrubbing)
        player.playWhenReady = playing
        preview.tick(muted)
    }

    fun seek(ms: Long) {
        if (released) return
        val target = ms.coerceIn(0, timeline.durationMs)
        if (reservedPositionMs != null) {
            reservedPositionMs = target
        } else if (scrubbing) {
            scrubTarget = target
            scrubber.request(target)
            syncScrubPending()
        } else {
            guard { preview.seek(target) }
        }
        publishPlayhead()
    }

    fun scrubbing(enabled: Boolean) {
        if (released || reservedPositionMs != null || scrubbing == enabled) return
        scrubbing = enabled
        guard {
            preview.scrubbing(enabled)
            if (!enabled) finishScrubbing()
        }
        syncScrubPending()
        publishPlayhead()
    }

    private fun finishScrubbing() {
        scrubber.reset()
        val target = scrubTarget
        scrubTarget = null
        if (target != null) preview.seek(target)
    }

    fun togglePlay() {
        if (released || reservedPositionMs != null || project.clips.isEmpty()) return
        if (!playing &&
            (positionMs >= durationMs - 1 || player.playbackState == Player.STATE_ENDED)
        ) {
            seek(0)
        }
        playing = !playing
        guard { player.playWhenReady = playing }
        publishPlayhead()
    }

    fun pause() {
        if (released) return
        playing = false
        guard { player.pause() }
        publishPlayhead()
    }

    /** Free the codecs while import, conversion or motion analysis is running. */
    fun pauseForProcessing() {
        pause()
        if (!released) guard { preview.stop() }
    }

    /** Release the preview codecs while the editor continues to own its timeline and position. */
    internal fun reserveDecoder() {
        if (released || reservedPositionMs != null) return
        reservedPositionMs = positionMs
        scrubbing = false
        scrubTarget = null
        scrubber.reset()
        syncScrubPending()
        pauseForProcessing()
    }

    internal fun returnDecoder() {
        reservedPositionMs = null
    }

    fun setMuted(enabled: Boolean) {
        muted = enabled
        if (!released) guard { preview.tick(muted) }
    }

    internal fun redraw() {
        if (!released) preview.requestRedraw()
    }

    internal fun setTransformDraft(clipId: String?, transform: TransformKeyframe?) {
        if (!released) preview.setTransformDraft(clipId, transform)
    }

    private fun updatePlayback() {
        if (released || reservedPositionMs != null) return
        guard {
            preview.tick(muted)
            if (scrubbing) {
                scrubber.poll()
                syncScrubPending()
            }
            if (player.playbackState == Player.STATE_ENDED) playing = false
        }
        publishPlayhead()
    }

    private fun syncScrubPending() {
        scrubPendingState.value = scrubbing && scrubber.waitingForFrame
    }

    private fun publishPlayhead() {
        if (released) return
        playback.value = timeline.samplePlayhead(
            project.id,
            positionMs,
            preview.takeUnless { reservedPositionMs != null || (scrubbing && scrubTarget != null) },
            reservedPositionMs == null && player.isPlaying
        ) { suppliedFaults[it] ?: runtimeFaults[it] }
    }

    fun release() {
        if (released) return
        released = true
        ticker.cancel()
        preview.release()
    }

    private fun listen(source: ExoPlayer) {
        PreviewPlaybackMetrics.attach(source)
        source.addListener(
            PreviewPlayerEvents(
                isCurrent = { !released && reservedPositionMs == null && source === player },
                onError = ::failed,
                onFrame = {
                    preview.frameRendered()
                    scrubber.frameRendered()
                    syncScrubPending()
                    publishPlayhead()
                },
                onSurface = ::redraw,
                onPlaying = {
                    guard { preview.syncAudio(muted) }
                    publishPlayhead()
                },
                onTransition = {
                    preview.tick(muted)
                    publishPlayhead()
                }
            )
        )
    }

    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed(error)
        }
    }

    private fun failed(error: Exception) {
        Diagnostics.log("prévia", "erro do player", error)
        ColorDiagnostics.report(context, "prévia", error, project)
        val position = positionMs
        if (recovery.recover(error, preview.usesFrameCompat) { restart(position) }) return
        val clip = project.clips.getOrNull(preview.currentIndex) ?: activeClip
        if (clip == null || clip.id in suppliedFaults || clip.id in runtimeFaults) {
            player.pause()
            playing = false
            onMessage("A prévia está indisponível para este trecho.")
            return
        }
        runtimeFaults[clip.id] = MediaFault.PreviewFailed(technical(error), error)
        runCatching { prepare(position) }.onFailure {
            playing = false
            player.pause()
        }
        onMessage("Um clipe não pôde ser reproduzido. Sua posição foi preservada na timeline.")
        publishPlayhead()
    }

    private fun restart(position: Long) {
        val previous = preview
        runCatching {
            preview = FastPreview(context, recovery.effects)
            previous.release()
            listen(player)
            prepare(position)
        }.onFailure {
            playing = false
            player.pause()
            Diagnostics.log("prévia", "a reabertura da prévia falhou", it)
        }
        publishPlayhead()
        onChanged()
    }
}

private fun technical(error: Throwable): String {
    val code = (error as? PlaybackException)?.let { "${it.errorCodeName} (${it.errorCode})" }
    var root = error
    repeat(16) {
        root = root.cause?.takeUnless { it === root } ?: return@repeat
    }
    return listOfNotNull(code, "${root.javaClass.simpleName}: ${root.message}").joinToString(" · ")
}
