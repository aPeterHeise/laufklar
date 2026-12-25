package de.laufklar.app

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Estimate steps from repeated acceleration peaks regardless of the phone's orientation. */
internal class Cadence {
    private var baseline = 0.0
    private var lastSample: Long? = null
    private var lastPeak: Long? = null
    private var armed = false
    private val intervals = ArrayDeque<Long>()

    fun sample(ms: Long, x: Float, y: Float, z: Float) {
        val magnitude = sqrt((x * x + y * y + z * z).toDouble())
        if (!magnitude.isFinite()) return
        val dt = lastSample?.let { ms - it }
        if (dt != null && dt <= 0) return
        lastSample = ms
        if (dt == null || dt > 250) {
            baseline = magnitude
            lastPeak = null
            armed = false
            intervals.clear()
            return
        }
        baseline += (magnitude - baseline) * dt / (500.0 + dt)
        val signal = magnitude - baseline
        if (signal < -0.6) armed = true
        if (!armed || signal < 1.4) return
        armed = false
        val interval = lastPeak?.let { ms - it }
        if (interval != null && interval < 260) return
        lastPeak = ms
        if (interval == null || interval > 750) {
            intervals.clear()
            return
        }
        if (intervals.size == 9) intervals.removeFirst()
        intervals.addLast(interval)
    }

    fun stepsPerMinute(nowMs: Long): Int? {
        val peak = lastPeak ?: return null
        if (nowMs - peak !in 0..1500 || intervals.size < 6) return null
        val median = intervals.sorted()[intervals.size / 2]
        val steady = intervals.filter { abs(it - median) <= median * .2 }
        if (steady.size < 6 || steady.size < intervals.size * .75) return null
        return (60_000 / steady.average()).roundToInt()
    }
}
