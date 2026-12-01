package br.com.riseedit.motion

import org.opencv.core.Mat

/** Delivers display-oriented, downscaled 8-bit luma frames in presentation order. */
internal interface GrayFrameSource {
    val geometry: AnalysisGeometry

    /** [onFrame] receives the frame time in ms and a Mat that is only valid during the call. */
    suspend fun read(minIntervalMs: Long, progress: (Float) -> Unit, onFrame: (Long, Mat) -> Unit)
}

internal data class AnalysisGeometry(val rotationDegrees: Int?, val aspect: Double?) {
    companion object {
        fun from(width: Int, height: Int, rotation: Int?): AnalysisGeometry {
            val degrees = rotation?.let { Math.floorMod(it, 360) }
            val raw = if (width > 0 && height > 0) width.toDouble() / height else null
            val aspect = if (degrees == 90 || degrees == 270) raw?.let { 1 / it } else raw
            return AnalysisGeometry(degrees, aspect)
        }
    }
}

internal const val ANALYSIS_MAX_SIDE = 640
