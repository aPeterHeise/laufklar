package de.laufklar.app

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class BeltStanding(
    val points: Int?, val previousPoints: Int?, val bestPoints: Int?, val rank: Int?, val total: Int
)

/** Prepare the personal field once per run. Only prior, completed treadmill runs count. */
internal class BeltBenchmark(run: Run, history: List<Run>) {
    private val earlier = history.filter {
        it.mode == RunMode.TREADMILL && it.ended != null && !it.recovered && it.id != run.id && it.started < run.started
    }.sortedByDescending { it.started }.distinctBy { it.id }
    val last = earlier.firstOrNull()
    private val scores = earlier.mapNotNull(::score).sortedDescending()
    private val previous = last?.let(::score)

    private fun score(run: Run): Int? {
        if (run.recovered || run.activeSeconds < 600 || run.distance < 1000) return null
        val speed = run.distance * 3.6 / run.activeSeconds
        if (!speed.isFinite() || speed <= 0) return null
        // 100 points/km at 10 km/h. Limit the effect of speed on a distance-based score.
        return (run.distance / 10 * sqrt(speed / 10).coerceIn(.8, 1.2)).roundToInt()
    }

    fun compare(run: Run): BeltStanding {
        val points = score(run)
        val rank = if (points == null || scores.isEmpty()) null else 1 + scores.count { it > points }
        return BeltStanding(points, previous, scores.firstOrNull(), rank, scores.size + if (points != null) 1 else 0)
    }

    fun goodbye(run: Run, next: String): String {
        val today = score(run)
        val verdict = when {
            today == null -> "Dieser Lauf bleibt ohne Wertung."
            previous != null -> {
                val delta = today - previous
                if (delta == 0) "Gleich viele Punkte wie beim letzten Laufbandlauf."
                else {
                    val amount = if (abs(delta) == 1) "Ein Punkt" else "${abs(delta)} Punkte"
                    "$amount ${if (delta > 0) "mehr" else "weniger"} als beim letzten Laufbandlauf."
                }
            }
            last != null && last.distance > 0 -> {
                val difference = (run.distance - last.distance).roundToInt()
                if (difference == 0) "Genauso weit wie beim letzten Laufbandlauf."
                else "${abs(difference)} Meter ${if (difference > 0) "weiter" else "weniger"} als beim letzten Laufbandlauf."
            }
            else -> "Deine erste Wertung mit $today Punkten."
        }
        return "Geschafft. $verdict $next"
    }

    /** Interpolate the previous recording at the same active time, including distance corrections. */
    fun leadMeters(run: Run): Int? {
        val prior = last ?: return null
        if (prior.meters <= 0 || run.activeSeconds > prior.activeSeconds || run.distance <= 0) return null
        val samples = prior.motion
        val index = samples.binarySearch { it.elapsed.compareTo(run.activeSeconds) }
        val meters = if (index >= 0) samples[index].meters else {
            val a = samples.getOrNull(-index - 2) ?: return null
            val b = samples.getOrNull(-index - 1) ?: return null
            if (b.elapsed - a.elapsed !in .001..10.0 || b.time - a.time !in 1..10_000) return null
            a.meters + (b.meters - a.meters) * (run.activeSeconds - a.elapsed) / (b.elapsed - a.elapsed)
        }
        return (run.distance - meters * prior.distance / prior.meters).roundToInt()
    }
}

// Scale the time-weighted average to active time so small gaps never count as zero beats.
internal fun Run.metersPerHundredBeats(): Int? {
    if (activeSeconds < 60 || distance <= 0 || !distance.isFinite()) return null
    val bpm = CoachingEvidence.pulseAverage(this, 0.0, activeSeconds).first ?: return null
    return (100 * distance / (bpm * activeSeconds / 60)).roundToInt()
}
