package br.com.riseedit.editor

import android.content.Context
import br.com.riseedit.MotionAnalysisProgress
import br.com.riseedit.MotionAnalyzer
import br.com.riseedit.core.Clip
import br.com.riseedit.core.MediaFault
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.media.DeviceCapability
import br.com.riseedit.media.displayMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One background analysis at a time. Results are applied to the current revision of the clip. */
internal class MotionCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val document: EditorDocument,
    private val preview: EditorPreview
) {
    private data class Request(
        val projectId: String,
        val clipId: String,
        val uri: String,
        val enableWhenDone: Boolean
    )

    private val pending = ArrayDeque<Request>()
    private var worker: Job? = null
    private var active: Request? = null
    private var activeJob: Job? = null

    init {
        scope.launch {
            document.state.map { it.project }.distinctUntilChanged().collect {
                val removed = pending.filter { currentClip(it) == null }
                pending.removeAll(removed.toSet())
                removed.forEach { mark(it, null) }
                if (active?.let { currentClip(it) == null } == true) activeJob?.cancel()
            }
        }
    }

    fun analyze() {
        val state = document.current
        val clip = state.project.clips.getOrNull(state.selected) ?: return
        if (clip.id in state.motionAnalyses) return
        val request = Request(state.project.id, clip.id, clip.uri, clip.uri !in state.analyzed)
        pending.addLast(request)
        mark(request, MotionAnalysisProgress())
        if (worker != null) return
        val job = scope.launch(start = CoroutineStart.LAZY) { drain() }
        worker = job
        job.start()
    }

    fun cancel(clipId: String) {
        val projectId = document.current.project.id
        pending.firstOrNull { it.projectId == projectId && it.clipId == clipId }?.let {
            pending.remove(it)
            mark(it, null)
        }
        if (active?.projectId == projectId && active?.clipId == clipId) activeJob?.cancel()
    }

    private suspend fun drain() {
        try {
            while (pending.isNotEmpty()) {
                val request = pending.removeFirst()
                active = request
                val job = scope.launch(start = CoroutineStart.LAZY) { analyze(request) }
                activeJob = job
                job.start()
                job.join()
                mark(request, null)
                activeJob = null
                active = null
            }
        } finally {
            activeJob?.cancel()
            worker = null
        }
    }

    private suspend fun analyze(request: Request) {
        try {
            if (awaitClip(request) == null) return
            val pausePreview = DeviceCapability.profile(context).maxDecoders <= 2
            val clip = awaitClip(request) ?: return
            val result = measure(request, clip, pausePreview)
            if (awaitClip(request) == null) return
            withContext(Dispatchers.IO) { document.store.saveAnalysis(clip.uri, result) }
            val latest = awaitClip(request) ?: return
            apply(request, latest, result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (currentClip(request) != null) {
                document.message(
                    (error as? MediaFault)?.displayMessage()
                        ?: "Análise falhou: ${error.localizedMessage}"
                )
            }
        }
    }

    private suspend fun measure(
        request: Request,
        clip: Clip,
        pausePreview: Boolean
    ): MotionAnalysis {
        if (pausePreview) preview.engine.reserveDecoder()
        try {
            mark(request, MotionAnalysisProgress(0f, pausePreview))
            return MotionAnalyzer(context).analyze(clip) {
                mark(request, MotionAnalysisProgress(it, pausePreview))
            }
        } finally {
            if (pausePreview) {
                preview.engine.returnDecoder()
                if (scope.isActive) preview.rebuild()
            }
            mark(request, MotionAnalysisProgress(1f))
        }
    }

    private suspend fun awaitClip(request: Request): Clip? {
        document.state.first { it.busy == null || it.project.id != request.projectId }
        return currentClip(request)
    }

    private fun currentClip(request: Request): Clip? =
        document.current.project.takeIf { it.id == request.projectId }
            ?.clips?.firstOrNull { it.id == request.clipId && it.uri == request.uri }

    private fun apply(request: Request, clip: Clip, analysis: MotionAnalysis) {
        val project = document.current.project
        document.analyses[clip.uri] = analysis
        document.update { it.copy(analyzed = document.analyses.keys.toSet()) }
        val changed = request.enableWhenDone &&
            document.edit(
                project.replace(
                    project.clips.indexOfFirst { it.id == clip.id },
                    clip.copy(stabilization = clip.stabilization.copy(enabled = true))
                )
            )
        if (!changed) preview.rebuild()
        document.message("Análise pronta. ${analysis.unreliableFrames} amostras sem rastreamento.")
    }

    private fun mark(request: Request, progress: MotionAnalysisProgress?) = document.update {
        if (it.project.id != request.projectId) return@update it
        val analyses = if (progress == null) {
            it.motionAnalyses - request.clipId
        } else {
            it.motionAnalyses + (request.clipId to progress)
        }
        it.copy(motionAnalyses = analyses)
    }
}
