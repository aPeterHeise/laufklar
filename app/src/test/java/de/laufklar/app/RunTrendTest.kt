package de.laufklar.app

import org.junit.Assert.*
import org.junit.Test

class RunTrendTest {
    private val run = Run(started = 0L, ended = 600_000, mode = RunMode.OUTDOOR, workout = Workout.EASY,
        meters = 1500.0, activeSeconds = 600.0, zoneBounds = Profile().bounds,
        pulses = (0..600).map { Pulse(it * 1000L, it.toDouble(), 125) })

    @Test fun bothModesShareOneChronologicalLimitAndMissingPulseIsAGap() {
        val history = (14 downTo 1).map { run.copy(started = it.toLong(), pulses = emptyList()) } +
            listOf(run.copy(started = 15), run.copy(started = 16, ended = null),
                run.copy(started = 17, recovered = true), run.copy(started = 18, meters = 0.0),
                run.copy(started = 19, mode = RunMode.TREADMILL, correctedMeters = 2000.0))
        val points = runTrend(history.reversed())
        assertEquals((5L..15L).toList() + 19L, points.map { it.start })
        assertNull(points.first().efficiency)
        assertEquals(TrendPoint(15, RunMode.OUTDOOR, 1500.0, 600.0, 120), points[10])
        assertEquals(TrendPoint(19, RunMode.TREADMILL, 2000.0, 600.0, 160), points.last())
    }

    @Test fun sparseHeartRateLeavesDistanceAndDurationVisible() {
        val sparse = run.copy(pulses = run.pulses.take(480))
        assertEquals(TrendPoint(0, RunMode.OUTDOOR, 1500.0, 600.0, null), runTrend(listOf(sparse)).single())
        assertTrue(runTrend(emptyList()).isEmpty())
    }
}
