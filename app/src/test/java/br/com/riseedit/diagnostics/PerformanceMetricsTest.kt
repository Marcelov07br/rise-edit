@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.diagnostics

import androidx.media3.exoplayer.DecoderCounters
import br.com.riseedit.preview.PreviewQuality
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceMetricsTest {
    @Test
    fun keepsTheLast256LatencySamplesAndCountsAllOfThem() {
        val metrics = PerformanceMetrics()
        (1L..300L).forEach { metrics.firstFrame(PreviewQuality.Fast, cut = false, elapsedMs = it) }
        metrics.firstFrame(PreviewQuality.Fast, cut = true, elapsedMs = 23)
        metrics.frameProcessingError(PreviewQuality.Faithful)

        val report = metrics.report()
        assertTrue(report.contains("p50=172 ms, p95=288 ms (n=256/300)"))
        assertTrue(report.contains("Troca automática de clipe até o primeiro quadro: p50=23 ms"))
        assertTrue(report.contains("Fiel · erros 7001=1"))
    }

    @Test
    fun countsAnActiveAndAReleasedDecoderExactlyOnce() {
        val metrics = PerformanceMetrics()
        val decoder = DecoderCounters().apply {
            renderedOutputBufferCount = 18
            droppedBufferCount = 2
        }
        metrics.decoderEnabled(decoder)
        assertTrue(metrics.report().contains("2/20 (10.00%)"))
        metrics.decoderDisabled(decoder)
        metrics.decoderDisabled(decoder)
        assertTrue(metrics.report().contains("2/20 (10.00%)"))
    }

    @Test
    fun normalizesAnalysisTimeBySourceDuration() {
        val metrics = PerformanceMetrics()
        metrics.motionAnalysis(elapsedMs = 250, sourceDurationMs = 30_000)
        metrics.motionAnalysis(elapsedMs = 500, sourceDurationMs = 0)

        assertTrue(
            metrics.report().contains("p50=500 ms/min de vídeo, p95=500 ms/min de vídeo (n=1/1)")
        )
    }
}
