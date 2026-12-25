package de.laufklar.app

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CadenceTest {
    @Test fun followsRegularStepsAndDropsStaleReadings() {
        val sensor = Cadence()
        fun steps(start: Long, duration: Long, spm: Int) {
            for (ms in start until start + duration step 20) {
                val acceleration = 9.81 + 3 * sin(2 * PI * ms * spm / 60_000)
                sensor.sample(ms, 0f, acceleration.toFloat(), 0f)
            }
        }
        steps(0, 1000, 160)
        assertNull(sensor.stepsPerMinute(1000))
        steps(1000, 4000, 160)
        assertEquals(160.0, sensor.stepsPerMinute(5000)!!.toDouble(), 2.0)
        steps(5000, 5000, 180)
        assertEquals(180.0, sensor.stepsPerMinute(10000)!!.toDouble(), 2.0)
        assertNull(sensor.stepsPerMinute(12000))
        steps(12000, 1000, 180)
        assertNull(sensor.stepsPerMinute(13000))
    }

    @Test fun stillPhoneAndIsolatedBumpsHaveNoCadence() {
        val sensor = Cadence()
        for (ms in 0L..8000L step 20) {
            val value = when (ms % 2000) { 0L -> 4f; 40L -> 17f; else -> 9.81f }
            sensor.sample(ms, 0f, 0f, value)
            assertNull(sensor.stepsPerMinute(ms))
        }
    }
}
