package de.laufklar.app

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/** Owned by RunService for one uninterrupted outdoor leg. Raw samples stay in memory. */
internal class PhoneCadence(private val sensors: SensorManager) : SensorEventListener {
    private val estimator = Cadence()

    fun start(): Boolean {
        val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        return runCatching { sensors.registerListener(this, accelerometer, 20_000) }.getOrDefault(false)
    }

    override fun onSensorChanged(event: SensorEvent) {
        estimator.sample(event.timestamp / 1_000_000L, event.values[0], event.values[1], event.values[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    fun stepsPerMinute(nowMs: Long) = estimator.stepsPerMinute(nowMs)
    fun stop() = sensors.unregisterListener(this)
}
