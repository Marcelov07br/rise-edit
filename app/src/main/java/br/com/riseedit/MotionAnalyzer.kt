package br.com.riseedit

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import br.com.riseedit.core.Clip
import br.com.riseedit.core.FrameDelta
import br.com.riseedit.core.MediaFault
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.MotionAnalysisEvent
import br.com.riseedit.core.MotionSample
import br.com.riseedit.core.MotionTracking
import br.com.riseedit.diagnostics.Diagnostics
import br.com.riseedit.motion.AnalysisGeometry
import br.com.riseedit.motion.CodecFrameSource
import br.com.riseedit.motion.FeatureTracker
import br.com.riseedit.motion.GrayFrameSource
import br.com.riseedit.motion.MotionAnalysisCache
import br.com.riseedit.motion.RetrieverFrameSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat

/**
 * Global rigid motion analysis. Frames come from a sequential MediaCodec decode (fast path) or,
 * if the device codec output cannot be read, from per-frame MediaMetadataRetriever seeks.
 * UI-agnostic: collect [analysisFlow] for progress and the result; results are cached per source.
 */
class MotionAnalyzer(
    private val context: Context,
    private val cache: MotionAnalysisCache? = MotionAnalysisCache(context)
) {
    fun analysisFlow(clip: Clip): Flow<MotionAnalysisEvent> = channelFlow {
        val (uri, geometry) = analysisInput(clip)
        val cached = cache?.load(clip.uri, uri.toString(), geometry)
        if (cached != null) {
            send(MotionAnalysisEvent.Finished(cached, fromCache = true))
            return@channelFlow
        }
        val startedMs = SystemClock.elapsedRealtime()
        var lastPercent = -1
        val analysis = analyzeUncached(clip, uri, geometry) { fraction ->
            val percent = (fraction * 100).toInt()
            if (percent != lastPercent) {
                lastPercent = percent
                trySend(MotionAnalysisEvent.Progress(fraction))
            }
        }
        Diagnostics.performance.motionAnalysis(
            SystemClock.elapsedRealtime() - startedMs,
            clip.sourceDurationMs
        )
        runCatching { cache?.save(clip.uri, uri.toString(), analysis) }
        send(MotionAnalysisEvent.Finished(analysis, fromCache = false))
    }.buffer(Channel.CONFLATED).flowOn(Dispatchers.Default)

    suspend fun analyze(clip: Clip, progress: (Float) -> Unit): MotionAnalysis {
        var result: MotionAnalysis? = null
        analysisFlow(clip).collect { event ->
            when (event) {
                is MotionAnalysisEvent.Progress -> progress(event.fraction)
                is MotionAnalysisEvent.Finished -> result = event.analysis
            }
        }
        progress(1f)
        return requireNotNull(result)
    }

    private suspend fun analyzeUncached(
        clip: Clip,
        uri: Uri,
        geometry: AnalysisGeometry,
        progress: (Float) -> Unit
    ): MotionAnalysis {
        check(OpenCVLoader.initLocal()) { "OpenCV não pôde iniciar neste aparelho." }
        require(clip.sourceDurationMs <= MAX_DURATION_MS) {
            "Nesta versão, analise vídeos de até 20 minutos."
        }
        val fast = CodecFrameSource(context, uri, geometry.rotationDegrees ?: 0)
        return try {
            track(fast, clip, progress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediaFault) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception
        ) {
            Log.w(TAG, "MediaCodec analysis failed; falling back to MediaMetadataRetriever", e)
            require(clip.sourceDurationMs <= LEGACY_MAX_DURATION_MS) {
                "Este aparelho não decodificou o vídeo em sequência; analise trechos de até 2 minutos."
            }
            track(
                RetrieverFrameSource(context, uri, clip.sourceDurationMs, geometry),
                clip,
                progress
            )
        }
    }

    private suspend fun track(
        source: GrayFrameSource,
        clip: Clip,
        progress: (Float) -> Unit
    ): MotionAnalysis {
        val previous = Mat()
        var firstMs = -1L
        val deltas = mutableListOf<FrameDelta>()
        var width = 0
        var height = 0
        try {
            source.read(MIN_INTERVAL_MS, progress) { timeMs, gray ->
                width = gray.cols()
                height = gray.rows()
                if (previous.empty()) {
                    firstMs = timeMs
                } else {
                    val match = FeatureTracker.estimate(previous, gray)
                    deltas += FrameDelta(timeMs, match?.pose, match?.confidence ?: 0.0)
                }
                gray.copyTo(previous)
            }
        } finally {
            previous.release()
        }
        check(firstMs >= 0 && width > 0) { "Nenhum quadro decodificado." }
        val unreliable = deltas.count { it.delta == null }
        if (deltas.isEmpty() ||
            unreliable >= (deltas.size + 1) * 0.5
        ) {
            throw MediaFault.StabilizationNoTexture
        }
        val samples = MotionTracking.trajectory(firstMs, deltas).toMutableList()
        val last = samples.last()
        if (last.timeMs <
            clip.sourceDurationMs
        ) {
            samples +=
                MotionSample(clip.sourceDurationMs, last.pose, last.segment, confidence = 0.0)
        }
        return MotionAnalysis(
            width,
            height,
            samples,
            unreliable,
            source.geometry.aspect ?: width.toDouble() / height,
            source.geometry.rotationDegrees
        )
    }

    private fun analysisInput(clip: Clip): Pair<Uri, AnalysisGeometry> {
        val uri = Uri.parse(clip.effectiveUri(preferProxy = true))
        val geometry = geometryOf(clip, uri)
        val info = clip.sourceInfo
        if (uri.toString() == clip.uri || clip.proxyRequired || info == null) return uri to geometry
        val original = AnalysisGeometry.from(info.width, info.height, info.rotationDegrees)
        val aspect = geometry.aspect
        if (aspect == null || original.aspect == null || aspect / original.aspect in 0.9..1.1) {
            return uri to geometry
        }
        return Uri.parse(clip.uri) to original
    }

    private fun geometryOf(clip: Clip, uri: Uri): AnalysisGeometry = runCatching {
        MediaMetadataRetriever().run {
            try {
                setDataSource(context, uri)
                AnalysisGeometry.from(
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                        ?: 0,
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                        ?: 0,
                    extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                    )?.toIntOrNull()
                )
            } finally {
                release()
            }
        }
    }.getOrElse {
        val info = clip.sourceInfo.takeIf { uri.toString() == clip.uri }
        AnalysisGeometry.from(info?.width ?: 0, info?.height ?: 0, info?.rotationDegrees)
    }

    private companion object {
        const val TAG = "RiseMotion"
        const val MIN_INTERVAL_MS = 15L
        const val MAX_DURATION_MS = 20 * 60_000L
        const val LEGACY_MAX_DURATION_MS = 120_000L
    }
}
