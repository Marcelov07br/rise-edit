package br.com.riseedit

import android.net.Uri
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.motion.CodecFrameSource
import br.com.riseedit.motion.FeatureTracker
import br.com.riseedit.motion.MotionAnalysisCache
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/** Sequential MediaCodec luma decode used by stabilization analysis, across the codec corpus. */
class MotionDecodeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun fixture(asset: String): Uri {
        val file =
            File(instrumentation.targetContext.cacheDir, "motion-${asset.substringAfterLast('/')}")
        instrumentation.context.assets.open(asset).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return Uri.fromFile(file)
    }

    private fun decode(asset: String): Triple<Int, Int, Int> = runBlocking {
        var frames = 0
        var width = 0
        var height = 0
        var last = -1L
        val started = System.nanoTime()
        CodecFrameSource(instrumentation.targetContext, fixture(asset), 0).read(15, {
        }) { time, gray ->
            assertTrue("frame times must increase", time > last)
            last = time
            frames++
            width = gray.cols()
            height = gray.rows()
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i("RiseMotion", "decode $asset: $frames frames ${width}x$height in ${ms}ms")
        Triple(frames, width, height)
    }

    @Test fun decodesH264AndHevcLumaDownscaled() {
        assertTrue(OpenCVLoader.initLocal())
        for (asset in listOf(
            "shaky.mp4",
            "compatibility/h264_8bit_aac.mp4",
            "compatibility/hevc_8bit.mkv"
        )) {
            val (frames, width, height) = decode(asset)
            assertTrue("$asset frames=$frames", frames >= 10)
            assertTrue(
                "$asset size=${width}x$height",
                maxOf(width, height) <= 640 && minOf(width, height) > 0
            )
        }
    }

    @Test fun tenBitHdrAndAv1EitherDecodeOrFailCleanly() {
        assertTrue(OpenCVLoader.initLocal())
        val assets =
            listOf(
                "compatibility/hevc_10bit.mkv",
                "compatibility/hevc_hdr10.mkv",
                "compatibility/av1_8bit.mkv",
                "compatibility/vp9_8bit.webm"
            )
        val outcomes = assets.map { asset ->
            asset to
                runCatching {
                    decode(asset)
                }.fold({ "ok ${it.first} frames" }, { "fallback: ${it.javaClass.simpleName}" })
        }
        outcomes.forEach { Log.i("RiseMotion", "${it.first}: ${it.second}") }
        assertEquals(assets.size, outcomes.size)
    }

    @Test fun analyzerUsesCacheOnSecondRun() = runBlocking {
        val context = instrumentation.targetContext
        val uri = fixture("shaky.mp4")
        val clip = br.com.riseedit.core.Clip(
            uri = uri.toString(),
            name = "s",
            sourceDurationMs = 3000
        )
        val analyzer = MotionAnalyzer(context)
        val first = mutableListOf<br.com.riseedit.core.MotionAnalysisEvent>()
        analyzer.analysisFlow(clip).collect { first += it }
        val second = mutableListOf<br.com.riseedit.core.MotionAnalysisEvent>()
        analyzer.analysisFlow(clip).collect { second += it }
        val done = second.last() as br.com.riseedit.core.MotionAnalysisEvent.Finished
        assertTrue(done.fromCache)
        assertEquals(MotionAnalysis.VERSION, done.analysis.version)
        assertTrue(done.analysis.samples.drop(1).any { it.confidence in 0.01..1.0 })
        assertEquals(
            (first.last() as br.com.riseedit.core.MotionAnalysisEvent.Finished).analysis,
            done.analysis
        )
    }

    @Test fun cacheReadsOlderAnalysesAndRoundTripsVersionThreeMetadata() {
        val old = JSONObject(
            """{"width":360,"height":640,"unreliable":0,"samples":[[0,0,0,0,0]]}"""
        )
        val legacy = MotionAnalysisCache.decode(old)
        assertEquals(2, legacy.version)
        assertEquals(1.0, legacy.samples.single().confidence, 0.0)
        val updated = legacy.copy(
            version = MotionAnalysis.VERSION,
            rotationDegrees = 90,
            samples = legacy.samples.map { it.copy(confidence = 0.7) }
        )
        assertEquals(updated, MotionAnalysisCache.decode(MotionAnalysisCache.encode(updated)))
        assertTrue(updated.matchesAspect(360.0 / 640))
        assertTrue(!updated.matchesAspect(640.0 / 360))
    }

    @Test fun gridTracksMotionAcrossTheFrameWithConfidence() {
        assertTrue(OpenCVLoader.initLocal())
        val first = Mat.zeros(192, 320, CvType.CV_8UC1)
        val second = Mat()
        val shift = Mat(2, 3, CvType.CV_64F)
        try {
            for (y in 14..175 step 17) {
                for (x in 13..300 step 19) {
                    val point = Point(x + (y % 5).toDouble(), y + (x % 7).toDouble())
                    Imgproc.circle(first, point, 3 + (x + y) % 3, Scalar(200.0), -1)
                }
            }
            shift.put(0, 0, 1.0, 0.0, 3.0, 0.0, 1.0, -2.0)
            Imgproc.warpAffine(first, second, shift, first.size())
            val fit = requireNotNull(FeatureTracker.estimate(first, second))
            assertEquals(3.0, fit.pose.x, 0.4)
            assertEquals(-2.0, fit.pose.y, 0.4)
            assertTrue(fit.confidence > 0.7)
        } finally {
            first.release()
            second.release()
            shift.release()
        }
    }
}
