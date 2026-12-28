package com.droiddesktop.launcher.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.droiddesktop.launcher.shader.LiquidGlassMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks normalized device tilt from [Sensor.TYPE_GRAVITY] (falling back to
 * [Sensor.TYPE_ACCELEROMETER]) and smooths readings via [LiquidGlassMath.smoothTilt]
 * for live Fresnel specular glass highlights.
 */
class SensorTiltTracker(context: Context) : SensorEventListener {

    private val sensorManager: SensorManager? =
        context.applicationContext.getSystemService(SensorManager::class.java)

    private val tiltSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _tiltVector = MutableStateFlow(0f to 0f)
    val tiltVector: StateFlow<Pair<Float, Float>> = _tiltVector.asStateFlow()

    @Volatile
    private var isRegistered = false

    fun start() {
        if (isRegistered) return
        val sm = sensorManager ?: return
        val sensor = tiltSensor ?: return
        val registered = runCatching {
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
        isRegistered = registered
    }

    fun stop() {
        if (!isRegistered) return
        runCatching {
            sensorManager?.unregisterListener(this)
        }
        isRegistered = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.size < 2) return
        val rawX = (-event.values[0] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
        val rawY = (event.values[1] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
        _tiltVector.value = LiquidGlassMath.smoothTilt(_tiltVector.value, rawX to rawY)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op: gravity/accelerometer smoothing tolerates transient accuracy shifts.
    }
}
