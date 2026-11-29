package de.laufklar.app

import kotlin.math.abs

object Grade {
    const val MIN_BELT = -10.0
    const val MAX_BELT = 25.0

    // Bounded approximation around level running (Minetti et al., 2002, doi:10.1152/japplphysiol.01177.2001).
    // Limit downhill credit because heart rate misses the muscular cost of braking.
    fun loadFactor(percent: Double): Double = 1.0 + .05 * percent.coerceIn(-3.0, 12.0)

    fun outdoor(history: List<TrackPoint>, current: TrackPoint): Double? {
        val points = history.asReversed().asSequence()
            .takeWhile { it.segment == current.segment && current.time - it.time in 1..60_000 }
            .toList().asReversed() + current
        if (points.size < 8) return null
        val start = points.take(3)
        val end = points.takeLast(3)
        val endpoints = start + end
        if (endpoints.any { it.altitude?.isFinite() != true || it.verticalAccuracy?.let { a -> a in 0.0..6.0 } != true }) return null
        val distance = points.subList(1, points.lastIndex).zipWithNext().sumOf { (a, b) -> Metrics.distance(a, b) }
        if (distance < 85) return null
        fun altitude(window: List<TrackPoint>) = window.map { it.altitude!! }.sorted()[1]
        val change = altitude(end) - altitude(start)
        val uncertainty = endpoints.maxOf { it.verticalAccuracy!! }
        if (abs(change) <= maxOf(2.0, uncertainty)) return if (uncertainty <= 3.0) 0.0 else null
        return (100 * change / distance).takeIf { abs(it) <= 25 }
    }
}
