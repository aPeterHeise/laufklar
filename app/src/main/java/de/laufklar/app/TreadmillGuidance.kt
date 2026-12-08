package de.laufklar.app

import kotlin.math.abs
import kotlin.math.roundToInt

fun zonePurpose(zone: Int): String = when (zone) {
    0, 1 -> "Locker zum Aufwärmen oder Erholen."
    2 -> "Ein guter Bereich für Grundlagenausdauer."
    3 -> "Zügige Ausdauer mit höherer Belastung."
    4 -> "Hohe Intensität für gezielte Tempoabschnitte."
    else -> "Sehr hohe Intensität für kurze Belastungen."
}

data class TreadmillCue(val text: String, val speedUpBelow: Int? = null)

class TreadmillGuidance(private val plan: SessionPlan, private val profile: Profile) {
    private val orientation = PulseTarget(profile.bounds[1], profile.bounds[2] - 1, plan.source)
    var target = plan.pulseTarget
        private set
    private var warmupHalf = false
    private var warmupEnd = false
    private var nextLearningCheck = plan.warmup / 2.0 + 182
    private var lastSetting = 0.0
    private var lastGuidance = 0.0
    private var lastPulseZone: Int? = null

    fun settingsChanged(seconds: Double) {
        lastSetting = seconds
    }

    fun learn(run: Run): String? {
        val t = run.activeSeconds
        if (target != null || t < nextLearningCheck || plan.intense || t - lastSetting < 182) return null
        nextLearningCheck = t + 30
        val section = LearningEvaluator.treadmillWindow(run, t - 182, t - 2) ?: return null
        val hr = section.hr!!.roundToInt()
        target = PulseTarget(hr - 8, hr + 8, TargetSource.OBSERVED_EASY)
        return "Dein Puls war drei Minuten gleichmäßig. Für lockere Abschnitte orientieren wir uns vorläufig an ${hr - 8} bis ${hr + 8} Schlägen."
    }

    fun cue(run: Run, hr: Int?, lastInfo: Double, canIncrease: Boolean): TreadmillCue? {
        val t = run.activeSeconds
        val timing = when {
            t >= plan.warmup && !warmupEnd -> {
                warmupEnd = true
                warmupHalf = true
                "Aufwärmen geschafft."
            }
            t >= plan.warmup / 2.0 && !warmupHalf -> {
                warmupHalf = true
                "Die Hälfte des Aufwärmens ist geschafft."
            }
            t - lastGuidance >= 95 && t - lastInfo >= 25 -> ""
            else -> return null
        }
        lastGuidance = t
        val motion = run.motion.lastOrNull()
        val moving = motion?.speed != null && motion.speed > 0
        val grade = motion?.grade
        var speedUpBelow: Int? = null
        val context = when {
            hr == null && !moving -> "Stell das aktuelle Tempo ein und verbinde den Pulssensor. Starte so locker, dass du ganze Sätze sprechen kannst."
            hr == null -> "Der Puls fehlt gerade. Prüfe den Sensor und halte ein Tempo, bei dem du ganze Sätze sprechen kannst."
            else -> {
                val zone = profile.zone(hr)
                val target = target ?: orientation
                val action = when {
                    hr >= profile.bounds[3] || hr > target.high + 3 ->
                        if ((grade ?: 0.0) > 1) "Nimm etwas Steigung oder Tempo heraus." else "Stell das Band einen kleinen Schritt langsamer."
                    !moving -> "Trag das aktuelle Tempo ein, damit ich deinen Puls zusammen mit der Belastung einordnen kann."
                    hr <= target.low - 5 && zone < 2 && t >= plan.warmup && canIncrease &&
                        run.readiness == Readiness.READY.name && grade != null && grade in -1.0..3.0 &&
                        t - lastSetting >= 75 && steadyBelow(run, target.low) -> {
                        speedUpBelow = target.low - 5
                        "Wenn du entspannt ganze Sätze sprechen kannst, darfst du das Band einen kleinen Schritt schneller stellen."
                    }
                    hr < target.low -> "Bleib locker. Du hast Spielraum, solange sich der Lauf leicht anfühlt."
                    hr >= target.high - 2 -> "Du liegst am oberen Rand des lockeren Richtwerts. Halte das Tempo."
                    else -> "Halte Tempo und Steigung."
                }
                val explanation = if (zone == lastPulseZone) "" else " ${zonePurpose(zone)}"
                if (zone != lastPulseZone) lastPulseZone = zone
                val label = if (zone == 0) "unter Zone 1" else "Zone $zone"
                val estimate = if (profile.estimated && explanation.isNotBlank() && zone != 0) ", geschätzt" else ""
                "Puls $hr, $label$estimate.$explanation $action"
            }
        }
        return TreadmillCue(listOf(timing, context).filter { it.isNotBlank() }.joinToString(" "), speedUpBelow)
    }

    companion object {
        internal fun steadyBelow(run: Run, low: Int): Boolean {
            val samples = run.pulses.asReversed().takeWhile { it.elapsed >= run.activeSeconds - 35 }
            return samples.size >= 20 && samples.first().elapsed - samples.last().elapsed >= 25 &&
                samples.all { it.bpm < low } && samples.zipWithNext().none { (a, b) -> a.time - b.time > 5_000 }
        }
    }
}

fun beltTargetSource(plan: SessionPlan?, target: PulseTarget): String {
    if (target.source != TargetSource.OBSERVED_EASY) return target.source.label
    if (plan?.learning?.target != target) return "aus drei gleichmäßigen Minuten heute"
    return when (val count = plan.learning.runIds.size) {
        0 -> target.source.label
        1 -> "vorläufig aus einem früheren Laufbandlauf"
        else -> "aus $count früheren Laufbandläufen"
    }
}

internal fun beltEasyAction(hr: Int, target: PulseTarget, zone: Int, grade: Double?): String = when {
    hr > target.high || zone >= 4 -> if ((grade ?: 0.0) > 0) "Senke das Tempo oder die Steigung und warte, bis der Puls sinkt."
        else "Lauf etwas langsamer und warte, bis der Puls sinkt."
    hr < target.low -> "Du kannst locker weiterlaufen."
    else -> "Halte dein Tempo, solange es sich locker anfühlt."
}

/** Entered band speed from the latest usable run at the current incline and easy pulse. */
internal fun lastEasyBeltSpeed(history: List<Run>, before: Long, target: PulseTarget, grade: Double?): Int? {
    if (grade == null) return null
    return history.asSequence().filter {
        it.mode == RunMode.TREADMILL && it.ended != null && it.started < before &&
            !it.recovered && !it.unusualConditions && !it.hasTempoWork() && it.readiness == Readiness.READY.name
    }.sortedByDescending { it.started }.firstNotNullOfOrNull findRun@ { run ->
        val latest = run.motion.lastOrNull()?.elapsed ?: return@findRun null
        val earliest = maxOf(120, (run.sessionPlan?.warmup ?: 0) / 2)
        val range = target.low.toDouble()..target.high.toDouble()
        ((latest.toInt() - 60) downTo earliest step 15).firstNotNullOfOrNull findSection@ { offset ->
            val from = offset.toDouble()
            val to = from + 60
            val section = CoachingEvidence.time(run, from, to) ?: return@findSection null
            val sectionGrade = section.stableGrade ?: return@findSection null
            if (abs(sectionGrade - grade) > .5 || section.hr?.let { it in range } != true) return@findSection null
            val speed = BeltSpeed.target(section.pace) ?: return@findSection null
            val matching = CoachingEvidence.bandFraction(run, from, to) { part ->
                val bpm = part.hr
                val partSpeed = BeltSpeed.target(part.pace)
                bpm != null && bpm in range && partSpeed != null && abs(partSpeed - speed) <= 3
            }
            speed.takeIf { matching >= .8 }
        }
    }
}
