package de.laufklar.app

import org.junit.Assert.*
import org.junit.Test

class TreadmillCoachingTest {
    private val profile = Profile()
    private val start = 1_800_000_000_000L

    private fun trace(started: Long = start, hr: Int = 119, grade: Double? = 0.0, pace: Double = 390.0): Run {
        val motion = (0..800).map { second ->
            Motion(started + second * 1000L, second.toDouble(), second * 1000 / pace, 1000 / pace, grade)
        }
        return Run(started = started, ended = started + 800_000, mode = RunMode.TREADMILL, workout = Workout.EASY,
            activeSeconds = 800.0, meters = motion.last().meters, zoneBounds = profile.bounds, motion = motion,
            pulses = motion.map { Pulse(it.time, it.elapsed, hr) })
    }

    private fun at(full: Run, seconds: Int) = full.copy(ended = null, activeSeconds = seconds.toDouble(),
        meters = full.motion[seconds].meters, motion = full.motion.take(seconds + 1), pulses = full.pulses.take(seconds + 1))

    private fun coach(history: List<Run> = emptyList(), p: Profile = profile) = SessionCoach(
        MissionPlanner.create(p, history, RunMode.TREADMILL, Readiness.READY, Workout.EASY, null, false, start), history, p)

    @Test fun anExistingRunWithLegacyRatingsSuppliesTheRangeAtTheNextStart() {
        val saved = trace(start - AdaptiveTrainer.DAY, hr = 116, grade = null, pace = 554.0)
        val previous = Codec.run(Codec.run(saved).put("rpe", 6).put("missionFeedback", "TOO_HARD"))
        assertEquals(saved, previous)
        assertFalse(Codec.run(previous).has("rpe"))
        assertFalse(Codec.run(previous).has("missionFeedback"))

        val plan = WorkoutPlanning(profile, listOf(previous), RunMode.TREADMILL, Readiness.READY, start)
            .confirmStart(Workout.EASY, null, false, null)!!
        assertEquals(listOf(previous.id), plan.learning.runIds)
        assertEquals(PulseTarget(108, 124, TargetSource.OBSERVED_EASY), plan.pulseTarget)
        val cue = SessionCoach(plan, listOf(previous), profile).update(at(trace(), 0), start)!!
        assertTrue(cue.text.contains("108 bis 124 Schlägen"))
        assertFalse(cue.text.contains("erste"))
    }

    @Test fun anotherConsistentRunRefinesTheProvisionalRange() {
        val previous = trace(start - AdaptiveTrainer.DAY, hr = 135, grade = null)
        val learning = LearningEvaluator.evaluate(listOf(previous), RunMode.TREADMILL, start)
        assertEquals(PulseTarget(127, 143, TargetSource.OBSERVED_EASY), learning.target)
        val next = trace(start, hr = 139, grade = 2.0)
        val updated = LearningEvaluator.evaluate(listOf(next, previous), RunMode.TREADMILL, start + 800_000)
        assertEquals(PulseTarget(132, 142, TargetSource.OBSERVED_EASY), updated.target)
        assertNull(LearningEvaluator.evaluate(listOf(previous.copy(pulses = emptyList())), RunMode.TREADMILL, start).target)
    }

    @Test fun timeBasedAudioArrivesDespiteFrequentDistanceCuesAndPublishesLiveRange() {
        val full = trace()
        val coach = coach(p = profile.copy(cueMeters = 100))
        val cues = (0..550).mapNotNull { t -> coach.update(at(full, t), start + t * 1000L) }
        assertTrue(cues.first().text.contains("drei gleichmäßige Minuten"))
        assertTrue(cues.any { it.elapsed < 200 && it.kind == CueKind.GUIDANCE && it.text.contains("Grundlagenausdauer") })
        assertTrue(cues.any { it.elapsed == 240.0 && it.text.contains("Hälfte des Aufwärmens") })
        assertTrue(cues.any { it.elapsed == 480.0 && it.text.contains("Aufwärmen geschafft") })
        assertEquals(PulseTarget(111, 127, TargetSource.OBSERVED_EASY), coach.snapshot(at(full, 550)).sessionPlan?.pulseTarget)
    }

    @Test fun skippingAnOfferedOrActiveMissionStopsItAndFreeGuidanceContinues() {
        val full = trace()
        for (skipAt in listOf(30, 600)) {
            val coach = coach()
            (0..skipAt).forEach { t -> coach.update(at(full, t), start + t * 1000L) }
            val skipped = at(full, skipAt)
            val before = coach.snapshot(skipped).missionAttempts.single()
            assertEquals(if (skipAt == 30) MissionState.OFFERED else MissionState.ACTIVE, before.state)
            assertEquals(CueKind.SKIP, coach.skip(skipped)?.kind)
            assertNull(coach.skip(skipped))
            val cues = (skipAt + 1..800).mapNotNull { t -> coach.update(at(full, t), start + t * 1000L) }
            assertTrue(cues.any { it.kind == CueKind.GUIDANCE })
            assertEquals(MissionState.ABORTED, coach.snapshot(full).missionAttempts.single().state)
        }
    }

    @Test fun fasterCueNeedsFreshSteadyPulseAndEasyReadiness() {
        val full = trace(hr = 100)
        val plan = MissionPlanner.create(profile, emptyList(), RunMode.TREADMILL, Readiness.READY,
            Workout.EASY, null, false, start)
        fun cue(run: Run) = TreadmillGuidance(plan, profile).cue(run, Metrics.freshHr(run.pulses, start + 700_000),
            lastInfo = 0.0, canIncrease = true)?.text.orEmpty()
        val run = at(full, 700)
        assertTrue(cue(run).contains("Schritt schneller"))
        assertFalse(cue(run.copy(pulses = emptyList())).contains("Schritt schneller"))
        assertFalse(cue(run.copy(readiness = Readiness.TIRED.name)).contains("Schritt schneller"))
        assertTrue(cue(at(trace(hr = 150, grade = 4.0), 700)).contains("Steigung oder Tempo heraus"))
    }

    @Test fun queuedSpeedUpCueExpiresWhenPulseRisesEvenIfItStaysFresh() {
        val run = at(trace(hr = 100), 700)
        val plan = MissionPlanner.create(profile, emptyList(), RunMode.TREADMILL, Readiness.READY,
            Workout.EASY, null, false, start)
        val cue = TreadmillGuidance(plan, profile).cue(run, 100, lastInfo = 0.0, canIncrease = true)!!
        assertNotNull(cue.speedUpBelow)
        val event = CoachEvent(run.activeSeconds, CueKind.GUIDANCE, cue.text, cue.speedUpBelow)
        var state = LiveSpeechState(run, false, false, false, 9.0, 0.0, 100, true)
        var now = 700_000L
        val scheduler = LiveAudioScheduler(now = { now }, state = { state })
        scheduler.coach(event, null)
        val waitingForFocus = scheduler.next()!!
        assertEquals(cue.text, waitingForFocus.text)
        scheduler.retry(waitingForFocus)
        now += 1_000
        state = state.copy(pulse = cue.speedUpBelow!! + 1)
        assertNull(scheduler.next())
        assertEquals(event, Codec.run(Codec.run(run.copy(coachEvents = listOf(event)))).coachEvents.single())
    }

    @Test fun treadmillPreviewIgnoresTheOutdoorStridesSetting() {
        val history = listOf(4, 8, 12).map { trace(start - it * AdaptiveTrainer.DAY) }
        val planning = WorkoutPlanning(profile.copy(intensityReady = true), history,
            RunMode.TREADMILL, Readiness.READY, start)
        val preview = planning.preview(Workout.INTERVALS, 23, openPath = true)
        assertEquals(listOf(MissionId.M07), preview.missions)
        assertEquals(preview, planning.confirmStart(Workout.INTERVALS, 23, false, preview.tempoConfirmation))
    }

    @Test fun gradeWeightsEffortAndComparisonRequiresRecordedMatchingGrades() {
        val flat = trace()
        val hill = trace(grade = 4.0)
        val section = CoachingEvidence.time(hill, 480.0, 660.0)!!
        assertEquals(390.0, section.pace, .001)
        assertEquals(325.0, section.effortPace, .001)
        val previous = trace(start - AdaptiveTrainer.DAY, hr = 123, grade = 4.0)
        val comparison = ComparisonEngine.evaluate(hill, listOf(previous)).result!!
        assertEquals(ComparisonKind.LOWER_PULSE_AT_SIMILAR_PACE, comparison.kind)
        assertNull(ComparisonEngine.evaluate(flat, listOf(previous)).result)
        assertNull(ComparisonEngine.latestCompleted(listOf(previous, flat)).result)
        assertEquals(previous.id, ComparisonEngine.latestCompleted(listOf(previous, hill)).result?.referenceId)
        assertNull(ComparisonEngine.evaluate(trace(grade = null), listOf(previous)).result)
        assertEquals(hill, Codec.run(Codec.run(hill)))
        assertEquals(comparison, CoachingCodec.comparison(CoachingCodec.comparison(comparison)))
    }

    @Test fun freeRunOffersTwoEasyTasksWithoutPlanningAnEndOrRequiringPulse() {
        val full = trace(hr = 135)
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FREE)
            .confirmStart(Workout.EASY, null, false, null)!!
        assertEquals(300, plan.warmup)
        assertNull(plan.seconds)
        val first = plan.missions.single()
        assertTrue(first in listOf(MissionId.M02, MissionId.M04))
        val coach = SessionCoach(plan, emptyList(), profile)
        val cues = (0..510).mapNotNull { t -> coach.update(at(full, t).copy(pulses = emptyList()), start + t * 1000L) }
        assertTrue(cues.any { it.kind == CueKind.DISTANCE })
        assertTrue(cues.none { it.kind == CueKind.EFFORT || it.text.contains("Pace") })
        val run = at(full, 510).copy(pulses = emptyList())
        val snapshot = coach.snapshot(run)
        assertEquals(300.0, snapshot.missionAttempts.single().startedAt!!, .001)
        val offer = requireNotNull(snapshot.beltOffer)
        assertNotEquals(first, offer.mission)
        assertNotNull(coach.startBeltOffer(run, start + 510_000, offer))
        assertEquals(510.0, coach.snapshot(run).missionAttempts.last().startedAt!!, .001)
    }

    @Test fun easySpeedUsesTheLatestMatchingRunAndSkipsMismatchedInclineOrPulse() {
        val target = PulseTarget(113, 123, TargetSource.OBSERVED_EASY)
        val previous = trace(start - 4 * AdaptiveTrainer.DAY, pace = 450.0)
        val matching = trace(start - 3 * AdaptiveTrainer.DAY, pace = 400.0)
        val otherPulse = trace(start - 2 * AdaptiveTrainer.DAY, hr = 138, pace = 350.0)
        val otherGrade = trace(start - AdaptiveTrainer.DAY, grade = 2.0, pace = 360.0)
        val current = trace()
        val history = listOf(previous, otherGrade, otherPulse, matching, current)
        assertEquals(90, lastEasyBeltSpeed(history, start, target, 0.0))
        assertEquals(100, lastEasyBeltSpeed(history, start, target, 2.0))
        assertNull(lastEasyBeltSpeed(history, start, target, 5.0))
        assertNull(lastEasyBeltSpeed(listOf(matching.copy(pulses = emptyList())), start, target, 0.0))
    }

    @Test fun zoneThreeCanFitAnObservedRangeAndOtherwiseCallsForAPaceReduction() {
        val target = PulseTarget(125, 139, TargetSource.OBSERVED_EASY)
        assertTrue(zonePurpose(3).contains("Ausdauer"))
        assertTrue(beltEasyAction(135, target, 3, 0.0).contains("Halte dein Tempo"))
        assertTrue(beltEasyAction(143, target, 3, 0.0).contains("langsamer"))
        assertTrue(beltEasyAction(143, target, 3, 2.0).contains("Steigung"))
        assertFalse(beltEasyAction(118, target, 2, 0.0).contains("schneller"))
    }

    @Test fun boundedTaskEndsAndSecondTaskRequiresAnExplicitStart() {
        val full = trace()
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FOUNDATION)
            .preview(Workout.EASY, null, false).copy(missions = listOf(MissionId.M04))
        val coach = SessionCoach(plan, emptyList(), profile)
        val cues = (0..510).mapNotNull { t -> coach.update(at(full, t), start + t * 1000L) }
        val run = at(full, 510)
        val state = coach.snapshot(run)
        val first = state.missionAttempts.single()
        assertEquals(300.0, first.startedAt!!, .001)
        assertEquals(480.0, first.endedAt!!, .001)
        assertEquals(MissionState.NOT_MET, first.state)
        assertTrue(cues.any { it.elapsed == 480.0 && it.text.contains("Jetzt läufst du frei.") })
        val offer = requireNotNull(state.beltOffer)
        assertEquals(MissionId.M02, offer.mission)
        assertNotNull(coach.startBeltOffer(run, start + 510_000, offer))
        assertNull(coach.startBeltOffer(run, start + 510_000, offer))
        assertEquals(510.0, coach.snapshot(run).missionAttempts.last().startedAt!!, .001)
    }

    @Test fun missingMovementEndsTheStartWaitAndDoesNotMakeAnOffer() {
        val full = trace().copy(motion = emptyList())
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FOUNDATION)
            .preview(Workout.EASY, null, false)
        val coach = SessionCoach(plan, emptyList(), profile)
        val cues = (0..430).mapNotNull { t ->
            val run = full.copy(ended = null, activeSeconds = t.toDouble(), meters = 0.0, pulses = full.pulses.take(t + 1))
            coach.update(run, start + t * 1000L)
        }
        assertTrue(cues.any { it.elapsed == 420.0 && it.text.contains("Messwerte") })
        assertEquals(MissionState.ABORTED, coach.snapshot(full).missionAttempts.single().state)
        assertNull(coach.snapshot(full).beltOffer)
    }

    @Test fun efficiencyPrefersExactLoadBeyondTwelveNewerRuns() {
        val current = trace(hr = 116, pace = 600.0)
        val exact = trace(start - 20 * AdaptiveTrainer.DAY, hr = 120, pace = 600.0)
        val newer = (1..13).map { days -> trace(start - days * AdaptiveTrainer.DAY, hr = 120, pace = 3600.0 / 6.2) }
        val summary = SummaryBuilder.build(current, newer + exact)
        val match = requireNotNull(summary.beltComparison)
        assertEquals(newer.first().id, summary.lastRound?.id)
        assertEquals(exact.id, match.referenceId)
        assertEquals(103, match.index)
        assertEquals(-4, match.delta)
        assertEquals(BeltMatch.SIMILAR, SummaryBuilder.build(current, newer).beltComparison?.kind)
        assertNull(SummaryBuilder.build(current, newer).beltComparison?.index)
        assertEquals(58, BeltSpeed.target(625.0))
        assertEquals(56, BeltSpeed.target(645.0))
    }

    @Test fun outdoorGradeUsesSmoothedElevationAndRejectsNoisyOrInterruptedTraces() {
        val points = (0..59).map { t ->
            TrackPoint(t * 1000L, t.toDouble(), 50 + (t * 2.0) / 111194.93, 10.0, 4.0, 0,
                80 + t * .10, 2.0)
        }
        val last = points.last()
        assertEquals(5.0, Grade.outdoor(points.dropLast(1), last)!!, .1)
        assertNull(Grade.outdoor(points.dropLast(1), last.copy(verticalAccuracy = 12.0)))
        assertNull(Grade.outdoor(points.dropLast(1), last.copy(segment = 1)))
        assertNull(Grade.outdoor(points.dropLast(1), last.copy(altitude = null)))
        assertEquals(last, Codec.run(Codec.run(trace().copy(points = listOf(last)))).points.single())
    }
}
