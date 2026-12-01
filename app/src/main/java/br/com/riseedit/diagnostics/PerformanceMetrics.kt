@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.diagnostics

import androidx.media3.exoplayer.DecoderCounters
import br.com.riseedit.preview.PreviewQuality
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Session totals and bounded latency samples, included in the existing shareable diagnostics. */
internal class PerformanceMetrics {
    private class Preview {
        val seeks = Samples()
        val cuts = Samples()
        var errors7001 = 0L
    }

    private val previews = PreviewQuality.entries.associateWith { Preview() }
    private val motion = Samples()
    private val activeDecoders = mutableSetOf<DecoderCounters>()
    private var rendered = 0L
    private var dropped = 0L

    @Synchronized
    fun firstFrame(mode: PreviewQuality, cut: Boolean, elapsedMs: Long) {
        val preview = previews.getValue(mode)
        val samples = if (cut) preview.cuts else preview.seeks
        samples.add(elapsedMs)
    }

    @Synchronized
    fun frameProcessingError(mode: PreviewQuality) {
        previews.getValue(mode).errors7001++
    }

    @Synchronized
    fun decoderEnabled(counters: DecoderCounters) {
        activeDecoders.add(counters)
    }

    @Synchronized
    fun decoderDisabled(counters: DecoderCounters) {
        if (activeDecoders.remove(counters)) {
            counters.ensureUpdated()
            rendered += counters.renderedOutputBufferCount
            dropped += counters.droppedBufferCount
        }
    }

    @Synchronized
    fun motionAnalysis(elapsedMs: Long, sourceDurationMs: Long) {
        if (sourceDurationMs > 0) {
            motion.add((elapsedMs.toDouble() * MS_PER_MINUTE / sourceDurationMs).roundToLong())
        }
    }

    @Synchronized
    fun report(): String = buildString {
        previews.forEach { (mode, preview) ->
            appendLine("${mode.label} · erros 7001=${preview.errors7001}")
            appendLine("  Seek até o primeiro quadro: ${preview.seeks.summary("ms")}")
            if (mode == PreviewQuality.Fast) {
                appendLine(
                    "  Troca automática de clipe até o primeiro quadro: ${preview.cuts.summary(
                        "ms"
                    )}"
                )
                appendLine("  Quadros descartados pelo decoder: ${frameDropSummary()}")
            }
        }
        appendLine("Análise de movimento (fora do cache): ${motion.summary("ms/min de vídeo")}")
    }

    private fun frameDropSummary(): String {
        var renderedNow = rendered
        var droppedNow = dropped
        activeDecoders.forEach {
            it.ensureUpdated()
            renderedNow += it.renderedOutputBufferCount
            droppedNow += it.droppedBufferCount
        }
        val total = renderedNow + droppedNow
        if (total == 0L) return "sem amostras"
        val percent = String.format(Locale.ROOT, "%.2f", droppedNow * 100.0 / total)
        return "$droppedNow/$total ($percent%)"
    }

    private class Samples {
        private val last = ArrayDeque<Long>()
        private var count = 0L

        fun add(value: Long) {
            if (last.size == MAX_SAMPLES) last.removeFirst()
            last.addLast(value)
            count++
        }

        fun summary(unit: String): String {
            if (last.isEmpty()) return "sem amostras"
            val sorted = last.sorted()
            fun percentile(q: Double) = sorted[ceil(sorted.size * q).toInt() - 1]
            return "p50=${percentile(
                0.5
            )} $unit, p95=${percentile(0.95)} $unit (n=${last.size}/$count)"
        }
    }

    private companion object {
        const val MAX_SAMPLES = 256
        const val MS_PER_MINUTE = 60_000L
    }
}
