package br.com.riseedit.core

import kotlin.math.exp

/** Gaussian taps spaced in milliseconds, with linear interpolation over irregular frame times. */
internal object MotionGaussian {
    private const val HALF_TAPS = 12
    private val weights = DoubleArray(2 * HALF_TAPS + 1) { i ->
        val deviation = 2.0 * (i - HALF_TAPS) / HALF_TAPS
        exp(-0.5 * deviation * deviation)
    }
    private val weightSum = weights.sum()

    fun poses(part: List<MotionSample>, radiusMs: Double): List<Pose> {
        val times = LongArray(part.size) { part[it].timeMs - part.first().timeMs }
        val duration = times.last().toDouble()
        val radius = radiusMs.coerceIn(0.0, duration)
        if (radius == 0.0) return part.map { it.pose }
        val x = DoubleArray(part.size)
        val y = DoubleArray(part.size)
        val angle = DoubleArray(part.size)
        for (tap in weights.indices) {
            val offset = radius * (tap - HALF_TAPS) / HALF_TAPS
            val weight = weights[tap] / weightSum
            var lower = 0
            for (i in times.indices) {
                val time = times[i] + offset
                // Reflect both time and displacement about the endpoint to preserve steady pans.
                val edge = when {
                    time < 0.0 -> 0
                    time > duration -> part.lastIndex
                    else -> -1
                }
                val reflected = if (edge >= 0) 2 * times[edge] - time else time
                while (lower < times.lastIndex - 1 && times[lower + 1] < reflected) lower++
                while (lower > 0 && times[lower] > reflected) lower--
                val fraction = (reflected - times[lower]) / (times[lower + 1] - times[lower])
                val a = part[lower].pose
                val b = part[lower + 1].pose
                val boundary = part.getOrNull(edge)?.pose
                x[i] += weight * sample(a.x, b.x, fraction, boundary?.x)
                y[i] += weight * sample(a.y, b.y, fraction, boundary?.y)
                angle[i] += weight * sample(a.angle, b.angle, fraction, boundary?.angle)
            }
        }
        return List(part.size) { Pose(x[it], y[it], angle[it]) }
    }

    private fun sample(a: Double, b: Double, fraction: Double, boundary: Double?): Double {
        val value = a + (b - a) * fraction
        return if (boundary != null) 2 * boundary - value else value
    }
}
