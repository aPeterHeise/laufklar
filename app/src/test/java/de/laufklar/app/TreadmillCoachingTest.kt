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

    @Test fun freeRunHasFiveMinuteWarmupAndDistanceAnnouncementsWithoutPace() {
        val full = trace(hr = 135)
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FREE)
            .confirmStart(Workout.EASY, null, false, null)!!
        assertEquals(300, plan.warmup)
        assertTrue(plan.missions.isEmpty())
        val coach = SessionCoach(plan.copy(pulseTarget = PulseTarget(108, 124, TargetSource.OBSERVED_EASY)), emptyList(), profile)
        val cues = (0..800).mapNotNull { t -> coach.update(at(full, t), start + t * 1000L) }
        assertTrue(cues.any { it.kind == CueKind.DISTANCE && it.text.contains("Puls 135") })
        assertEquals(1, cues.count { it.kind == CueKind.TASK && it.text.contains("freiwillig") })
        assertFalse(cues.first().text.contains("Richtwert"))
        assertTrue(coach.finish(full).missionAttempts.isEmpty())
    }

    @Test fun freeRunLearnsSilentlyAndExplainsSustainedZoneFiveSeparately() {
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FREE)
            .preview(Workout.EASY, null, false)
        val full = trace()
        val coach = SessionCoach(plan, emptyList(), profile)
        val cues = (0..400).mapNotNull { t -> coach.update(at(full, t), start + t * 1000L) }
        assertNotNull(coach.snapshot(at(full, 400)).sessionPlan?.pulseTarget)
        assertEquals(1, cues.count { it.kind == CueKind.TASK && it.text.contains("freiwillig") })

        val high = trace(hr = profile.bounds[4])
        val monitor = SessionCoach(plan, emptyList(), profile)
        val warnings = (0..40).mapNotNull { t -> monitor.update(at(high, t), start + t * 1000L) }
            .filter { it.kind == CueKind.EFFORT }
        assertTrue(warnings.single().text.contains("seit 30 Sekunden in Zone 5"))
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

    @Test fun liveRankRequiresTenMinutesAndOneKilometreAndRewardsPaceWithoutLosingDistance() {
        val fast = trace(pace = 360.0)
        val slow = trace(start - AdaptiveTrainer.DAY, pace = 450.0)
        val longer = trace(start - 2 * AdaptiveTrainer.DAY, pace = 305.0)
        val past = listOf(slow, longer, slow, fast, slow.copy(id = "out", mode = RunMode.OUTDOOR))
        val field = BeltBenchmark(fast, past)
        assertNull(field.compare(at(fast, 300)).rank)
        assertNull(field.compare(at(fast, 600).copy(correctedMeters = 999.0)).rank)
        val standing = field.compare(fast)
        assertEquals(2, standing.rank)
        assertEquals(3, standing.total)
        assertEquals(222, standing.points)
        assertEquals(159, standing.previousPoints)
        assertEquals(100, field.leadMeters(at(fast, 180)))
    }

    @Test fun liveGoalsCountDownToTheNextTwoDistinctScoresAndRespectSharedRanks() {
        val full = trace(pace = 360.0)
        val live = at(full, 720)
        val past = listOf(210, 230, 220, 210, 200).mapIndexed { index, score ->
            trace(start - (index + 1) * AdaptiveTrainer.DAY)
                .copy(correctedMeters = score * 10.0, activeSeconds = score * 3.6)
        }
        val field = BeltBenchmark(live, past)
        val today = field.compare(live, 10.0)
        assertEquals(5, today.rank)
        assertEquals(listOf(BeltGoal(3, 210, 95), BeltGoal(2, 220, 195)), today.goals)
        assertEquals(45, field.compare(at(full, 738), 10.0).goals.first().meters)
        val tied = field.compare(at(full, 756), 10.0)
        assertEquals(3, tied.rank)
        assertEquals(listOf(2, 1), tied.goals.map { it.rank })
        assertEquals(1, field.compare(at(full, 792), 10.0).goals.single().rank)
        assertTrue(field.compare(live.copy(meters = 2300.0, activeSeconds = 828.0), 10.0).goals.isEmpty())
        assertTrue(field.compare(at(full, 599), 10.0).goals.isEmpty())
        assertTrue(field.compare(full, 10.0).goals.isEmpty())
        assertTrue(BeltBenchmark(live, emptyList()).compare(live, 10.0).goals.isEmpty())
    }

    @Test fun projectedMetersUseTheNewBeltSpeedAndTheWholeRunsAverage() {
        val live = at(trace(pace = 360.0), 720)
        val field = BeltBenchmark(live, listOf(trace(start - AdaptiveTrainer.DAY, pace = 360.0)))
        for (speed in listOf(0.0, Double.NaN)) assertNull(field.compare(live, speed).goals.single().meters)
        for (speed in listOf(3.0, 7.5, 10.0, 14.0, 25.0)) {
            val meters = requireNotNull(field.compare(live, speed).goals.single().meters)
            fun projectedRank(extra: Int) = field.compare(live.copy(meters = live.distance + extra,
                activeSeconds = live.activeSeconds + extra * 3.6 / speed)).rank
            assertEquals(2, projectedRank(meters - 1))
            assertEquals(1, projectedRank(meters))
        }
    }

    @Test fun efficiencyWeightsTimeNotSampleCountAndRejectsLargeGaps() {
        val full = trace(pace = 400.0).copy(correctedMeters = 2000.0)
        val sparse = full.pulses.filter { it.elapsed < 400 || it.elapsed % 5 == 0.0 }
            .map { it.copy(bpm = if (it.elapsed < 400) 120 else 180) }
        // 800 + 1200 beats over 2000 metres
        assertEquals(100, full.copy(pulses = sparse).metersPerHundredBeats())
        assertNull(full.copy(pulses = sparse.take(300)).metersPerHundredBeats())
        assertNull(full.copy(pulses = emptyList()).metersPerHundredBeats())
    }

    @Test fun freeRunOffersTwoOptionalTasksAndSpeaksTheLeadAtEqualTime() {
        val full = trace(pace = 360.0)
        val past = listOf(trace(start - AdaptiveTrainer.DAY, pace = 450.0))
        val plan = WorkoutPlanning(profile, past, RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FREE)
            .preview(Workout.EASY, null, false).copy(pulseTarget = null)
        val coach = SessionCoach(plan, past, profile)
        fun tick(t: Int) = coach.update(at(full, t), start + t * 1000L)
        val firstCues = (0..300).mapNotNull(::tick)
        assertTrue(firstCues.any { it.text.contains("100 Meter weiter") })
        val run = at(full, 300)
        val offer = requireNotNull(coach.snapshot(run).beltOffer)
        assertEquals(MissionId.M02, offer.mission)
        assertTrue(coach.snapshot(run).missionAttempts.isEmpty())
        assertNotNull(coach.startBeltOffer(run, start + 300_000, offer))
        (301..610).forEach { tick(it) }
        val followUp = coach.snapshot(at(full, 610))
        assertEquals(MissionState.SUCCEEDED, followUp.missionAttempts.single().state)
        assertNotEquals(offer.mission, requireNotNull(followUp.beltOffer).mission)
        coach.skip(followUp)
        (611..800).forEach { tick(it) }
        assertNull(coach.snapshot(full).beltOffer)
    }

    @Test fun decliningTheFirstFreeTaskLeavesOneDifferentOfferAfterTwoActiveMinutes() {
        val full = trace()
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, start, BeltIntent.FREE)
            .preview(Workout.EASY, null, false).copy(pulseTarget = PulseTarget(110, 125, TargetSource.OBSERVED_EASY))
        for (withPulse in listOf(false, true)) {
            val coach = SessionCoach(plan, emptyList(), profile)
            fun run(t: Int) = at(full, t).let { if (withPulse) it else it.copy(pulses = emptyList()) }
            fun tick(t: Int) = coach.update(run(t), start + t * 1000L)
            (0..300).forEach { tick(it) }
            val first = requireNotNull(coach.snapshot(run(300)).beltOffer)
            assertEquals(MissionId.M02, first.mission)
            assertEquals(CueKind.SKIP, coach.skip(run(300))?.kind)
            assertNull(coach.snapshot(run(300)).beltOffer)
            assertNull(coach.skip(run(300)))
            (301..419).forEach { tick(it) }
            assertNull(coach.snapshot(run(419)).beltOffer)
            assertEquals(CueKind.TASK, tick(420)?.kind)
            val second = requireNotNull(coach.snapshot(run(420)).beltOffer)
            assertEquals(if (withPulse) MissionId.M03 else MissionId.M04, second.mission)
            assertTrue(coach.snapshot(run(420)).missionAttempts.isEmpty())
            assertNull(coach.startBeltOffer(run(420), start + 420_000, first))
            if (withPulse) assertNotNull(coach.startBeltOffer(run(420), start + 420_000, second))
            else assertEquals(CueKind.SKIP, coach.skip(run(420))?.kind)
            (421..800).forEach { tick(it) }
            val result = coach.snapshot(run(800))
            assertNull(result.beltOffer)
            assertEquals(if (withPulse) 1 else 0, result.missionAttempts.size)
            assertEquals(2, result.coachEvents.count { it.text.startsWith("Neue freiwillige Aufgabe") })
        }
    }

    @Test fun goodbyeComparesPointsAndLimitsTempoReminderToLongRunsWithoutDates() {
        val past = listOf(trace(start - AdaptiveTrainer.DAY, pace = 450.0))
        val full = trace(pace = 360.0)
        fun summary(run: Run) = SummaryBuilder.build(run, past, profile.copy(intensityReady = true))
        val result = summary(full)
        assertTrue(result.audio.contains("63 Punkte mehr als beim letzten Laufbandlauf"))
        assertFalse(result.audio.contains("Minuten"))
        assertFalse(result.audio.contains("48 Stunden"))
        assertFalse(result.next.contains("48 Stunden"))
        val shortRun = summary(at(full, 120).copy(ended = start + 120_000))
        assertFalse(shortRun.audio.contains("48 Stunden"))
        assertFalse(shortRun.audio.contains("Punkte weniger"))
        assertFalse(summary(full.copy(activeSeconds = 1799.0)).audio.contains("48 Stunden"))
        val longRun = summary(full.copy(activeSeconds = 1800.0, ended = start + 1_800_000))
        assertTrue(longRun.audio.contains("48 Stunden"))
        assertTrue(longRun.audio.contains("Tempoeinheit"))
        assertFalse(longRun.audio.contains("Uhr"))
        assertFalse(longRun.audio.contains("Frühestens"))
    }
}
