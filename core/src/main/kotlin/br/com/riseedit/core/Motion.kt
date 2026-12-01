package br.com.riseedit.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.expm1
import kotlin.math.max
import kotlin.math.sin

/** Rigid pose around the image center. Translation is expressed in analysis pixels. */
data class Pose(val x: Double = 0.0, val y: Double = 0.0, val angle: Double = 0.0) {
    fun compose(other: Pose): Pose = Pose(
        x + cos(angle) * other.x - sin(angle) * other.y,
        y + sin(angle) * other.x + cos(angle) * other.y,
        angle + other.angle
    )

    fun inverse() = Pose(-cos(angle) * x - sin(angle) * y, sin(angle) * x - cos(angle) * y, -angle)

    fun scaled(factor: Double) = Pose(x * factor, y * factor, angle * factor)
}

data class MotionSample(
    val timeMs: Long,
    val pose: Pose,
    val segment: Int = 0,
    val confidence: Double = 1.0
)

data class MotionAnalysis(
    val width: Int,
    val height: Int,
    val samples: List<MotionSample>,
    val unreliableFrames: Int = 0,
    val sourceAspect: Double = width.toDouble() / height,
    val rotationDegrees: Int? = null,
    val version: Int = VERSION
) {
    init {
        require(width > 0 && height > 0 && samples.isNotEmpty())
        require(sourceAspect.isFinite() && sourceAspect > 0)
        require((1 until samples.size).all { samples[it - 1].timeMs < samples[it].timeMs })
    }

    fun matchesAspect(aspect: Double): Boolean = aspect / sourceAspect in 0.9..1.1

    companion object {
        const val VERSION = 3
    }
}

/**
 * Correction pose plus the crop zoom needed at this instant (eased, never above maxZoom).
 * [velocity] is the trajectory displacement over the assumed sensor readout time, in analysis
 * pixels and radians. The warp applies it progressively down each frame. Zero at segment borders.
 */
data class Correction(
    val timeMs: Long,
    val pose: Pose,
    val segment: Int = 0,
    val zoom: Double = 1.0,
    val velocity: Pose = Pose()
)

/** Frame-to-frame motion measured by an analyzer; [delta] is null when tracking failed. */
data class FrameDelta(
    val timeMs: Long,
    val delta: Pose?,
    val confidence: Double = if (delta == null) 0.0 else 1.0
)

/** Progress events of a motion analysis, independent of any UI toolkit. */
sealed interface MotionAnalysisEvent {
    data class Progress(val fraction: Float) : MotionAnalysisEvent

    data class Finished(val analysis: MotionAnalysis, val fromCache: Boolean) : MotionAnalysisEvent
}

object MotionSmoother {
    /** Trajectory analysis is immutable. User settings are applied independently per segment. */
    fun corrections(
        analysis: MotionAnalysis,
        settings: Stabilization,
        startMs: Long,
        endMs: Long
    ): List<Correction> {
        val samples =
            analysis.samples.filter { it.timeMs in startMs..endMs }.ifEmpty {
                listOf(analysis.samples.minBy { abs(it.timeMs - startMs) })
            }
        val radiusMs = settings.smoothSeconds * 1000.0
        val velocities =
            if (settings.warpAmount > 0.0) {
                warpVelocities(samples, analysis.width, analysis.height)
            } else {
                List(samples.size) { Pose() }
            }
        val poses = ArrayList<Correction>(samples.size)
        segmentRanges(samples.size) { samples[it].segment }.forEach { range ->
            val part = samples.subList(range.first, range.last + 1)
            val targets =
                if (settings.goal == MotionGoal.FIXED) {
                    List(part.size) { part.first().pose }
                } else {
                    MotionGaussian.poses(part, radiusMs)
                }
            part.forEachIndexed { i, sample ->
                val index = range.first + i
                val desired = targets[i].compose(sample.pose.inverse()).scaled(settings.strength)
                val velocity = velocities[index]
                val (extraX, extraY) = warpExtras(
                    velocity,
                    analysis.width,
                    analysis.height,
                    settings.warpAmount
                )
                val factor = cropScale(
                    desired,
                    analysis.width,
                    analysis.height,
                    settings.maxZoom,
                    extraX,
                    extraY
                )
                poses += Correction(
                    sample.timeMs,
                    desired.scaled(factor),
                    sample.segment,
                    velocity = velocity.scaled(factor)
                )
            }
        }
        val zooms =
            easedZoom(
                poses,
                analysis.width,
                analysis.height,
                settings.maxZoom,
                max(ZOOM_EASE_MS, radiusMs),
                settings.warpAmount
            )
        return poses.mapIndexed { i, c -> c.copy(zoom = zooms[i]) }
    }

    /** Ease the crop within each segment, while keeping every corrected frame covered. */
    fun easedZoom(
        corrections: List<Correction>,
        width: Int,
        height: Int,
        maxZoom: Double,
        radiusMs: Double,
        warpAmount: Double = 0.0
    ): DoubleArray {
        val output = DoubleArray(corrections.size)
        val limit = max(1.0, maxZoom)
        for (range in segmentRanges(corrections.size) { corrections[it].segment }) {
            val times = LongArray(range.count()) { corrections[range.first + it].timeMs }
            val required = DoubleArray(times.size) {
                val correction = corrections[range.first + it]
                val (extraX, extraY) = warpExtras(correction.velocity, width, height, warpAmount)
                requiredZoom(correction.pose, width, height, extraX, extraY)
            }
            val peaks = SlidingWindow.max(times, required, radiusMs)
            val ramp = SlidingWindow.mean(times, peaks, radiusMs / 2)
            val eased = SlidingWindow.mean(times, ramp, radiusMs / 2)
            eased.forEachIndexed { i, zoom ->
                output[range.first + i] = max(zoom, required[i]).coerceIn(1.0, limit)
            }
        }
        return output
    }

    /** Central temporal derivative, integrated over a typical mobile sensor readout. */
    internal fun warpVelocities(samples: List<MotionSample>, width: Int, height: Int): List<Pose> =
        List(samples.size) { i ->
            val sample = samples[i]
            val prev = samples.getOrNull(i - 1)
            val next = samples.getOrNull(i + 1)
            if (prev == null ||
                next == null ||
                prev.segment != sample.segment ||
                next.segment != sample.segment
            ) {
                Pose()
            } else {
                val confidence = minOf(prev.confidence, sample.confidence, next.confidence)
                val readout = SENSOR_READOUT_MS * confidence / (next.timeMs - prev.timeMs)
                Pose(
                    ((next.pose.x - prev.pose.x) * readout).coerceIn(
                        -VELOCITY_CAP * width,
                        VELOCITY_CAP * width
                    ),
                    ((next.pose.y - prev.pose.y) * readout).coerceIn(
                        -VELOCITY_CAP * height,
                        VELOCITY_CAP * height
                    ),
                    ((next.pose.angle - prev.pose.angle) * readout).coerceIn(
                        -VELOCITY_CAP,
                        VELOCITY_CAP
                    )
                )
            }
        }

    /**
     * Max per-line warp displacement in pixels: the RS shear moves the top/bottom edge by
     * velocity·amount (shear is linear over the ±0.5 line span), the angular term by
     * angle·amount·height/2 (small-angle rotation ≈ horizontal shear).
     */
    internal fun warpExtras(
        velocity: Pose,
        width: Int,
        height: Int,
        amount: Double
    ): Pair<Double, Double> = (
        abs(velocity.x) * amount + abs(velocity.angle) * amount * height / 2
        ) to (abs(velocity.y) * amount)

    /** Reduce correction gradually as it approaches the available crop. */
    fun bounded(pose: Pose, width: Int, height: Int, zoom: Double): Pose =
        pose.scaled(cropScale(pose, width, height, zoom, 0.0, 0.0))

    private fun cropScale(
        pose: Pose,
        width: Int,
        height: Int,
        zoom: Double,
        extraX: Double,
        extraY: Double
    ): Double {
        fun requirement(factor: Double) =
            requiredZoom(pose.scaled(factor), width, height, extraX * factor, extraY * factor)
        val budget = (zoom - 1.0).coerceAtLeast(0.0)
        if (budget == 0.0) return 0.0
        val knee = budget * CROP_KNEE
        val needed = requirement(1.0) - 1.0
        if (needed <= knee) return 1.0
        val room = budget - knee
        val target = 1.0 + knee - room * expm1(-(needed - knee) / room)
        var lo = 0.0
        var hi = 1.0
        repeat(BISECTION_STEPS) {
            val mid = (lo + hi) / 2
            if (requirement(mid) <= target) lo = mid else hi = mid
        }
        return lo
    }

    fun requiredZoom(
        pose: Pose,
        width: Int,
        height: Int,
        extraX: Double = 0.0,
        extraY: Double = 0.0
    ): Double {
        val c = cos(pose.angle)
        val s = sin(pose.angle)
        val x = c * pose.x + s * pose.y
        val y = -s * pose.x + c * pose.y
        return max(
            1.0,
            max(
                (abs(c) * width + abs(s) * height + 2 * abs(x) + 2 * extraX) / width,
                (abs(c) * height + abs(s) * width + 2 * abs(y) + 2 * extraY) / height
            )
        )
    }

    fun interpolate(corrections: List<Correction>, timeMs: Long): Pose =
        at(corrections, timeMs).pose

    fun zoomAt(corrections: List<Correction>, timeMs: Long): Double = at(corrections, timeMs).zoom

    /** Correction at [timeMs], linearly interpolated inside a segment. */
    fun at(corrections: List<Correction>, timeMs: Long): Correction {
        require(corrections.isNotEmpty())
        if (timeMs <= corrections.first().timeMs) return corrections.first()
        if (timeMs >= corrections.last().timeMs) return corrections.last()
        val index = corrections.binarySearchBy(timeMs) { it.timeMs }
        if (index >= 0) return corrections[index]
        val upper = -index - 1
        val a = corrections[upper - 1]
        val b = corrections[upper]
        if (a.segment != b.segment) return a
        val t = (timeMs - a.timeMs).toDouble() / (b.timeMs - a.timeMs)
        fun mix(p: Double, q: Double) = p + (q - p) * t
        val pose =
            Pose(mix(a.pose.x, b.pose.x), mix(a.pose.y, b.pose.y), mix(a.pose.angle, b.pose.angle))
        val velocity = Pose(
            mix(a.velocity.x, b.velocity.x),
            mix(a.velocity.y, b.velocity.y),
            mix(a.velocity.angle, b.velocity.angle)
        )
        return Correction(timeMs, pose, a.segment, mix(a.zoom, b.zoom), velocity)
    }

    private const val BISECTION_STEPS = 24
    private const val CROP_KNEE = 0.85
    internal const val SENSOR_READOUT_MS = 15.0
    private const val ZOOM_EASE_MS = 500.0

    /** Maximum displacement over a sensor readout, as a fraction of the frame. */
    internal const val VELOCITY_CAP = 0.05
}

/** Builds a continuous trajectory from frame deltas, bridging short tracking losses. */
object MotionTracking {
    /** Gaps longer than this are treated as cuts and start a new segment. */
    const val MAX_BRIDGE_MS = 1000L

    fun trajectory(
        firstTimeMs: Long,
        deltas: List<FrameDelta>,
        maxBridgeMs: Long = MAX_BRIDGE_MS
    ): List<MotionSample> {
        val filled = bridge(firstTimeMs, deltas, maxBridgeMs)
        val samples = ArrayList<MotionSample>(deltas.size + 1)
        samples += MotionSample(firstTimeMs, Pose(), 0)
        var pose = Pose()
        var segment = 0
        filled.forEachIndexed { i, delta ->
            if (delta == null) {
                segment++
                pose = Pose()
            } else {
                pose = delta.compose(pose)
            }
            samples += MotionSample(deltas[i].timeMs, pose, segment, deltas[i].confidence)
        }
        return samples
    }

    /** Missing deltas inside short gaps are interpolated between the surrounding velocities. */
    fun bridge(
        firstTimeMs: Long,
        deltas: List<FrameDelta>,
        maxBridgeMs: Long = MAX_BRIDGE_MS
    ): List<Pose?> {
        val out = deltas.map { it.delta }.toMutableList()
        var i = 0
        while (i < deltas.size) {
            if (deltas[i].delta != null) {
                i++
                continue
            }
            val start = i
            while (i < deltas.size && deltas[i].delta == null) i++
            val gapStart = if (start == 0) firstTimeMs else deltas[start - 1].timeMs
            val gapEnd = if (i < deltas.size) deltas[i].timeMs else deltas.last().timeMs
            if (gapEnd - gapStart > maxBridgeMs) continue
            val before = deltas.getOrNull(start - 1)?.delta ?: deltas.getOrNull(i)?.delta ?: Pose()
            val after = deltas.getOrNull(i)?.delta ?: before
            val count = i - start + 1
            for (k in start until i) {
                val t = (k - start + 1).toDouble() / count
                out[k] =
                    Pose(
                        before.x + (after.x - before.x) * t,
                        before.y + (after.y - before.y) * t,
                        before.angle + (after.angle - before.angle) * t
                    )
            }
        }
        return out
    }
}

private inline fun segmentRanges(size: Int, segment: (Int) -> Int): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var start = 0
    for (i in 1..size) {
        if (i == size || segment(i) != segment(start)) {
            ranges += start until i
            start = i
        }
    }
    return ranges
}

/** O(n) sliding-window statistics over time-sorted samples with a ±radius window. */
internal object SlidingWindow {
    fun mean(times: LongArray, values: DoubleArray, radiusMs: Double): DoubleArray {
        val out = DoubleArray(values.size)
        var lo = 0
        var hi = 0
        var sum = 0.0
        for (i in values.indices) {
            while (hi < values.size && times[hi] - times[i] <= radiusMs) sum += values[hi++]
            while (times[i] - times[lo] > radiusMs) sum -= values[lo++]
            out[i] = sum / (hi - lo)
        }
        return out
    }

    fun max(times: LongArray, values: DoubleArray, radiusMs: Double): DoubleArray {
        val out = DoubleArray(values.size)
        val deque = ArrayDeque<Int>()
        var hi = 0
        for (i in values.indices) {
            while (hi < values.size && times[hi] - times[i] <= radiusMs) {
                while (deque.isNotEmpty() && values[deque.last()] <= values[hi]) deque.removeLast()
                deque.addLast(hi++)
            }
            while (times[i] - times[deque.first()] > radiusMs) deque.removeFirst()
            out[i] = values[deque.first()]
        }
        return out
    }
}
