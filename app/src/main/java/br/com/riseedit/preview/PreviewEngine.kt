@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class])
package br.com.riseedit.preview

import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import br.com.riseedit.VideoEngine
import br.com.riseedit.core.Clip
import br.com.riseedit.core.MediaFault
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.Project
import br.com.riseedit.diagnostics.Diagnostics
import br.com.riseedit.media.DeviceCapability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PreviewQuality(val label: String) { Fast("Rápida"), Faithful("Fiel") }

/** Main-thread owner. Only one engine holds decoding resources; fast is the default, without a GL graph. */
@MainThread
class PreviewEngine(
    context: Context,
    private val scope: CoroutineScope,
    private val onChanged: () -> Unit,
    private val onMessage: (String) -> Unit
) {
    private val context = context.applicationContext
    private var project = Project()
    private var timeline = PreviewTimeline(project.clips)
    private var analyses = emptyMap<String, MotionAnalysis>()
    private var suppliedFaults = emptyMap<String, MediaFault>()
    private val runtimeFaults = mutableMapOf<String, MediaFault>()
    private val fastRecovery = FastPreviewRecovery(this.context, onMessage)
    private var fast: FastPreview? = FastPreview(this.context)
    private var faithful: FaithfulPreview? = null
    private var lastPlayer: Player = fast!!.player
    private var lastPosition = 0L
    private var playing = false
    private var muted = false
    private var scrubbing = false
    val isScrubbing: Boolean get() = scrubbing
    /** 0.19.3: live scrub on the fast player: coalesced CLOSEST_SYNC seeks, EXACT on release. */
    private val scrubber = ScrubSeeker({ ms -> guard { fast?.seek(ms) } }, android.os.SystemClock::elapsedRealtime)
    private var scrubTarget: Long? = null
    /** Compose state: the picture is older than the dragged position (UI shows a film-strip thumbnail). */
    private val scrubPendingState = androidx.compose.runtime.mutableStateOf(false)
    val scrubPending: Boolean get() = scrubPendingState.value
    private fun syncScrubPending() { scrubPendingState.value = scrubbing && fast != null && scrubber.waitingForFrame }
    private var released = false
    private var revision = 0L
    private var pending: Job? = null
    private val playback = MutableStateFlow(PlayheadSnapshot(project.id))
    internal val playhead = playback.asStateFlow()
    private val ticker: Job
    var quality: PreviewQuality = PreviewQuality.Fast
        private set
    /** Fiel is the default; Rápida is an optional scrub mode. */
    var requestedQuality: PreviewQuality = PreviewQuality.Faithful
        private set
    /** Why Fiel is not running although it was requested; shown explicitly instead of silently dropping layers. */
    var degraded: String? = null
        private set
    /** Number of CompositionPlayer instances created; lets tests prove edits reuse the player. */
    var faithfulPlayersCreated = 0
        private set
    val player: Player get() = lastPlayer
    val positionMs: Long get() = scrubTarget?.takeIf { scrubbing } ?: runCatching { fast?.positionMs ?: faithful?.player?.currentPosition ?: lastPosition }
        .getOrDefault(lastPosition).coerceIn(0, timeline.durationMs)
    val durationMs: Long get() = timeline.durationMs
    val activeClip: Clip? get() = project.clips.getOrNull(playback.value.clipIndex)
    val activeSourceMs: Long get() = playback.value.sourceMs
    val fault: MediaFault? get() = playback.value.fault
    init {
        listen(lastPlayer)
        ticker = scope.launch(Dispatchers.Main.immediate) {
            while (isActive) {
                updatePlayback()
                delay(33)
            }
        }
    }

    fun update(project: Project, analyses: Map<String, MotionAnalysis>, faults: Map<String, MediaFault>,
               positionMs: Long, quality: PreviewQuality = this.quality) {
        if (released) return
        pending?.cancel(); revision++
        requestedQuality = quality
        val projectChanged = this.project.id != project.id
        if (projectChanged) runtimeFaults.clear()
        else runtimeFaults.keys.toList().forEach { id ->
            if (this.project.clips.find { it.id == id }?.effectiveUri(true) != project.clips.find { it.id == id }?.effectiveUri(true)) runtimeFaults.remove(id)
        }
        this.project = project; timeline = PreviewTimeline(project.clips)
        this.analyses = analyses.toMap(); suppliedFaults = faults.toMap()
        lastPosition = positionMs.coerceIn(0, project.durationMs)
        if (project.clips.isEmpty()) playing = false
        if (quality == PreviewQuality.Fast || project.clips.isEmpty()) {
            guard { activateFast(lastPosition) }
        } else {
            fast?.let { preview ->
                guard {
                    preview.update(project, allFaults(), this.analyses, lastPosition)
                    preview.tick(muted)
                }
            }
            val requestedRevision = revision
            val snapshotAnalyses = this.analyses
            pending = scope.launch(Dispatchers.Main.immediate) {
                delay(200)
                try {
                    val missing = (project.clips + project.overlays.map { it.clip }).any { allFaults().containsKey(it.id) }
                    if (missing) { fallback("A prévia fiel está indisponível enquanto houver arquivos ausentes."); return@launch }
                    val needed = 1 + project.overlays.count { it.offsetMs < project.durationMs }
                    // An idle renderer releases its decoder before a first-use capacity measurement.
                    lastPosition = this@PreviewEngine.positionMs
                    fast?.player?.pause(); fast?.player?.stop()
                    val capacity = DeviceCapability.profile(context).maxDecoders
                    if (needed > capacity) { fallback("Este aparelho não tem recursos para a prévia fiel com essas camadas."); return@launch }
                    val composition = withContext(Dispatchers.Default) { VideoEngine.composition(project, snapshotAnalyses, preview = true) }
                    ensureActive()
                    if (requestedRevision != revision || released) return@launch
                    val resumeAt = this@PreviewEngine.positionMs
                    val reused = faithful
                    val next = if (reused != null) {
                        // An edit replaces the composition on the same player: no new decoders or surface.
                        reused
                    } else {
                        releasePlayers()
                        FaithfulPreview(context).also { faithfulPlayersCreated++; listen(it.player) }
                    }
                    faithful = next; lastPlayer = next.player; this@PreviewEngine.quality = PreviewQuality.Faithful
                    degraded = null
                    next.prepare(composition, resumeAt)
                    next.player.volume = if (muted) 0f else 1f
                    next.player.setScrubbingModeEnabled(scrubbing)
                    next.player.playWhenReady = playing
                    notifyChanged()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { fallback("A prévia fiel não pôde ser preparada. A prévia rápida continua disponível.") }
            }
        }
        publishPlayhead()
    }

    fun seek(ms: Long) {
        if (released) return
        lastPosition = ms.coerceIn(0, project.durationMs)
        if (scrubbing && fast != null) {
            scrubTarget = lastPosition
            scrubber.request(lastPosition)
            syncScrubPending()
            notifyChanged()
            return
        }
        guard { fast?.seek(lastPosition); faithful?.seek(lastPosition); fast?.tick(muted) }
        notifyChanged()
    }
    fun togglePlay() {
        if (released || project.clips.isEmpty()) return
        if (!playing && (positionMs >= project.durationMs - 1 || player.playbackState == Player.STATE_ENDED)) seek(0)
        playing = !playing
        guard { player.playWhenReady = playing; faithful?.resetWatchdog() }
        notifyChanged()
    }
    fun pause() {
        if (released) return
        val wasPreparing = pending?.isActive == true
        lastPosition = positionMs
        pending?.cancel(); revision++; playing = false
        guard {
            player.pause(); faithful?.resetWatchdog()
            if (wasPreparing && fast != null && player.playbackState == Player.STATE_IDLE) activateFast(lastPosition)
        }
    }
    /** Reprepare after returning from a lifecycle/processing suspension, preserving the requested mode. */
    fun resume() {
        if (!released) update(project, analyses, suppliedFaults, lastPosition, requestedQuality)
    }
    /** Free renderer resources while import, proxy conversion or motion analysis owns the codecs. */
    fun pauseForProcessing() {
        if (released) return
        pending?.cancel(); revision++; playing = false
        lastPosition = positionMs
        guard { player.pause(); player.stop(); faithful?.resetWatchdog() }
    }
    fun scrubbing(enabled: Boolean) {
        if (released) return
        scrubbing = enabled
        guard {
            fast?.scrubbing(enabled)
            faithful?.player?.setScrubbingModeEnabled(enabled); faithful?.resetWatchdog()
        }
        if (!enabled) {
            // Release: one exact seek to where the finger stopped (the paused color overlay follows).
            scrubber.reset()
            scrubTarget?.let { target -> lastPosition = target; guard { fast?.seek(target); fast?.tick(muted) } }
            scrubTarget = null
        }
        syncScrubPending()
        notifyChanged()
    }
    fun setMuted(enabled: Boolean) {
        muted = enabled
        if (!released) guard { fast?.tick(muted); faithful?.player?.volume = if (muted) 0f else 1f }
    }
    private fun updatePlayback() {
        if (released) return
        guard {
            fast?.tick(muted)
            if (scrubbing) { scrubber.poll(); syncScrubPending() } else lastPosition = positionMs
            if (player.playbackState == Player.STATE_ENDED) playing = false
            if (faithful?.stalled(playing, scrubbing) == true) fallback("A prévia Fiel parou de responder neste vídeo; usando a Rápida.")
        }
        publishPlayhead()
    }

    private fun publishPlayhead() {
        if (released) return
        playback.value = timeline.samplePlayhead(
            project.id,
            positionMs,
            fast.takeUnless { scrubbing && scrubTarget != null },
            player.isPlaying
        ) { suppliedFaults[it] ?: runtimeFaults[it] }
    }

    private fun notifyChanged() {
        publishPlayhead()
        onChanged()
    }

    fun release() {
        if (released) return
        released = true; pending?.cancel(); ticker.cancel(); releasePlayers()
    }

    private fun allFaults() = suppliedFaults + runtimeFaults
    private fun activateFast(positionMs: Long) {
        val changed = fast == null
        if (changed) {
            releasePlayers()
            fast = FastPreview(context, fastRecovery.effects)
            lastPlayer = fast!!.player
            listen(lastPlayer)
        }
        quality = PreviewQuality.Fast
        fast!!.update(project, allFaults(), analyses, positionMs)
        fast!!.tick(muted)
        fast!!.scrubbing(scrubbing)
        fast!!.player.playWhenReady = playing
        if (changed) notifyChanged()
    }
    fun clearDegraded() { degraded = null }
    private fun fallback(message: String) {
        br.com.riseedit.diagnostics.Diagnostics.log("prévia", "fiel → rápida: $message")
        degraded = message
        val position = positionMs
        pending?.cancel(); revision++
        requestedQuality = PreviewQuality.Fast
        guard { activateFast(position) }
        onMessage(message)
        notifyChanged()
    }
    private fun releasePlayers() {
        lastPosition = positionMs
        runCatching { faithful?.release() }; faithful = null
        runCatching { fast?.release() }; fast = null
    }
    private fun listen(source: Player) {
        PreviewPlaybackMetrics.attach(source)
        source.addListener(
            PreviewPlayerEvents(
                isCurrent = { !released && source === player },
                onError = ::failed,
                onFrame = {
                    scrubber.frameRendered()
                    syncScrubPending()
                    notifyChanged()
                },
                onPlaying = ::notifyChanged,
                onTransition = {
                    fast?.tick(muted)
                    notifyChanged()
                }
            )
        )
    }
    private inline fun guard(block: () -> Unit) {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { failed(error) }
    }
    /** 0.19.2: the empty-frame-queue failure gets one retry in FrameCompat mode, then Rápida. */
    private fun faithfulFailed(error: Exception) {
        if (!br.com.riseedit.media.FrameCompat.isFrameRegistrationFailure(error) || br.com.riseedit.media.FrameCompat.tolerant) {
            fallback(FAITHFUL_FAILED); return
        }
        br.com.riseedit.media.FrameCompat.enable(context)
        br.com.riseedit.diagnostics.Diagnostics.log("cor", "fiel: modo compatível de quadros ativado; recriando a prévia")
        val position = positionMs
        releasePlayers()
        update(project, analyses, suppliedFaults, position, PreviewQuality.Faithful)
    }
    private fun failed(error: Exception) {
        br.com.riseedit.diagnostics.Diagnostics.log("prévia", "erro do player (${quality.label})", error)
        br.com.riseedit.diagnostics.ColorDiagnostics.report(context, "prévia ${quality.label}", error, project)
        if (faithful != null) { faithfulFailed(error); return }
        val position = positionMs
        if (fastRecovery.recover(error, fast?.usesFrameCompat) { restartFast(position) }) return
        val clip = fast?.currentIndex?.let { project.clips.getOrNull(it) } ?: activeClip
        if (clip == null || allFaults().containsKey(clip.id)) {
            playing = false
            runCatching { player.pause() }
            onMessage("A prévia está indisponível para este trecho.")
            return
        }
        runtimeFaults[clip.id] = MediaFault.PreviewFailed(technical(error), error)
        runCatching { activateFast(position) }.onFailure { playing = false; runCatching { player.pause() } }
        onMessage("Um clipe não pôde ser reproduzido. Sua posição foi preservada na timeline.")
        notifyChanged()
    }

    private fun restartFast(position: Long) {
        releasePlayers()
        runCatching { activateFast(position) }.onFailure {
            playing = false
            Diagnostics.log("prévia", "rápida: a reabertura da prévia falhou", it)
        }
        notifyChanged()
    }
}

internal const val FAITHFUL_FAILED = "A prévia Fiel falhou neste vídeo; usando a Rápida. A exportação é separada e avisa se falhar."

internal fun technical(error: Throwable): String {
    val code = (error as? PlaybackException)?.let { "${it.errorCodeName} (${it.errorCode})" }
    var root: Throwable = error
    while (root.cause != null && root.cause !== root) root = root.cause!!
    return listOfNotNull(code, "${root.javaClass.simpleName}: ${root.message}").joinToString(" · ")
}
