package br.com.riseedit.motion

import br.com.riseedit.core.Pose
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import org.opencv.calib3d.Calib3d
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video

/** Bidirectional optical flow; estimate camera motion from points distributed across the frame. */
internal object FeatureTracker {
    data class Estimate(val pose: Pose, val confidence: Double)
    private data class Match(val from: Point, val to: Point)

    fun estimate(previous: Mat, current: Mat): Estimate? {
        if (previous.size() != current.size()) return null
        val width = previous.cols()
        val height = previous.rows()
        val corners = gridCorners(previous)
        if (corners.size < MIN_TRACKS) return null
        val matches = track(previous, current, corners)
        val full = fit(matches, width, height)
        val peripheral = matches.filter { it.from.onPeriphery(width, height) }
        // A distributed fit can still follow a large moving subject. Prefer a strong fit
        // from the border when it disagrees with the full-frame estimate.
        if (peripheral.size < MIN_TRACKS || peripheral.size == matches.size) return full
        val border = fit(peripheral, width, height) ?: return full
        if (full == null) return border
        val dx = border.pose.x - full.pose.x
        val dy = border.pose.y - full.pose.y
        val turn = abs(border.pose.angle - full.pose.angle)
        val diverges = hypot(dx, dy) > 2.5 || turn > 0.01
        return if (border.confidence >= 0.55 && diverges) border else full
    }

    private fun gridCorners(frame: Mat): List<Point> {
        val corners = MatOfPoint()
        try {
            return buildList {
                for (row in 0 until ROWS) {
                    for (column in 0 until COLUMNS) {
                        val left = column * frame.cols() / COLUMNS
                        val right = (column + 1) * frame.cols() / COLUMNS
                        val top = row * frame.rows() / ROWS
                        val bottom = (row + 1) * frame.rows() / ROWS
                        if (right - left < 3 || bottom - top < 3) continue
                        val region = frame.submat(top, bottom, left, right)
                        try {
                            Imgproc.goodFeaturesToTrack(region, corners, POINTS_PER_CELL, 0.01, 6.0)
                            corners.toArray().forEach { add(Point(it.x + left, it.y + top)) }
                        } finally {
                            region.release()
                        }
                    }
                }
            }
        } finally {
            corners.release()
        }
    }

    private fun track(previous: Mat, current: Mat, corners: List<Point>): List<Match> {
        val from = MatOfPoint2f()
        val to = MatOfPoint2f()
        val status = MatOfByte()
        val errors = MatOfFloat()
        val back = MatOfPoint2f()
        val reverseStatus = MatOfByte()
        val reverseErrors = MatOfFloat()
        try {
            from.fromList(corners)
            Video.calcOpticalFlowPyrLK(previous, current, from, to, status, errors)
            Video.calcOpticalFlowPyrLK(current, previous, to, back, reverseStatus, reverseErrors)
            val targets = to.toArray()
            val returned = back.toArray()
            val valid = status.toArray()
            val validBack = reverseStatus.toArray()
            val err = errors.toArray()
            return corners.indices.mapNotNull {
                val a = corners[it]
                val b = targets[it]
                if (valid[it].toInt() == 0 ||
                    validBack[it].toInt() == 0 ||
                    err[it] >= 30 ||
                    hypot(a.x - returned[it].x, a.y - returned[it].y) >= 1.5 ||
                    b.x !in 0.0..<current.cols().toDouble() ||
                    b.y !in 0.0..<current.rows().toDouble()
                ) {
                    null
                } else {
                    Match(a, b)
                }
            }
        } finally {
            listOf(from, to, status, errors, back, reverseStatus, reverseErrors).forEach {
                it.release()
            }
        }
    }

    private fun fit(matches: List<Match>, width: Int, height: Int): Estimate? {
        if (matches.size < MIN_TRACKS) return null
        val from = MatOfPoint2f()
        val to = MatOfPoint2f()
        val inliers = Mat()
        try {
            from.fromList(matches.map { it.from })
            to.fromList(matches.map { it.to })
            val affine = Calib3d.estimateAffinePartial2D(
                from,
                to,
                inliers,
                Calib3d.RANSAC,
                2.0,
                2500,
                0.995,
                10
            )
            try {
                if (affine.empty()) return null
                val confidence = confidence(matches, inliers, width, height) ?: return null
                return pose(affine, width, height)?.let { Estimate(it, confidence) }
            } finally {
                affine.release()
            }
        } finally {
            from.release()
            to.release()
            inliers.release()
        }
    }

    private fun confidence(matches: List<Match>, inliers: Mat, width: Int, height: Int): Double? {
        val mask = ByteArray(matches.size)
        inliers.get(0, 0, mask)
        val cells = mutableSetOf<Int>()
        val quadrants = mutableSetOf<Int>()
        var count = 0
        matches.forEachIndexed { i, match ->
            if (mask[i].toInt() == 0) return@forEachIndexed
            count++
            val (x, y) = match.from.x / width to match.from.y / height
            cells += (y * ROWS).toInt() * COLUMNS + (x * COLUMNS).toInt()
            quadrants += (y * 2).toInt() * 2 + (x * 2).toInt()
        }
        if (count < max(10, matches.size / 2) || quadrants.size < 3) return null
        val support = count.toDouble() / matches.size
        val spread = (cells.size / 8.0).coerceAtMost(1.0)
        return support * (0.5 + 0.5 * spread)
    }

    private fun pose(affine: Mat, width: Int, height: Int): Pose? {
        val a = affine.get(0, 0)[0]
        val b = affine.get(1, 0)[0]
        val angle = atan2(b, a)
        val scale = hypot(a, b)
        val x = affine.get(0, 2)[0] + (a - 1) * width / 2 - b * height / 2
        val y = affine.get(1, 2)[0] + b * width / 2 + (a - 1) * height / 2
        return Pose(x, y, angle).takeIf {
            scale in 0.95..1.05 && abs(angle) <= 0.15 && hypot(x, y) <= width * MAX_SHIFT
        }
    }

    private fun Point.onPeriphery(width: Int, height: Int): Boolean =
        x < width * 0.22 || x >= width * 0.78 || y < height * 0.2 || y >= height * 0.8

    private const val MAX_SHIFT = 0.18
    private const val MIN_TRACKS = 12
    private const val COLUMNS = 4
    private const val ROWS = 3
    private const val POINTS_PER_CELL = 35
}
