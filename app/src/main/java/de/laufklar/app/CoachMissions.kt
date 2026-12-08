package de.laufklar.app

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

enum class MissionId(val title: String, val seconds: Int, val intense: Boolean = false) {
    M01("Gleichmäßiger Kilometer", 0), M02("Rhythmus halten", 180),
    M03("Ruhiger Motor", 180), M04("Einen Gang zurück", 180),
    M05("Referenzstück", 0), M06("Mit Reserve ins Ziel", 180),
    M07("Kontrollierte Steigerung", 360, true), M08("Kurze Steigerungen", 360, true),
    M09("Wechselspiel", 600, true), M10("Tempo halten", 720, true);

    fun fixedSeconds(run: Run) = if (this == M02 && run.mode == RunMode.TREADMILL &&
        run.workout == Workout.BASELINE && run.sessionPlan?.beltIntent != null) 1200 else seconds

    fun duration(pace: Int?) = if (seconds > 0) seconds else
        ((pace ?: 480) * if (this == M05) .6 else 1.0).roundToInt()

    fun phases(extra: Int = 0): List<MissionPhase> = when (this) {
        M07 -> listOf(MissionPhase(120), MissionPhase(120, true), MissionPhase(120))
        M08 -> repeatPhases(4 + extra, 15, 75)
        M09 -> repeatPhases(4 + extra, 60, 90)
        M10 -> repeatPhases(3 + extra, 120, 120)
        else -> emptyList()
    }

    private fun repeatPhases(count: Int, fast: Int, recovery: Int) =
        List(count * 2) { i -> MissionPhase(if (i % 2 == 0) fast else recovery, i % 2 == 0) }
}

data class MissionPhase(val seconds: Int, val fast: Boolean = false)
enum class MissionState(val label: String, val terminal: Boolean = true) {
    PLANNED("Geplant", false), OFFERED("Angekündigt", false), ACTIVE("Läuft", false),
    SUSPENDED("Unterbrochen", false), SUCCEEDED("Geschafft"), PARTIAL("Teilweise erfüllt"),
    NOT_MET("Ziel noch offen"), UNMEASURABLE("Nicht messbar"), ABORTED("Übersprungen")
}

data class MissionAttempt(
    val id: MissionId, val state: MissionState = MissionState.PLANNED,
    val startedAt: Double? = null, val startedMeters: Double? = null,
    val endedAt: Double? = null, val endedMeters: Double? = null,
    val pace: Double? = null, val result: String = "", val phase: Int = -1,
    val firstPace: Double? = null, val secondPace: Double? = null,
    val measuredFraction: Double? = null, val hrChange: Int? = null,
    val segment: Int? = null, val version: Int = 1
)

data class BeltOffer(val mission: MissionId, val pace: Double)
fun MissionId.beltPurpose() = when (this) {
    MissionId.M01, MissionId.M02 -> "Übe, eine gleichmäßige Belastung zu halten."
    MissionId.M03 -> "Beobachte, wie ruhig dein Puls bei gleichmäßiger Belastung bleibt."
    MissionId.M04 -> "Beobachte, wie dein Puls auf etwas weniger Tempo reagiert."
    MissionId.M05 -> "Sammle einen Abschnitt für spätere Vergleiche."
    MissionId.M06 -> "Beende den Lauf mit etwas Reserve."
    else -> "Übe kontrolliertes Tempo für dein Distanzziel."
}

enum class BeltIntent(val label: String, val workout: Workout) {
    FREE("Frei laufen", Workout.EASY),
    FOUNDATION("Grundlage üben", Workout.EASY),
    TEMPO("Tempo üben", Workout.INTERVALS);

    companion object {
        fun forWorkout(workout: Workout) = when (workout) {
            Workout.EASY -> FREE
            Workout.INTERVALS -> TEMPO
            else -> FOUNDATION
        }
    }
}

data class SessionPlan(
    val intense: Boolean, val warmup: Int, val openingPace: Int?, val pulseTarget: PulseTarget?,
    val source: TargetSource, val quietPace: Int?, val tempoPace: Int?, val seconds: Int?,
    val missions: List<MissionId>, val seed: Long, val selectionReason: String,
    val learning: LearningSnapshot, val extraRepetitions: Int = 0, val version: Int = 1,
    val beltIntent: BeltIntent? = null
) {
    val title get() = beltIntent?.label ?: if (intense) "Kontrolliertes Tempo" else "Ruhige Ausdauer"
    val tempoConfirmation: String?
        get() = if (intense) "${missions.single().name}:$extraRepetitions:$tempoPace:$seconds" else null

    fun recordingPhases(): List<Phase> = buildList {
        add(Phase("Ankommen", warmup))
        if (intense) missions.single().phases(extraRepetitions).forEach {
            add(Phase(if (it.fast) "Tempo" else "Locker", it.seconds, it.fast))
        }
        add(Phase(if (intense) "Auslaufen" else if (beltIntent != null) "Freies Laufen" else "Deine Runde", 0))
    }
}

fun Run.hasTempoWork(): Boolean = workout == Workout.INTERVALS ||
    missionAttempts.any { it.id.intense && it.startedAt != null }

object MissionPlanner {
    fun create(profile: Profile, history: List<Run>, mode: RunMode, readiness: Readiness,
               workout: Workout, confirmedMinutes: Int?, openPath: Boolean, now: Long): SessionPlan =
        WorkoutPlanning(profile, history, mode, readiness, now).preview(workout, confirmedMinutes, openPath)
}

internal class WorkoutPlanning(
    private val profile: Profile, private val history: List<Run>, private val mode: RunMode,
    private val readiness: Readiness, now: Long, private val beltIntent: BeltIntent? = null
) {
    companion object {
        val tempoMinutes = 23..120
    }

    val learning = LearningEvaluator.evaluate(history, mode, now)
    val day = AdaptiveTrainer.plan(profile, history, mode, readiness, now, learning)
    val target = LearningEvaluator.target(profile, learning)
    val available = day.available().filter { workout ->
        (beltIntent == null || workout == Workout.EASY || workout == Workout.INTERVALS) &&
            (workout != Workout.INTERVALS || learning.observedPace != null)
    }

    val tempoAdvice: String
        get() = if (day.tempoBlock != null) day.tempoBlock
            else if (learning.observedPace == null) "Für Tempo üben fehlt ein gleichmäßiger Abschnitt mit Puls."
            else "Du kannst beim Start eine kontrollierte Tempoeinheit wählen."

    private val warmup = if (mode == RunMode.TREADMILL && beltIntent != null) 300 else 600
    private val startAllowance = if (mode == RunMode.TREADMILL && beltIntent != null) 120 else 90
    private val tempoOverhead = warmup + startAllowance + 300

    fun confirmStart(workout: Workout, minutes: Int?, openPath: Boolean, confirmation: String?): SessionPlan? {
        if (workout !in available || (beltIntent != null && workout != beltIntent.workout)) return null
        val preview = preview(workout, minutes, openPath)
        if (workout == Workout.INTERVALS &&
            (confirmation == null || confirmation != preview.tempoConfirmation)) return null
        return preview
    }

    fun preview(workout: Workout, confirmedMinutes: Int?, openPath: Boolean): SessionPlan {
        val budget = confirmedMinutes?.takeIf { workout == Workout.INTERVALS && it in tempoMinutes }?.times(60)
        val tempoOptions = if (workout == Workout.INTERVALS && workout in available && budget != null) {
            listOf(MissionId.M07, MissionId.M08, MissionId.M09, MissionId.M10).filter {
                it.seconds + tempoOverhead <= budget && (it != MissionId.M08 || mode == RunMode.OUTDOOR && openPath)
            }
        } else emptyList()
        val intense = tempoOptions.isNotEmpty()
        val actualWorkout = if (workout == Workout.INTERVALS && !intense) Workout.EASY else workout
        val pace = profile.easyPaceOverride ?: learning.observedPace
        val seed = (history.filter { it.ended != null }.maxOfOrNull { it.started } ?: 17L) xor
            (mode.ordinal.toLong() shl 4) xor actualWorkout.ordinal.toLong()
        val past = history.sortedByDescending { it.started }
        val previous = past.mapNotNull { it.sessionPlan?.missions?.firstOrNull() }.take(2).toSet()
        val options = when {
            intense -> tempoOptions
            readiness != Readiness.READY || day.restRecommended -> listOf(MissionId.M02, MissionId.M04)
            else -> buildList {
                addAll(listOf(MissionId.M01, MissionId.M02, MissionId.M04))
                if (target != null) add(MissionId.M03)
                if (past.any { it.mode == mode && it.readiness == readiness.name && it.points.size >= 20 }) add(MissionId.M05)
            }
        }
        val choices = options.filterNot { it in previous }.ifEmpty { options }
        val weighted = choices.flatMap { id ->
            List(if (!intense && id == MissionId.M05 && learning.runIds.size < 3) 3 else 1) { id }
        }
        val primary = weighted.random(Random(seed))
        val completed = past.filter {
            it.mode == mode && AdaptiveTrainer.qualitySucceeded(it) &&
                it.missionAttempts.any { m -> m.id == primary && m.state == MissionState.SUCCEEDED }
        }.map { localTrainingDay(it.started) }.distinct().size
        val extraSeconds = when (primary) { MissionId.M09 -> 150; MissionId.M10 -> 240; else -> 0 }
        val extra = if (intense && completed >= 2 && extraSeconds > 0 &&
            primary.seconds + extraSeconds + tempoOverhead <= budget!!) 1 else 0
        val priorPace = past.firstNotNullOfOrNull { run ->
            run.sessionPlan?.tempoPace?.takeIf { run.mode == mode && run.missionAttempts.any { it.id == primary && it.state == MissionState.SUCCEEDED } }
        }
        val tempoPace = if (extra > 0) priorPace ?: day.targetPace else day.targetPace
        val intent = beltIntent?.let { if (intense) BeltIntent.TEMPO else if (it == BeltIntent.TEMPO) BeltIntent.FREE else it }
        val missions = when {
            intense -> listOf(primary)
            intent == BeltIntent.FREE -> emptyList()
            intent != null -> listOf(primary)
            else -> listOf(primary, MissionId.M06)
        }
        return SessionPlan(intense, if (intent != null || intense) warmup else 480, pace?.plus(20),
            target, LearningEvaluator.source(profile), pace, tempoPace.takeIf { intense }, budget.takeIf { intense },
            missions, seed,
            if (intense) "Geplante Tempoeinheit" else if (learning.runIds.size < 3) "Ruhige Referenz sammeln" else "Ruhige Aufgabe im Wechsel",
            learning, extra, beltIntent = intent)
    }

    private fun localTrainingDay(timestamp: Long) = java.time.Instant.ofEpochMilli(timestamp)
        .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
}

/** A mission owns one fixed window. A later window cannot change its result. */
class MissionRunner(private val plan: SessionPlan) {
    val attempts = mutableListOf<MissionAttempt>()
    var current: MissionAttempt? = null
        private set
    private var lastCorrection = -100.0
    private var outsideSince: Double? = null
    private var insideSince: Double? = null
    private var beltCorrections = 0
    private val isBelt get() = plan.beltIntent != null
    private var middleSaid = false
    private var recoveryOnly = false
    private var startHr: Double? = null
    private var phaseStarted = 0.0
    private var fastPasses = 0
    private var fastMeasured = 0

    fun start(id: MissionId, run: Run, pace: Double?, hr: Double?): String {
        lastCorrection = -100.0
        outsideSince = null
        insideSince = null
        beltCorrections = 0
        middleSaid = false
        recoveryOnly = false
        startHr = hr
        phaseStarted = run.activeSeconds
        fastPasses = 0
        fastMeasured = 0
        val startsFast = id.phases(plan.extraRepetitions).firstOrNull()?.fast == true
        current = MissionAttempt(id, MissionState.ACTIVE, run.activeSeconds, run.meters, pace = if (isBelt) BeltSpeed.roundedPace(pace) else pace,
            phase = if (id.intense) 0 else -1, segment = run.points.lastOrNull()?.segment)
        val tempo = current?.pace?.let { spokenPace(it) }.orEmpty()
        if (isBelt && !id.intense) {
            val instruction = when (id) {
                MissionId.M03 -> "Drei Minuten locker. Orientiere dich an höchstens ${plan.pulseTarget?.high} Schlägen."
                MissionId.M04 -> "Drei Minuten etwas ruhiger. Stell das Band auf etwa $tempo."
                MissionId.M01 -> "Ein Kilometer bei etwa $tempo."
                MissionId.M05 -> "Sechshundert Meter bei etwa $tempo."
                else -> "${id.fixedSeconds(run) / 60} Minuten bei etwa $tempo."
            }
            return "${id.title}. $instruction ${id.beltPurpose()}"
        }
        return when (id) {
            MissionId.M01 -> "Ein gleichmäßiger Kilometer. Halte ungefähr $tempo. Ich melde mich nach 500 Metern."
            MissionId.M02 -> "Drei Minuten im Rhythmus, ungefähr $tempo. Halte dieses Tempo."
            MissionId.M03 -> "Ruhiger Motor. Drei Minuten ruhig, Puls höchstens ${plan.pulseTarget?.high}. Unter dem Bereich musst du nicht schneller werden."
            MissionId.M04 -> "Einen Gang zurück. Drei Minuten etwas ruhiger, ungefähr $tempo. Ich prüfe danach, wie dein Puls reagiert."
            MissionId.M05 -> "Ein Referenzstück. Sechshundert Meter im bisherigen Tempo von ungefähr $tempo."
            MissionId.M06 -> "Mit Reserve ins Ziel. Drei Minuten im ruhigen Rhythmus. Lass den Endspurt aus."
            else -> "${id.title}. " + if (startsFast) fastCue(id, plannedTempo(run), id.phases(plan.extraRepetitions).first().seconds)
                else "Erst zwei Minuten ruhig, danach kontrolliert zügiger."
        }
    }

    fun skip(run: Run, message: String) {
        if (current != null) finish(run, MissionState.ABORTED, message)
        else attempts += MissionAttempt(plan.missions.first(), MissionState.ABORTED,
            endedAt = run.activeSeconds, endedMeters = run.meters, result = message)
    }

    fun finish(run: Run, state: MissionState, message: String): String {
        val value = current ?: return message
        attempts += value.copy(state = state, endedAt = run.activeSeconds, endedMeters = run.meters, result = message)
        current = null
        return message
    }

    fun interrupt(run: Run, reason: String): String? {
        val value = current ?: return null
        return finish(run, if (value.id.intense) MissionState.PARTIAL else MissionState.UNMEASURABLE, reason)
    }

    fun update(run: Run, hr: Int?): String? {
        val attempt = current ?: return null
        if (attempt.segment != null && attempt.segment != run.points.lastOrNull()?.segment) {
            return interrupt(run, "Die Strecke ist unterbrochen. Die Aufgabe lässt sich heute nicht auswerten.")
        }
        val start = attempt.startedAt!!
        val elapsed = run.activeSeconds - start
        return if (attempt.id.intense) tempo(run, attempt, hr, elapsed) else quiet(run, attempt, elapsed, hr)
    }

    private fun quiet(run: Run, attempt: MissionAttempt, elapsed: Double, hr: Int?): String? {
        val start = attempt.startedAt!!
        val meters = attempt.startedMeters!!
        val length = when (attempt.id) { MissionId.M01 -> 1000; MissionId.M05 -> 600; else -> 0 }
        val traveled = run.meters - meters
        val first = if (attempt.id == MissionId.M01 && traveled >= 500)
            CoachingEvidence.distance(run, meters, meters + 500) else null
        val duration = attempt.id.fixedSeconds(run)
        val complete = if (length > 0) traveled >= length else elapsed >= duration
        if (complete) {
            val whole = (if (length > 0) CoachingEvidence.distance(run, meters, meters + length)
                else CoachingEvidence.time(run, start, start + duration))
                ?: return if (!isBelt && length == 0 && elapsed < duration + 10) null
                else finish(run, MissionState.UNMEASURABLE, "Für diese Aufgabe fehlen durchgängige Bewegungsdaten.")
            val second = if (first != null) CoachingEvidence.distance(run, meters + 500, meters + 1000) else null
            if (attempt.id == MissionId.M03 && whole.hr == null)
                return finish(run, MissionState.UNMEASURABLE, "Für Ruhiger Motor fehlen Pulswerte.")
            val fraction = CoachingEvidence.bandFraction(run, whole.from + if (attempt.id == MissionId.M03) 60 else 0, whole.until) {
                when (attempt.id) {
                    MissionId.M03 -> it.hr?.let { value -> value <= plan.pulseTarget!!.high } == true
                    MissionId.M04, MissionId.M06 -> attempt.pace?.let { target -> it.pace >= target - 15 } == true
                    else -> attempt.pace?.let { target -> abs(it.pace - target) <= 15 } == true
                }
            }
            val gap = if (first != null && second != null) (second.pace - first.pace).roundToInt() else null
            val ok = fraction >= .8 && (attempt.id != MissionId.M01 || gap != null && abs(gap) <= 15)
            val endHr = if (attempt.id == MissionId.M04) CoachingEvidence.time(run, whole.until - 45, whole.until)?.hr else null
            val delta = endHr?.let { value -> startHr?.let { (value - it).roundToInt() } }
            current = attempt.copy(firstPace = first?.pace, secondPace = second?.pace, measuredFraction = fraction, hrChange = delta)
            val detail = when {
                gap != null && isBelt -> "Erste Hälfte ${spokenPace(first!!.pace)}. Zweite Hälfte ${spokenPace(second!!.pace)}."
                gap != null -> "Zweite Hälfte ${abs(gap)} Sekunden pro Kilometer ${if (gap < 0) "schneller" else "langsamer"}."
                delta == 0 -> "Dein Puls blieb ähnlich."
                delta != null -> "Der Puls liegt jetzt ${abs(delta)} Schläge ${if (delta < 0) "niedriger" else "höher"}."
                attempt.id == MissionId.M04 && isBelt -> "Für die Pulsauswertung fehlen Messwerte."
                else -> ""
            }
            val message = if (ok) "${attempt.id.title} geschafft. $detail" else "${attempt.id.title}: Ziel heute noch offen. $detail"
            return finish(run, if (ok) MissionState.SUCCEEDED else MissionState.NOT_MET, message.trim()).also {
                attempts[attempts.lastIndex] = attempts.last().copy(endedAt = whole.until,
                    endedMeters = if (length > 0) meters + length else run.meters)
            }
        }
        if (isBelt && length > 0 && elapsed >= 2 * attempt.id.duration(attempt.pace?.roundToInt())) {
            return finish(run, MissionState.PARTIAL, "Der geplante Zeitraum für die Aufgabe ist vorbei.")
        }
        val midpoint = if (length > 0) traveled >= length / 2 else elapsed >= duration / 2.0
        if (midpoint && !middleSaid) {
            middleSaid = true
            return when {
                first != null -> "Halbzeit. Erste Hälfte ${spokenPace(first.pace)}. Halte diesen Rhythmus."
                attempt.id == MissionId.M04 -> "Du bist in der ruhigeren Phase. Bleib dabei, ich prüfe gleich den Puls."
                else -> "Halbzeit bei ${attempt.id.title.lowercase()}. Halte den vereinbarten Rhythmus."
            }
        }
        if (isBelt) return beltCorrection(run, attempt, hr)
        if (elapsed < 30 || length > 0 && traveled < 200 || run.activeSeconds - lastCorrection < 60) return null
        val recent = CoachingEvidence.time(run, run.activeSeconds - 32, run.activeSeconds - 2) ?: return null
        if (length > 0 && recent.meters < 75) return null
        val target = first?.pace ?: attempt.pace
        val direction = when {
            attempt.id == MissionId.M03 && recent.hr?.let { it > plan.pulseTarget!!.high } == true -> -1
            attempt.id != MissionId.M03 && target != null && recent.pace < target - 15 -> -1
            hr != null && (plan.pulseTarget?.let { hr < it.high - 2 } ?: true) &&
                (run.mode != RunMode.OUTDOOR || (run.motion.lastOrNull()?.grade ?: 0.0) < 3) &&
                attempt.id in listOf(MissionId.M01, MissionId.M02, MissionId.M05) && target != null && recent.pace > target + 15 -> 1
            else -> 0
        }
        if (direction == 0) { outsideSince = null; return null }
        if (outsideSince == null) outsideSince = run.activeSeconds
        if (run.activeSeconds - outsideSince!! < 20) return null
        lastCorrection = run.activeSeconds
        outsideSince = null
        return if (direction < 0) "Du bist aus dem Zielbereich. Nimm etwas Tempo heraus und halte den Rhythmus."
            else "Du bist unter dem vereinbarten Tempo. Wenn es sich noch locker anfühlt, finde zurück in den Rhythmus."
    }

    private fun spokenPace(pace: Double): String =
        if (isBelt) BeltSpeed.target(pace)?.let(BeltSpeed::speak).orEmpty() else Metrics.pace(pace)

    private fun beltCorrection(run: Run, attempt: MissionAttempt, hr: Int?): String? {
        val t = run.activeSeconds
        val target = attempt.pace
        val pulseLimit = plan.pulseTarget?.high
        val speed = run.motion.lastOrNull()?.speed
        val actual = speed?.takeIf { it > 0 }?.let { 1000 / it }
        if (hr == null || actual == null) {
            outsideSince = null
            insideSince = null
            return null
        }
        val pulseTask = attempt.id == MissionId.M03
        val faster = target != null && actual < target - 15
        val slower = target != null && actual > target + 15 && attempt.id in listOf(MissionId.M01, MissionId.M02, MissionId.M05)
        val above = pulseTask && pulseLimit != null && hr > pulseLimit
        if (!above && (pulseTask || !faster && !slower)) {
            outsideSince = null
            if (insideSince == null) insideSince = t
            if (t - insideSince!! >= 60) beltCorrections = 0
            return null
        }
        insideSince = null
        if (outsideSince == null) outsideSince = t
        if (t - outsideSince!! < 30 || beltCorrections >= 2 || beltCorrections == 1 && t - lastCorrection < 120) return null
        beltCorrections++
        lastCorrection = t
        if (above) {
            val next = ((speed * 36).roundToInt() - 3).coerceAtLeast(1)
            return "Für ${attempt.id.title} liegt Puls $hr über dem Richtwert von $pulseLimit. Stell das Band auf etwa ${BeltSpeed.speak(next)}."
        }
        if (slower && plan.pulseTarget?.let { hr >= it.high } == true) return null
        return "Für ${attempt.id.title} bist du ${if (faster) "schneller" else "langsamer"} als vereinbart. Orientiere dich an ${spokenPace(target!!)}."
    }

    private fun tempo(run: Run, attempt: MissionAttempt, hr: Int?, elapsed: Double): String? {
        val phases = attempt.id.phases(plan.extraRepetitions)
        var end = 0
        val index = phases.indexOfFirst { phase -> end += phase.seconds; elapsed < end }
        val previous = phases.getOrNull(attempt.phase)
        if (previous?.fast == true && hr == null) {
            return finish(run, MissionState.PARTIAL, "Frischer Puls fehlt. Der schnelle Teil endet hier. Lauf locker weiter.")
        }
        if (index == attempt.phase) {
            if (previous?.fast == true && attempt.id != MissionId.M08 && elapsed > end - previous.seconds + 35 &&
                run.activeSeconds - lastCorrection >= 60) {
                val recent = CoachingEvidence.time(run, run.activeSeconds - 32, run.activeSeconds - 2)
                val target = fastPace(run, attempt)
                if (recent != null && target != null && recent.pace < target - 15) {
                    lastCorrection = run.activeSeconds
                    return if (isBelt) "Du bist im zügigen Abschnitt über dem vereinbarten Tempo. Stell auf etwa ${spokenPace(target)}." else "Etwas langsamer. Halte das vereinbarte Tempo."
                }
            }
            return null
        }
        if (previous?.fast == true && !recoveryOnly) {
            val window = CoachingEvidence.time(run, phaseStarted + if (attempt.id == MissionId.M08) 0 else 10, run.activeSeconds - 2)
            val target = fastPace(run, attempt)
            if (window != null) {
                fastMeasured++
                if (target != null && abs(window.pace - target) <= 20) fastPasses++
            }
        }
        if (index < 0) {
            val required = phases.count { it.fast }
            val state = when {
                recoveryOnly -> MissionState.PARTIAL
                fastMeasured < required -> MissionState.UNMEASURABLE
                attempt.id == MissionId.M08 -> MissionState.PARTIAL
                fastPasses == required -> MissionState.SUCCEEDED
                else -> MissionState.NOT_MET
            }
            val measured = if (attempt.id == MissionId.M08 && fastMeasured == required) "Vier Steigerungen begleitet. Bestätige nach dem Lauf die Ausführung."
                else if (attempt.id == MissionId.M08) "Für die Steigerungen fehlen verwertbare Bewegungsdaten."
                else "$fastPasses von $required schnellen Abschnitten im vereinbarten Tempo."
            current = attempt.copy(measuredFraction = fastMeasured.toDouble() / required)
            return finish(run, state, measured + " Jetzt locker weiter.")
        }
        current = attempt.copy(phase = index)
        phaseStarted = run.activeSeconds
        if (!phases[index].fast) return "Tempoabschnitt vorbei. Jetzt ${phases[index].seconds} Sekunden locker."
        if (hr == null) {
            recoveryOnly = true
            return finish(run, MissionState.PARTIAL, "Frischer Puls fehlt. Die schnellen Abschnitte enden hier. Bleib locker.")
        }
        val pace = fastPace(run, attempt)
        return fastCue(attempt.id, pace, phases[index].seconds)
    }

    private fun fastPace(run: Run, attempt: MissionAttempt): Double? {
        val pace = if (attempt.id == MissionId.M07 && !isBelt) attempt.pace?.minus(12) else plannedTempo(run)
        return if (isBelt) BeltSpeed.roundedPace(pace) else pace
    }

    private fun plannedTempo(run: Run): Double? = plan.tempoPace?.let { pace ->
        if (run.mode == RunMode.TREADMILL) pace * Grade.loadFactor(run.motion.lastOrNull()?.grade ?: 0.0)
        else pace.toDouble()
    }

    fun snapshot(): List<MissionAttempt> = attempts.toList() + listOfNotNull(current)

    private fun fastCue(id: MissionId, pace: Double?, seconds: Int): String =
        if (id == MissionId.M08) "Fünfzehn Sekunden flüssig beschleunigen, ohne Sprint."
        else "$seconds Sekunden kontrolliert zügig${pace?.let { ", Richtung ${spokenPace(it)}" }.orEmpty()}."
}
