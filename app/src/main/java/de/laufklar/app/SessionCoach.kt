package de.laufklar.app

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class SessionCoach(private val plan: SessionPlan, private val history: List<Run>, private val profile: Profile) {
    private val runner = MissionRunner(plan)
    private val effort = EffortMonitor()
    private val route = RouteMatcher(history)
    private val belt = TreadmillGuidance(plan, profile)
    private val events = mutableListOf<CoachEvent>()
    private var routeMatch: RouteMatch? = null
    private var nextRouteCheck = 0.0
    private var nextDistance = profile.cueMeters.toDouble()
    private var openingOutside: Double? = null
    private var openingSaid = false
    private var lastResume = -1000.0
    private var lastInfo = -1000.0
    private var closingSaid = false
    private var nearEndSaid = false
    private var comparisonSaid = false
    private var slowDriftSince: Double? = null
    private var slowDriftCheck = 0.0
    private var driftReviewAt: Double? = null
    private var driftAtCue: Int? = null
    private var driftEpisode = false
    private var exhausted = false
    private var offered = false
    private var startDelaySaid = false
    private var referenceWindow: List<TrackPoint> = emptyList()
    private var planDurationSaid = false
    private var beltOffer: BeltOffer? = null
    private var firstDeclinedAt: Double? = null
    private val usedFreeOffers get() = runner.attempts.size + if (firstDeclinedAt != null) 1 else 0
    private var announcedOffers = 0
    private var lastLead = 0.0
    private var benchmark: BeltBenchmark? = null
    private var offerClosed = false
    private var warmupDismissed = false
    private var pendingEnd: String? = null

    fun snapshot(run: Run): Run {
        val attempts = runner.snapshot().ifEmpty {
            if (exhausted) emptyList()
            else listOfNotNull(plan.missions.firstOrNull()?.let { MissionAttempt(it, if (offered) MissionState.OFFERED else MissionState.PLANNED) })
        }
        val session = if (run.mode == RunMode.TREADMILL && belt.target != plan.pulseTarget)
            plan.copy(pulseTarget = belt.target) else plan
        return run.copy(sessionPlan = session, missionAttempts = attempts, coachEvents = events.toList(),
            coachMission = runner.current?.id?.title ?: plan.missions.firstOrNull()?.title.orEmpty(),
            beltWarmupDismissed = warmupDismissed, beltOffer = beltOffer,
            coachOutcome = attempts.lastOrNull { it.state.terminal }?.result.orEmpty())
    }

    private fun emit(run: Run, kind: CueKind, message: String, speedUpBelow: Int? = null): CoachEvent {
        lastInfo = run.activeSeconds
        return CoachEvent(run.activeSeconds, kind, message, speedUpBelow).also { events += it }
    }

    fun skip(run: Run): CoachEvent? {
        if (plan.beltIntent != null) {
            if (plan.beltIntent == BeltIntent.FREE && !warmupDismissed && run.activeSeconds < plan.warmup) {
                warmupDismissed = true
                return null
            }
            if (plan.beltIntent == BeltIntent.FREE && runner.current == null) {
                if (beltOffer == null) return null
                beltOffer = null
                if (usedFreeOffers == 0) {
                    firstDeclinedAt = run.activeSeconds
                    return emit(run, CueKind.SKIP, "Aufgabe übersprungen. Später kann noch eine andere kommen.")
                }
                offerClosed = true
                return emit(run, CueKind.SKIP, "Du läufst jetzt frei.")
            }
            if (exhausted && offerClosed && warmupDismissed) return null
            val message = if (runner.current != null) "Aufgabe beendet. Jetzt läufst du frei." else "Du läufst jetzt frei."
            if (runner.current != null || !exhausted && runner.attempts.isEmpty() && plan.missions.isNotEmpty()) runner.skip(run, message)
            exhausted = true
            offerClosed = true
            beltOffer = null
            warmupDismissed = true
            pendingEnd = null
            return emit(run, CueKind.SKIP, message)
        }
        if (runner.current == null && runner.attempts.isNotEmpty()) return null
        exhausted = true
        closingSaid = true
        val message = if (run.mode == RunMode.TREADMILL)
            "Aufgabe übersprungen. Wir laufen frei weiter. ${if (run.activeSeconds < plan.warmup) "Wärme dich weiter locker auf." else "Finde ein Tempo, bei dem du ganze Sätze sprechen kannst."} Ich begleite dich weiter nach Puls."
        else "Aufgabe übersprungen. Laufe frei weiter. Ich melde mich zu Puls und Strecke."
        runner.skip(run, message)
        return emit(run, CueKind.SKIP, message)
    }

    fun beltSettingsChanged(run: Run, changedGrade: Boolean): CoachEvent? {
        belt.settingsChanged(run.activeSeconds)
        beltOffer = null
        if (!changedGrade || runner.current == null) return null
        closingSaid = true
        offerClosed = true
        val message = runner.finish(run, MissionState.PARTIAL,
            "Die Steigung hat sich geändert. Die Aufgabe endet hier. Laufe locker weiter, bis sich dein Puls eingependelt hat.")
        return emit(run, CueKind.SKIP, message)
    }

    fun pause(run: Run): CoachEvent? {
        beltOffer = null
        if (runner.current != null) offerClosed = true
        val message = runner.interrupt(run, if (runner.current?.id?.intense == true)
            "Die Tempoaufgabe endet wegen der Pause. Laufe danach ruhig weiter."
            else "Die Pause unterbricht die Messung der Aufgabe.")
        return message?.let { emit(run, CueKind.TASK, it) }
    }

    fun resume(run: Run) {
        lastResume = run.activeSeconds
        slowDriftSince = null
        if (driftReviewAt != null) driftReviewAt = run.activeSeconds + 120
        openingOutside = null
    }

    fun finish(run: Run): Run {
        beltOffer = null
        if (runner.current == null && runner.attempts.isEmpty()) exhausted = true
        runner.current?.let {
            runner.finish(run, MissionState.PARTIAL, "Lauf beendet, bevor die Aufgabe vollständig ausgewertet werden konnte.")
        }
        return snapshot(run)
    }

    fun update(run: Run, now: Long): CoachEvent? {
        if (plan.beltIntent != null && run.mode == RunMode.TREADMILL) return updateBelt(run, now)
        val t = run.activeSeconds
        val hr = Metrics.freshHr(run.pulses, now)
        val treadmill = run.mode == RunMode.TREADMILL
        val crossed = run.meters >= nextDistance
        val distance = if (crossed) {
            val milestone = floor(run.meters / profile.cueMeters) * profile.cueMeters
            nextDistance = milestone + profile.cueMeters
            "${Metrics.spokenKm(milestone)} Kilometer."
        } else ""
        if (events.isEmpty()) {
            offered = true
            val target = plan.pulseTarget?.let { " Heute orientieren wir uns locker an ${it.low} bis ${it.high} Schlägen, ${it.source.label}." }
                ?: if (treadmill) " Für deinen ersten Pulsrichtwert brauche ich drei gleichmäßige Minuten. Verbinde den Pulssensor und trag Tempo und Steigung ein, auch null Prozent."
                else " Für deinen Pulsrichtwert brauche ich gleichmäßige Läufe mit Pulsmessung."
            return emit(run, CueKind.START,
                "${plan.title}. Erst ${plan.warmup / 60} Minuten locker ankommen. Danach: ${plan.missions.first().title}.$target")
        }
        val resumed = t - lastResume < 40
        val fast = runner.current?.let { it.id.phases(plan.extraRepetitions).getOrNull(it.phase)?.fast } == true
        // A measured maximum still gives estimated training boundaries, not a measured threshold.
        val effortCue = effort.update(run, profile, now, fast, limitOverride = when {
            fast -> profile.bounds[4]
            treadmill -> profile.bounds[4]
            plan.pulseTarget != null -> plan.pulseTarget.high + 1
            else -> profile.bounds[4]
        }, estimatedTarget = plan.pulseTarget?.source != TargetSource.USER_CALIBRATED_THRESHOLD, allowDrift = !resumed && t >= plan.warmup)
        if (effortCue != null) {
            if (!effortCue.recovered && runner.current?.id?.intense == true) {
                runner.finish(run, MissionState.PARTIAL, "Tempoaufgabe zur Entlastung beendet.")
                exhausted = true
            }
            return emit(run, if (effortCue.recovered) CueKind.RECOVERY else CueKind.EFFORT,
                "${effortCue.text}${if (distance.isNotBlank()) " $distance" else ""}")
        }
        if (!fast && !resumed && !effort.active) {
            drift(run, hr)?.let { return emit(run, it.first, it.second) }
        }
        if (!treadmill && t >= 60 && t < 300 && !openingSaid && !resumed && plan.openingPace != null) {
            val section = CoachingEvidence.time(run, t - 60, t - 2)
            if (section != null && section.effortPace < plan.openingPace - 20) {
                if (openingOutside == null) openingOutside = t
                if (t - openingOutside!! >= 30) {
                    openingSaid = true
                    return emit(run, CueKind.TASK, if ((section.loadFactor ?: 1.0) > 1.10)
                        "Der Anstieg macht den Einstieg anstrengender. Nimm etwas Tempo heraus."
                    else "Für den ruhigen Einstieg bist du schneller als geplant. Nimm etwas Tempo heraus.")
                }
            } else openingOutside = null
        }
        if (!treadmill && t >= nextRouteCheck) {
            routeMatch = route.match(run)
            nextRouteCheck = t + 10
        }
        val match = routeMatch?.takeIf { now - (run.points.lastOrNull()?.time ?: 0) in 0..10_000 }
        val attempt = runner.current
        if (treadmill && attempt == null && !effort.active && !driftEpisode && !resumed) {
            belt.learn(snapshot(run))?.let {
                return emit(run, CueKind.GUIDANCE,
                    "Dein Puls war drei Minuten gleichmäßig. Für lockere Abschnitte orientieren wir uns vorläufig an ${it.low} bis ${it.high} Schlägen.")
            }
        }
        if (attempt != null) {
            val increasedLoad = effort.active || driftEpisode
            if (increasedLoad && attempt.id !in listOf(MissionId.M03, MissionId.M04, MissionId.M06))
                return emit(run, CueKind.TASK, runner.finish(run, MissionState.PARTIAL, "Wir beenden die Aufgabe und laufen erst einmal ruhiger."))
            if (attempt.id == MissionId.M05 && run.meters >= attempt.startedMeters!! + 600 &&
                !followsReference(run, attempt)) {
                return emit(run, CueKind.TASK, runner.finish(run, MissionState.UNMEASURABLE,
                    "Die Strecke wich vom Referenzstück ab. Das Ergebnis bleibt offen."))
            }
            runner.update(run, hr)?.let { message ->
                val kind = if (runner.current?.id?.intense == true) CueKind.PHASE else CueKind.TASK
                return emit(run, kind, message)
            }
        } else if (t >= plan.warmup + 90 && !resumed && !effort.active && !driftEpisode && !exhausted) {
            // A follow-up can wait a tick for the regular distance and pulse announcement.
            if (!crossed || runner.attempts.isEmpty()) startMission(run, hr, match)?.let {
                val kind = if (runner.current?.id?.intense == true) CueKind.PHASE else CueKind.TASK
                return emit(run, kind, it)
            }
            if (t >= plan.warmup + 150 && !startDelaySaid && runner.attempts.isEmpty()) {
                startDelaySaid = true
                return emit(run, CueKind.TASK, "Für die Aufgabe warte ich auf einen gleichmäßigen, gut gemessenen Abschnitt. Lauf locker weiter.")
            }
        }
        if (!treadmill && runner.current == null && runner.attempts.isNotEmpty() && !closingSaid && t - lastInfo >= 25) {
            closingSaid = true
            if (!canContinueRound(run))
                return emit(run, CueKind.TASK, "Die Aufgabe ist ausgewertet. Den Rest der Runde halten wir ruhig.")
        }
        if (run.workout == Workout.LONG && !planDurationSaid &&
            run.plannedSeconds?.let { t >= it } == true && runner.current == null) {
            planDurationSaid = true
            return emit(run, CueKind.TASK, "Der vorgeschlagene Umfang ist erreicht. Lauf den Rest ruhig. Du entscheidest, wann du fertig bist.")
        }
        if (runner.current == null && !nearEndSaid && match != null && match.progress > 1000 && match.remaining in 100.0..550.0) {
            nearEndSaid = true
            return emit(run, CueKind.ROUTE, "Noch etwa ${(match.remaining / 50).roundToInt() * 50} Meter bis zum Ende der aufgezeichneten Runde. Bleib im ruhigen Rhythmus.")
        }
        if (treadmill && runner.current == null && !resumed && !effort.active && !driftEpisode) {
            belt.cue(run, hr, lastInfo, canIncrease = !plan.intense && t >= effort.settlingUntil)?.let {
                return emit(run, CueKind.GUIDANCE, if (distance.isEmpty()) it.text else "$distance ${it.text}", it.speedUpBelow)
            }
        }
        if (distance.isEmpty()) return null
        if (treadmill && t - lastInfo < 35) return null
        if (!comparisonSaid && !plan.intense && runner.current == null && t >= 720) {
            val result = ComparisonEngine.evaluate(snapshot(run), history).result
            if (result != null) {
                comparisonSaid = true
                return emit(run, CueKind.PROGRESS, "$distance ${result.text()} Den nächsten Vergleich hörst du beim Abschluss.")
            }
        }
        val pace = Metrics.recentPace(run.motion, t)
        val context = when {
            hr == null -> "Gerade fehlt verlässlicher Puls."
            fast -> "Puls $hr. Halte den vereinbarten Tempoabschnitt."
            effort.active || driftEpisode -> "Puls $hr. Bleib beim ruhigeren Tempo."
            runner.current != null -> {
                val target = plan.pulseTarget
                if (target == null) "Puls $hr. Halte den Rhythmus der Aufgabe."
                else "Puls $hr, ${if (hr > target.high) "über" else if (hr < target.low) "unter" else "im"} heutigen Bereich."
            }
            treadmill -> "Puls $hr, ${if (profile.zone(hr) == 0) "unter Zone 1" else "Zone ${profile.zone(hr)}"}."
            run.motion.lastOrNull()?.takeIf { t - it.elapsed < 10 }?.grade?.let { it >= 3 } == true ->
                "Puls $hr. Am Anstieg zählt die Anstrengung. Halte es locker."
            plan.pulseTarget != null -> plan.pulseTarget.context(hr)
            else -> "Puls $hr. ${zonePurpose(profile.zone(hr))}"
        }
        return emit(run, CueKind.DISTANCE, "$distance ${pace?.let { "Pace ${Metrics.pace(it)}. " }.orEmpty()}$context")
    }

    fun startBeltOffer(run: Run, now: Long, expected: BeltOffer): CoachEvent? {
        if (beltOffer != expected || runner.current != null || offerClosed ||
            effort.active || driftEpisode || (expected.mission == MissionId.M03 && Metrics.freshHr(run.pulses, now) == null)) return null
        val recent = stableBeltSection(run) ?: return null
        beltOffer = null
        offerClosed = plan.beltIntent != BeltIntent.FREE || usedFreeOffers > 0
        pendingEnd = null
        return emit(run, CueKind.TASK, runner.start(expected.mission, run, expected.pace, recent.hr))
    }

    private fun stableBeltSection(run: Run): Section? {
        val t = run.activeSeconds
        val recent = CoachingEvidence.time(run, t - 122, t - 2) ?: return null
        if (recent.pace !in 180.0..1200.0 || recent.stableGrade == null ||
            CoachingEvidence.bandFraction(run, recent.from, recent.until) { abs(it.pace - recent.pace) <= 30 } < .8) return null
        return recent
    }

    private fun freeOffer(run: Run, hr: Int?): BeltOffer? {
        val previous = runner.attempts.lastOrNull()
        if (offerClosed || run.activeSeconds < plan.warmup || usedFreeOffers >= 2 ||
            hr != null && hr >= profile.bounds[3] || run.readiness != Readiness.READY.name) return null
        if (previous != null && previous.state !in listOf(MissionState.SUCCEEDED, MissionState.NOT_MET)) return null
        val lastOfferEnd = previous?.endedAt ?: firstDeclinedAt
        if (lastOfferEnd != null && run.activeSeconds - lastOfferEnd < 120) return null
        val recent = stableBeltSection(run) ?: return null
        val id = when {
            usedFreeOffers == 0 -> MissionId.M02
            plan.pulseTarget != null && hr != null && recent.hr != null -> MissionId.M03
            else -> MissionId.M04
        }
        val pace = if (id == MissionId.M04) (recent.pace + 25).coerceAtMost(1200.0) else recent.pace
        return BeltSpeed.roundedPace(pace)?.let { BeltOffer(id, it) }
    }

    private fun updateBelt(run: Run, now: Long): CoachEvent? {
        val t = run.activeSeconds
        val hr = Metrics.freshHr(run.pulses, now)
        if (events.isEmpty()) {
            offered = plan.missions.isNotEmpty()
            val intro = if (offered) "Fünf Minuten ankommen. Danach ${plan.missions.first().title}." else
                "Du bestimmst Tempo und Dauer. Stell das Bandtempo ein für Aufgaben und Vergleiche."
            return emit(run, CueKind.START, "${plan.title}. $intro")
        }
        val attempt = runner.current
        val fast = attempt?.id?.phases(plan.extraRepetitions)?.getOrNull(attempt.phase)?.fast == true
        val resumed = t - lastResume < 40
        val monitor = effort.update(run, profile, now, fast, limitOverride = profile.bounds[4],
            estimatedTarget = true, allowDrift = false, belt = true)
        val driftCue = if (monitor == null && !effort.active && !resumed && !fast) drift(run, hr) else null
        var missionMessage: String? = null
        if (attempt != null) {
            val warning = monitor?.recovered == false || driftCue?.first == CueKind.EFFORT
            missionMessage = runner.update(run, hr)
            if (runner.current != null && warning) {
                missionMessage = runner.finish(run, MissionState.PARTIAL, "Wir beenden die Aufgabe zur Entlastung.")
                offerClosed = true
            }
            if (runner.current == null) {
                exhausted = true
                pendingEnd = "Aufgabe beendet. ${missionMessage.orEmpty()} ${if (attempt.id.intense || run.workout == Workout.BASELINE) "Jetzt locker auslaufen." else "Jetzt läufst du frei."}"
                missionMessage = null
            }
        }
        if (monitor != null || driftCue != null) beltOffer = null
        if (monitor != null) return emit(run, if (monitor.recovered) CueKind.RECOVERY else CueKind.EFFORT, monitor.text)
        if (driftCue != null) return emit(run, driftCue.first, driftCue.second)
        pendingEnd?.let { pendingEnd = null; return emit(run, CueKind.TASK, it) }
        missionMessage?.let { return emit(run, if (attempt?.id?.intense == true) CueKind.PHASE else CueKind.TASK, it) }

        if (t >= plan.warmup && attempt == null && offered && !exhausted && runner.attempts.isEmpty()) {
            val id = plan.missions.first()
            val recent = if (!resumed && !effort.active && !driftEpisode) stableBeltSection(run) else null
            val timeLeft = (plan.seconds ?: run.plannedSeconds)?.minus(t)
            val needed = if (id.intense) id.phases(plan.extraRepetitions).sumOf { it.seconds } + 300 else 0
            val fits = !id.intense || timeLeft != null && timeLeft >= needed
            val needsPulse = id.intense || id == MissionId.M03
            if (recent != null && fits && (!needsPulse || hr != null && hr < profile.bounds[4])) {
                val pace = if (id == MissionId.M04) (recent.pace + 25).coerceAtMost(1200.0) else recent.pace
                return emit(run, if (id.intense) CueKind.PHASE else CueKind.TASK, runner.start(id, run, pace, recent.hr))
            }
            if (t >= plan.warmup + 120 || !fits) {
                exhausted = true
                offerClosed = true
                val reason = if (!fits) "Für die geplanten Abschnitte bleibt zu wenig Zeit." else
                    "Für die Aufgabe fehlen gleichmäßige Messwerte."
                runner.skip(run, reason)
                return emit(run, CueKind.TASK, "$reason Jetzt läufst du frei.")
            }
        }
        if (runner.current == null && !effort.active && !driftEpisode && !resumed) {
            if (plan.beltIntent == BeltIntent.FREE) {
                beltOffer = freeOffer(run, hr)
                val offer = beltOffer
                if (offer != null && announcedOffers == usedFreeOffers) {
                    announcedOffers++
                    return emit(run, CueKind.TASK, "Neue freiwillige Aufgabe. ${offer.mission.title}. Tippe auf die Aufgabe, wenn du drei Minuten mitmachen möchtest.")
                }
            }
            if (plan.beltIntent == BeltIntent.FOUNDATION && run.workout != Workout.BASELINE && !offerClosed && runner.attempts.size == 1 &&
                runner.attempts.single().state in listOf(MissionState.SUCCEEDED, MissionState.NOT_MET)) {
                val recent = stableBeltSection(run)
                val remaining = run.plannedSeconds?.minus(t)
                if (recent != null && (remaining == null || remaining >= 180)) {
                    val id = if (remaining != null && remaining <= 215) MissionId.M06
                        else if (runner.attempts.single().id == MissionId.M02 && plan.pulseTarget != null && hr != null) MissionId.M03
                        else MissionId.M02
                    beltOffer = BeltSpeed.roundedPace(recent.pace)?.let { BeltOffer(id, it) }
                } else beltOffer = null
            }
            belt.learn(snapshot(run))
        } else beltOffer = null
        if (run.workout == Workout.LONG && !planDurationSaid && run.plannedSeconds?.let { t >= it } == true && runner.current == null) {
            planDurationSaid = true
            return emit(run, CueKind.TASK, "Die vorgeschlagene Dauer ist erreicht. Du entscheidest, wann du fertig bist.")
        }
        if (run.meters < nextDistance) return null
        val milestone = floor(run.meters / profile.cueMeters) * profile.cueMeters
        nextDistance = milestone + profile.cueMeters
        val lead = if (plan.beltIntent == BeltIntent.FREE && !effort.active && !driftEpisode && !resumed &&
            runner.current == null && t - lastLead >= 150 && (hr == null || hr < profile.bounds[3])) {
            val field = benchmark ?: BeltBenchmark(run, history).also { benchmark = it }
            field.leadMeters(run)
        } else null
        val extra = if (lead == null) hr?.let { " Puls $it." }.orEmpty() else {
            lastLead = t
            if (lead == 0) " Genau so weit wie letztes Mal zur gleichen Zeit."
            else " Nach gleicher Laufzeit ${abs(lead)} Meter ${if (lead > 0) "weiter" else "weniger"} als letztes Mal."
        }
        return emit(run, CueKind.DISTANCE, "${Metrics.spokenKm(milestone)} Kilometer.$extra")
    }

    private fun canContinueRound(run: Run): Boolean {
        val last = runner.attempts.lastOrNull() ?: return false
        return run.mode == RunMode.OUTDOOR && run.workout == Workout.EASY && !plan.intense &&
            run.readiness == Readiness.READY.name && runner.attempts.size < 3 && last.id != MissionId.M06 &&
            (last.state == MissionState.SUCCEEDED || last.state == MissionState.NOT_MET)
    }

    private fun startMission(run: Run, hr: Int?, match: RouteMatch?): String? {
        val previous = runner.attempts.lastOrNull()
        val freeRound = run.mode == RunMode.OUTDOOR && run.workout == Workout.EASY
        if (previous != null) {
            if (plan.intense || run.mode == RunMode.TREADMILL) return null
            if (freeRound) {
                if (!canContinueRound(run) || run.activeSeconds - (previous.endedAt ?: return null) < 120 ||
                    run.activeSeconds < effort.settlingUntil || hr != null && hr > (plan.pulseTarget?.high ?: profile.bounds[3])) return null
            } else if (runner.attempts.size >= 2 || match == null) return null
        }
        val t = run.activeSeconds
        val recent = CoachingEvidence.time(run, t - 122, t - 2) ?: return null
        if (recent.pace !in 180.0..1200.0) return null
        val stable = CoachingEvidence.bandFraction(run, recent.from, recent.until) { abs(it.pace - recent.pace) <= 30 }
        if (stable < .8) return null
        val secondsLeft = match?.let { it.remaining * recent.pace / 1000 }
        val budget = plan.seconds?.minus(t)?.let { if (secondsLeft == null) it else minOf(it, secondsLeft) } ?: secondsLeft
        if (previous != null) {
            if (secondsLeft != null && secondsLeft in 181.0..215.0) {
                if (run.workout == Workout.LONG && run.plannedSeconds?.let { t + secondsLeft < it } == true) return null
                if (previous.endedAt?.let { t - it < 45 } == true) return null
                return runner.start(MissionId.M06, run, minOf(recent.pace, plan.quietPace?.toDouble() ?: recent.pace), recent.hr)
            }
            if (!freeRound || secondsLeft != null && secondsLeft < 360) return null
            val used = runner.attempts.map { it.id }
            val next = when {
                MissionId.M03 !in used && plan.pulseTarget != null && hr != null && recent.hr != null -> MissionId.M03
                MissionId.M02 !in used -> MissionId.M02
                MissionId.M04 !in used && hr != null && recent.hr != null -> MissionId.M04
                else -> return null
            }
            val pace = if (next == MissionId.M04) (recent.pace + 25).coerceAtMost(1200.0) else recent.pace
            return runner.start(next, run, pace, recent.hr)
        }
        val preferred = plan.missions.first()
        if (preferred.intense) {
            if (hr == null || hr >= profile.bounds[4]) return null
            val length = preferred.phases(plan.extraRepetitions).sumOf { it.seconds }
            if (budget == null || budget < length + 300) {
                exhausted = true
                return "Für die geplante Tempoaufgabe bleibt zu wenig Zeit. Wir halten die Runde ruhig."
            }
            return runner.start(preferred, run, recent.pace, recent.hr)
        }
        var id = preferred
        if (id == MissionId.M05 && (match == null || match.remaining < 800 ||
                !Metrics.sameReadiness(run, match.reference) || match.reference.hasTempoWork())) {
            if (t < 660 && run.mode == RunMode.OUTDOOR) return null
            id = MissionId.M02
        }
        if (id == MissionId.M03 && (hr == null || recent.hr == null)) id = MissionId.M02
        if (id == MissionId.M01 && (budget == null && recent.pace > 480 || budget != null && budget < recent.pace + 180)) id = MissionId.M02
        if (budget != null && budget < id.duration(recent.pace.roundToInt()) + 180) return null
        val reference = if (id == MissionId.M05 && match != null)
            CoachingEvidence.distance(match.reference, match.progress, match.progress + 600)?.takeIf {
                it.hr != null && CoachingEvidence.quiet(match.reference, it.from, it.until)
            } else null
        if (id == MissionId.M05 && reference != null && match != null) {
            val nodes = routeNodes(match.reference.points)
            referenceWindow = (0..6).mapNotNull { part ->
                val meters = match.progress + part * 100
                nodes.minByOrNull { abs(it.meters - meters) }?.takeIf { abs(it.meters - meters) < 20 }?.point
            }
        }
        if (id == MissionId.M05 && (reference == null || referenceWindow.size != 7)) id = MissionId.M02
        val target = when (id) {
            MissionId.M04 -> (recent.pace + 25).coerceAtMost(1200.0)
            MissionId.M05 -> reference!!.pace
            else -> recent.pace
        }
        return runner.start(id, run, target, recent.hr)
    }

    private fun followsReference(run: Run, attempt: MissionAttempt): Boolean {
        if (referenceWindow.size != 7) return false
        val points = run.points.filter { it.elapsed >= attempt.startedAt!! - 3 }
        val nodes = routeNodes(points)
        return referenceWindow.withIndex().all { (part, reference) ->
            val node = nodes.minByOrNull { abs(it.meters - part * 100) }
            node != null && abs(node.meters - part * 100) <= 25 && Metrics.distance(node.point, reference) <= 35
        }
    }

    private fun drift(run: Run, hr: Int?): Pair<CueKind, String>? {
        val t = run.activeSeconds
        if (t < 480 || hr == null || plan.intense) return null
        val review = driftReviewAt
        if (review != null && t >= review) {
            driftReviewAt = null
            val dropped = hr <= (driftAtCue ?: hr) - 4
            if (dropped) driftEpisode = false
            return if (dropped) CueKind.RECOVERY to "Dein Puls ist gesunken. Halte den ruhigeren Rhythmus."
                else CueKind.EFFORT to if (plan.beltIntent != null) "Der Puls ist seit dem Hinweis noch nicht gesunken. Wenn die Belastung hoch bleibt, nimm Tempo heraus."
                    else "Der Puls ist noch nicht gesunken. Lass den restlichen Lauf ruhig ausklingen."
        }
        if (driftEpisode && hr <= (driftAtCue ?: hr) - 4) {
            driftEpisode = false
            return CueKind.RECOVERY to "Dein Puls ist inzwischen gesunken. Halte den ruhigeren Rhythmus."
        }
        if (t < slowDriftCheck || driftEpisode) return null
        slowDriftCheck = t + 10
        val current = CoachingEvidence.time(run, t - 182, t - 2)
        val older = CoachingEvidence.time(run, t - 362, t - 182)
        val previousHr = older?.hr
        val currentHr = current?.hr
        val rising = previousHr != null && currentHr != null && currentHr - previousHr >= 8 &&
            CoachingEvidence.comparableEffort(current, older) &&
            (run.mode != RunMode.TREADMILL || current.stableGrade != null && older.stableGrade != null &&
                abs(current.stableGrade - older.stableGrade) <= .25) && current.effortPace >= older.effortPace / 1.03
        if (!rising) { slowDriftSince = null; return null }
        if (slowDriftSince == null) slowDriftSince = t
        if (t - slowDriftSince!! < 60) return null
        slowDriftSince = null
        driftEpisode = true
        driftReviewAt = t + 120
        driftAtCue = hr
        return CueKind.EFFORT to "Dein Puls steigt seit ein paar Minuten bei ähnlichem oder ruhigerem Tempo. Nimm etwas Tempo heraus. Ich prüfe in zwei Minuten erneut."
    }
}
