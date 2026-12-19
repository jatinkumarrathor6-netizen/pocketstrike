package com.pocketstrike.ar

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Turns the phone's rotation-vector sensor into a camera basis (forward / right / up)
 * expressed in a fixed world frame (x = east, y = north, z = up).
 *
 * The rear camera looks along the device's -Z axis. In landscape, the screen's "up"
 * is the device's X axis (sign depends on which landscape side the phone is held in).
 *
 * If the phone has no gyro/rotation sensor, [nudge] lets the player drag to aim instead.
 */
class Orientation(
    context: Context,
    private val displayRotation: () -> Int
) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val hasSensor: Boolean = sensor != null

    /** Camera basis in world coordinates. Updated on the main thread. */
    val fwd = floatArrayOf(0f, 1f, 0f)
    val right = floatArrayOf(1f, 0f, 0f)
    val up = floatArrayOf(0f, 0f, 1f)

    private val rot = FloatArray(9)
    private var upSign = 0

    private var manualYaw = 0f
    private var manualPitch = 0f

    fun start() {
        val s = sensor
        if (s != null) {
            sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        } else {
            applyManual()
        }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    /** Fallback aiming (no sensor): radians. */
    fun nudge(dYaw: Float, dPitch: Float) {
        manualYaw += dYaw
        manualPitch = (manualPitch + dPitch).coerceIn(-1.4f, 1.4f)
        applyManual()
    }

    private fun applyManual() {
        val y = manualYaw
        val p = manualPitch
        fwd[0] = sin(y) * cos(p); fwd[1] = cos(y) * cos(p); fwd[2] = sin(p)
        right[0] = cos(y); right[1] = -sin(y); right[2] = 0f
        up[0] = -sin(y) * sin(p); up[1] = -cos(y) * sin(p); up[2] = cos(p)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        val v = if (event.values.size > 4) event.values.copyOf(4) else event.values
        SensorManager.getRotationMatrixFromVector(rot, v)

        // rot is row-major device->world. Column j = where device axis j points in the world.
        val xAxisWorldZ = rot[6]
        if (upSign == 0) {
            upSign = if (displayRotation() == Surface.ROTATION_270) -1 else 1
        }
        // When the phone is upright in landscape, device X is (anti)parallel to world up,
        // so that tells us definitively which landscape side we are in.
        if (abs(xAxisWorldZ) > 0.6f) {
            upSign = if (xAxisWorldZ > 0f) 1 else -1
        }

        for (i in 0..2) {
            val colX = rot[i * 3]
            val colY = rot[i * 3 + 1]
            val colZ = rot[i * 3 + 2]
            fwd[i] = -colZ
            up[i] = upSign * colX
            right[i] = -upSign * colY
        }
    }
}
