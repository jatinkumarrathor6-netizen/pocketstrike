package com.pocketstrike.ar

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * One person seen by the camera.
 * l/t/r/b: the face box as fractions (0..1) of the upright camera frame.
 * hue/chroma: colour of the chest patch below the face, as an angle (degrees) and strength
 * in the camera's Cb/Cr colour plane. Used to tell which player it is.
 */
data class Det(
    val l: Float,
    val t: Float,
    val r: Float,
    val b: Float,
    val hue: Float,
    val chroma: Float
)

/** All people found in one camera frame. w/h are the size of the upright frame in pixels. */
class DetFrame(val w: Int, val h: Int, val dets: List<Det>)

/**
 * Finds people in the camera feed with ML Kit face detection (runs fully on the phone, no internet),
 * then looks at the colour of the shirt under each face.
 * Results are delivered on the main thread.
 */
class PersonDetector(private val onResult: (DetFrame) -> Unit) : ImageAnalysis.Analyzer {

    @Volatile
    var enabled = false

    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(0.01f) // small faces = people far away
            .build()
    )

    @Suppress("UnsafeOptInUsageError")
    override fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (!enabled || media == null) {
            proxy.close()
            return
        }
        val rot = proxy.imageInfo.rotationDegrees
        val upW = if (rot % 180 == 0) proxy.width else proxy.height
        val upH = if (rot % 180 == 0) proxy.height else proxy.width

        detector.process(InputImage.fromMediaImage(media, rot))
            .addOnSuccessListener { faces ->
                try {
                    val out = ArrayList<Det>()
                    for (f in faces) {
                        val b = f.boundingBox
                        val fw = b.width().toFloat()
                        val fh = b.height().toFloat()
                        if (fw < 4f || fh < 4f) continue

                        // chest patch: just below the chin
                        val cx = b.exactCenterX()
                        val x0 = cx - fw * 0.5f
                        val x1 = cx + fw * 0.5f
                        val y0 = b.bottom + fh * 0.8f
                        val y1 = b.bottom + fh * 2.2f

                        var hue = 0f
                        var chroma = 0f
                        if (x0 >= 0f && x1 < upW && y0 >= 0f && y1 < upH) {
                            val uv = sampleChroma(proxy, rot, upW, upH, x0, y0, x1, y1)
                            if (uv != null) {
                                val cb = uv[0] - 128f
                                val cr = uv[1] - 128f
                                hue = atan2(cr, cb) * 57.29578f
                                if (hue < 0f) hue += 360f
                                chroma = hypot(cb, cr)
                            }
                        }
                        out.add(
                            Det(
                                b.left / upW.toFloat(), b.top / upH.toFloat(),
                                b.right / upW.toFloat(), b.bottom / upH.toFloat(),
                                hue, chroma
                            )
                        )
                    }
                    onResult(DetFrame(upW, upH, out))
                } catch (e: Exception) {
                    // a bad frame must never crash the game
                }
            }
            .addOnCompleteListener { proxy.close() }
    }

    /** Average Cb and Cr over a rectangle given in upright-frame pixels. */
    private fun sampleChroma(
        proxy: ImageProxy, rot: Int, upW: Int, upH: Int,
        x0: Float, y0: Float, x1: Float, y1: Float
    ): FloatArray? {
        val planes = proxy.planes
        if (planes.size < 3) return null
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val uRow = planes[1].rowStride
        val uPix = planes[1].pixelStride
        val vRow = planes[2].rowStride
        val vPix = planes[2].pixelStride
        val rw = proxy.width
        val rh = proxy.height

        var su = 0f
        var sv = 0f
        var n = 0
        val steps = 6
        for (i in 0 until steps) {
            for (j in 0 until steps) {
                val ux = (x0 + (x1 - x0) * (i + 0.5f) / steps).toInt().coerceIn(0, upW - 1)
                val uy = (y0 + (y1 - y0) * (j + 0.5f) / steps).toInt().coerceIn(0, upH - 1)
                // upright frame -> raw sensor frame
                var rx = ux
                var ry = uy
                when (rot) {
                    90 -> {
                        rx = uy
                        ry = rh - 1 - ux
                    }
                    180 -> {
                        rx = rw - 1 - ux
                        ry = rh - 1 - uy
                    }
                    270 -> {
                        rx = rw - 1 - uy
                        ry = ux
                    }
                }
                val ui = (ry / 2) * uRow + (rx / 2) * uPix
                val vi = (ry / 2) * vRow + (rx / 2) * vPix
                if (ui >= 0 && vi >= 0 && ui < uBuf.limit() && vi < vBuf.limit()) {
                    su += (uBuf.get(ui).toInt() and 0xFF)
                    sv += (vBuf.get(vi).toInt() and 0xFF)
                    n++
                }
            }
        }
        if (n == 0) return null
        return floatArrayOf(su / n, sv / n)
    }
}
