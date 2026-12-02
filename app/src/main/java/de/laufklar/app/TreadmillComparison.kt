package de.laufklar.app

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

enum class BeltComparisonReason(val label: String) {
    NONE(""),
    FIRST_RUN("Für den Pulsvergleich fehlt ein früherer Laufbandlauf."),
    CONDITIONS("Für die Tagesform oder die Bedingungen fehlt ein vergleichbarer Lauf."),
    PULSE("Es fehlen durchgängige Pulsmessungen im passenden Abschnitt."),
    GRADE("Die Steigung fehlt in mindestens einem passenden Abschnitt."),
    SHORT("Es gibt einen kürzeren passenden Abschnitt. Für den Index brauchen wir drei Minuten."),
    SPEED("Für den Index brauchen beide Abschnitte dasselbe Bandtempo und dieselbe Steigung.")
}

enum class BeltMatch { EXACT, SIMILAR, SHORT }
enum class GradeOrigin(val label: String) {
    START_VALUE("0 % Startwert"), MANUAL("manuell eingestellt"), RECORDED("aufgezeichnet")
}
data class BeltWindow(val section: Section, val speedTenths: Int, val origin: GradeOrigin?)
data class BeltPair(val current: BeltWindow, val previous: BeltWindow)
data class BeltTrendPoint(val date: Long, val bpm: Double)
data class BeltTrend(val speedTenths: Int, val grade: Double, val points: List<BeltTrendPoint>)

data class BeltComparison(
    val referenceId: String, val referenceRevision: Long, val date: Long, val kind: BeltMatch,
    val pairs: List<BeltPair>, val version: Int = 1
) {
    private val weights get() = pairs.map { minOf(it.current.section.coverage, it.previous.section.coverage) * it.current.section.seconds }
    val currentHr get() = pairs.zip(weights).sumOf { (pair, weight) -> pair.current.section.hr!! * weight } / weights.sum()
    val previousHr get() = pairs.zip(weights).sumOf { (pair, weight) -> pair.previous.section.hr!! * weight } / weights.sum()
    val index get() = if (kind == BeltMatch.EXACT && currentHr.isFinite() && previousHr.isFinite() &&
        currentHr > 0 && previousHr > 0) (100 * previousHr / currentHr).roundToInt() else null
    val delta get() = (currentHr - previousHr).roundToInt()
    val minutes get() = pairs.sumOf { it.current.section.seconds } / 60
    val explanation get() = when {
        pairs.any { it.current.section.stableGrade == null || it.previous.section.stableGrade == null } -> BeltComparisonReason.GRADE
        kind == BeltMatch.SHORT -> BeltComparisonReason.SHORT
        kind == BeltMatch.SIMILAR -> BeltComparisonReason.SPEED
        else -> BeltComparisonReason.NONE
    }

    fun spoken(): String {
        val today = currentHr.roundToInt()
        val previous = previousHr.roundToInt()
        val pair = pairs.first()
        return when (kind) {
            BeltMatch.EXACT -> "Bei gleicher Bandbelastung lag dein Puls heute bei $today, beim Vergleichslauf bei $previous."
            BeltMatch.SHORT -> "Bei ${BeltSpeed.speak(pair.current.speedTenths)} lag dein Puls heute bei $today, beim Vergleichslauf bei $previous. ${explanation.label}"
            BeltMatch.SIMILAR -> "Bei ${BeltSpeed.speak(pair.current.speedTenths)} lag dein Puls heute bei $today. Beim Vergleichslauf bei ${BeltSpeed.speak(pair.previous.speedTenths)} waren es $previous."
        }
    }

    fun asRunComparison(reference: Run): RunComparison {
        val sections = pairs.map { ComparedSection(0.0, it.current.section.meters, it.current.section, it.previous.section) }
        val pace = sections.sumOf { it.current.seconds } * 1000 / sections.sumOf { it.current.meters }
        val priorPace = sections.sumOf { it.previous.seconds } * 1000 / sections.sumOf { it.previous.meters }
        return RunComparison(reference.id, date, sections, pace, priorPace, currentHr, previousHr,
            ComparisonEngine.classify(pace - priorPace, currentHr - previousHr), reference.distance,
            reference.activeSeconds, (reference.ended!! - reference.started) / 1000.0, false, referenceRevision = referenceRevision)
    }
}

internal object TreadmillComparison {
    data class Result(val match: BeltComparison? = null, val reason: BeltComparisonReason = BeltComparisonReason.NONE,
                      val trend: BeltTrend? = null, val reference: Run? = null)
    private data class CacheKey(val id: String, val revision: Long, val seconds: Double, val version: Int = 1)
    private data class Windows(val long: List<BeltWindow>, val short: List<BeltWindow>, val pulseGaps: Boolean = false)
    private val cache = object : LinkedHashMap<CacheKey, Windows>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Windows>?) = size > 96
    }

    fun evaluate(run: Run, history: List<Run>, trend: Boolean = false): Result {
        if (run.recovered || run.unusualConditions || run.readiness != Readiness.READY.name)
            return Result(reason = BeltComparisonReason.CONDITIONS)
        val earlier = history.filter { it.id != run.id && it.started < run.started && it.mode == RunMode.TREADMILL &&
            it.ended != null && !it.recovered }.sortedByDescending { it.started }.distinctBy { it.id }
        if (earlier.isEmpty()) return Result(reason = BeltComparisonReason.FIRST_RUN)
        val eligible = earlier.filter { !it.unusualConditions && Metrics.sameReadiness(run, it) && compatible(run, it) }
        if (eligible.isEmpty()) return Result(reason = BeltComparisonReason.CONDITIONS)
        val current = windows(run)
        var similar: Pair<Run, List<BeltPair>>? = null
        var short: Pair<Run, BeltPair>? = null
        var hasPulse = false
        var pulseGaps = false
        for (reference in eligible) {
            val previous = windows(reference)
            hasPulse = hasPulse || previous.short.isNotEmpty()
            pulseGaps = pulseGaps || previous.pulseGaps
            val exact = pairs(current.long, previous.long, 0)
            if (exact.isNotEmpty()) return Result(create(reference, BeltMatch.EXACT, exact),
                trend = if (trend) trend(run, current.long, eligible) else null, reference = reference)
            if (similar == null) pairs(current.long, previous.long, 3).firstOrNull()?.let { similar = reference to listOf(it) }
            if (short == null) {
                val byStart = previous.short.associateBy { it.section.from }
                current.short.firstNotNullOfOrNull { a ->
                    byStart[a.section.from]?.takeIf { b ->
                        a.speedTenths == b.speedTenths && (a.section.stableGrade == null || b.section.stableGrade == null || gradeMatches(a, b))
                    }?.let { BeltPair(a, it) }
                }?.let { short = reference to it }
            }
        }
        similar?.let { (reference, found) -> return Result(create(reference, BeltMatch.SIMILAR, found), reference = reference) }
        short?.let { (reference, found) -> return Result(create(reference, BeltMatch.SHORT, listOf(found)), reference = reference) }
        val reason = when {
            (run.motion.any { (it.speed ?: 0.0) > 0 } && run.motion.none { it.grade != null }) ||
                eligible.all { old -> old.motion.isNotEmpty() && old.motion.none { it.grade != null } } -> BeltComparisonReason.GRADE
            (current.short.isEmpty() && (current.pulseGaps || run.pulses.isEmpty())) || (!hasPulse && (pulseGaps || eligible.all { it.pulses.isEmpty() })) -> BeltComparisonReason.PULSE
            else -> BeltComparisonReason.SPEED
        }
        return Result(reason = reason)
    }

    private fun compatible(a: Run, b: Run): Boolean {
        val manual = setOf(TargetSource.USER_DEFINED_UNVERIFIED, TargetSource.USER_CALIBRATED_THRESHOLD)
        val x = a.sessionPlan?.source
        val y = b.sessionPlan?.source
        return (x !in manual && y !in manual) || (x == y && a.zoneBounds == b.zoneBounds)
    }

    private fun create(reference: Run, kind: BeltMatch, pairs: List<BeltPair>) =
        BeltComparison(reference.id, reference.revision, reference.started, kind, pairs)

    private fun gradeMatches(a: BeltWindow, b: BeltWindow): Boolean {
        val x = a.section.stableGrade ?: return false
        val y = b.section.stableGrade ?: return false
        return abs(x - y) <= .25
    }

    private fun pairs(current: List<BeltWindow>, previous: List<BeltWindow>, tolerance: Int): List<BeltPair> {
        val bySpeed = previous.groupBy { it.speedTenths }
        val candidates = current.flatMap { a ->
            ((a.speedTenths - tolerance)..(a.speedTenths + tolerance)).flatMap { bySpeed[it].orEmpty() }
                .filter { abs(a.section.from - it.section.from) <= 300 && gradeMatches(a, it) }
                .map { BeltPair(a, it) }
        }
        fun overlap(a: BeltWindow, b: BeltWindow) = a.section.from < b.section.until && b.section.from < a.section.until
        val close = candidates.filter { abs(it.current.section.from - it.previous.section.from) <= 180 }
        val sorted = close.ifEmpty { candidates }.sortedWith(compareBy(
            { abs(it.current.section.stableGrade!! - it.previous.section.stableGrade!!) },
            { abs(it.current.section.from - it.previous.section.from) },
            { -minOf(it.current.section.coverage, it.previous.section.coverage) },
            { it.current.section.from }, { it.previous.section.from }))
        val result = mutableListOf<BeltPair>()
        for (pair in sorted) {
            if (result.none { overlap(it.current, pair.current) || overlap(it.previous, pair.previous) }) result += pair
        }
        return result
    }

    private fun windows(run: Run): Windows {
        val key = CacheKey(run.id, run.revision, run.activeSeconds)
        if (run.ended == null) return scan(run)
        synchronized(cache) { cache[key] }?.let { return it }
        return scan(run).also { synchronized(cache) { cache[key] = it } }
    }

    private data class Setting(val speedTenths: Int, val grade: Double?)
    private fun scan(run: Run): Windows {
        val fastAttempts = run.missionAttempts.filter { it.id.intense && it.startedAt != null }
        if (run.hasTempoWork() && fastAttempts.isEmpty()) return Windows(emptyList(), emptyList())
        val blocked = fastAttempts.flatMap { attempt ->
            var start = attempt.startedAt!!
            val end = attempt.endedAt ?: run.activeSeconds
            attempt.id.phases(run.sessionPlan?.extraRepetitions ?: 0).mapNotNull { phase ->
                val from = start
                start += phase.seconds
                if (phase.fast && from < end) from..(minOf(start, end) + 60) else null
            }
        } + run.coachEvents.filter { it.kind == CueKind.EFFORT }.map { event ->
            val end = run.coachEvents.firstOrNull { it.kind == CueKind.RECOVERY && it.elapsed > event.elapsed }?.elapsed
            event.elapsed..((end ?: run.activeSeconds) + 60)
        }
        val warmup = run.sessionPlan?.warmup ?: run.phases.firstOrNull()?.duration?.takeIf { it > 0 } ?: 480
        val motion = run.motion
        var segmentStart = 0
        val long = mutableListOf<BeltWindow>()
        val short = mutableListOf<BeltWindow>()
        var pulseGaps = false
        fun setting(sample: Motion) = sample.speed?.takeIf { it.isFinite() && it > 0 }
            ?.let { Setting((it * 36).roundToInt(), sample.grade) }
        fun addWindows(end: Int) {
            val first = motion[segmentStart]
            val last = motion[end]
            val settings = setting(first) ?: return
            val start = kotlin.math.ceil(maxOf(warmup.toDouble(), first.elapsed + 60) / 15).toInt() * 15
            for (second in start..(last.elapsed.toInt() - 90) step 15) {
                fun sample(seconds: Int): BeltWindow? {
                    val from = second.toDouble()
                    val until = from + seconds
                    if (until > last.elapsed || blocked.any { it.start < until && it.endInclusive > from }) return null
                    // Include the settling period in motion/pause validation.
                    if (run.pauses.isNotEmpty() && CoachingEvidence.time(run, from - 60, until) == null) return null
                    val section = CoachingEvidence.time(run, from, until) ?: return null
                    if (section.hr == null) {
                        pulseGaps = true
                        return null
                    }
                    val origin = motion[motion.binarySearch { it.elapsed.compareTo(from) }.let { if (it < 0) -it - 1 else it }]
                        .gradeOrigin ?: settings.grade?.let { GradeOrigin.RECORDED }
                    return BeltWindow(section, settings.speedTenths, origin)
                }
                sample(90)?.let(short::add)
                if (settings.grade != null) sample(180)?.takeIf { it.section.stableGrade != null }?.let(long::add)
            }
        }
        for (i in 1 until motion.size) {
            val a = motion[i - 1]
            val b = motion[i]
            if (setting(a) != setting(b) || b.time - a.time !in 1..10_000 ||
                abs((b.time - a.time) / 1000.0 - (b.elapsed - a.elapsed)) > 2.5) {
                addWindows(i - 1)
                segmentStart = i
            }
        }
        if (motion.isNotEmpty()) addWindows(motion.lastIndex)
        return Windows(long, short, pulseGaps)
    }

    private fun trend(run: Run, current: List<BeltWindow>, history: List<Run>): BeltTrend? {
        fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
        return current.distinctBy { it.speedTenths to it.section.stableGrade }.mapNotNull { group ->
            val active = current.filter { it.speedTenths == group.speedTenths && gradeMatches(it, group) }
            val points = history.mapNotNull { old ->
                pairs(active, windows(old).long, 0).firstOrNull()?.let {
                    val today = it.current.section.hr!!
                    BeltTrendPoint(old.started, it.previous.section.hr!!) to today
                }
            }.distinctBy { day(it.first.date) }.filter { day(it.first.date) != day(run.started) }
            if (points.size < 2) null else {
                // Use the same current time window for every trend point.
                val anchor = active.maxByOrNull { a ->
                    history.count { old -> pairs(listOf(a), windows(old).long, 0).isNotEmpty() }
                }!!
                val aligned = history.mapNotNull { old ->
                    pairs(listOf(anchor), windows(old).long, 0).firstOrNull()?.let { BeltTrendPoint(old.started, it.previous.section.hr!!) }
                }.filter { day(it.date) != day(run.started) }.distinctBy { day(it.date) }
                if (aligned.size < 2) null else BeltTrend(group.speedTenths, anchor.section.stableGrade!!,
                    (aligned + BeltTrendPoint(run.started, anchor.section.hr!!)).sortedBy { it.date })
            }
        }.maxWithOrNull(compareBy({ it.points.size }, { it.points[it.points.lastIndex - 1].date }))
    }
}
