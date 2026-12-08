package de.laufklar.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreadmillExportTest {
    // Synthetic exports reproduce the speed and incline conditions of a reported comparison.
    private fun loadRun(name: String): Run {
        val path = "/treadmill/$name.json"
        val stream = requireNotNull(javaClass.getResourceAsStream(path)) { "Missing test recording $path" }
        return stream.bufferedReader(Charsets.UTF_8).use { Codec.run(JSONObject(it.readText())) }
    }

    private val previousRun = loadRun("legacy-no-incline")
    private val currentRun = loadRun("recorded-incline")

    @Test fun matchingBeltSpeedHasUsablePulseButOnlyOneRecordedIncline() {
        val previous = requireNotNull(CoachingEvidence.time(previousRun, 960.0, 1050.0))
        val current = requireNotNull(CoachingEvidence.time(currentRun, 960.0, 1050.0))

        for (window in listOf(previous, current)) {
            assertEquals(7.5, 3600.0 / window.pace, 0.001)
            assertEquals(1.0, window.coverage, 0.001)
        }
        assertEquals(128.0, requireNotNull(previous.hr), 0.01)
        assertEquals(132.0, requireNotNull(current.hr), 0.01)
        assertNull(previous.stableGrade)
        assertEquals(0.0, requireNotNull(current.stableGrade), 0.001)
    }

    @Test fun finishingAFreeRunAutomaticallyFindsTheCommonShortWindow() {
        val plan = WorkoutPlanning(Profile(), listOf(previousRun), RunMode.TREADMILL, Readiness.READY,
            currentRun.started, BeltIntent.FREE)
        val session = requireNotNull(plan.confirmStart(Workout.EASY, null, false, null))
        assertTrue(session.missions.single() in listOf(MissionId.M02, MissionId.M04))
        assertNull(plan.confirmStart(Workout.LONG, null, false, null))
        assertNull(plan.confirmStart(Workout.BASELINE, null, false, null))
        val freeRun = currentRun.copy(sessionPlan = session, missionAttempts = emptyList(), summary = null)
        val summary = requireNotNull(RunCompletion.complete(freeRun, listOf(previousRun), wantsAudio = false).run.summary)
        val match = requireNotNull(summary.beltComparison)
        val pair = match.pairs.single()
        assertEquals(BeltMatch.SHORT, match.kind)
        assertEquals(BeltComparisonReason.GRADE, summary.beltReason)
        assertNull(match.index)
        assertEquals(960.0, pair.current.section.from, 0.001)
        assertEquals(1050.0, pair.previous.section.until, 0.001)
        assertEquals(75, pair.current.speedTenths)
        assertEquals(4, match.delta)
        assertEquals(summary, CoachingCodec.summary(CoachingCodec.summary(summary)))
        assertTrue(summary.audio.contains("7,5 Kilometer pro Stunde"))
        assertTrue(summary.audio.contains("waren es 2"))
    }

    @Test fun legacyRunSuppliesTheProvisionalPulseRangeStoredInTheNextRun() {
        val learning = LearningEvaluator.evaluate(listOf(previousRun), RunMode.TREADMILL, currentRun.started)
        val recorded = requireNotNull(currentRun.sessionPlan)
        assertEquals(listOf(previousRun.id), learning.runIds)
        assertEquals(PulseTarget(108, 124, TargetSource.OBSERVED_EASY), learning.target)
        assertEquals(learning.runIds, recorded.learning.runIds)
        assertEquals(learning.target, recorded.pulseTarget)
        assertEquals(TargetSource.AGE_ESTIMATE, recorded.source)
    }

    @Test fun summaryKeepsPreviousRunFactsIncludingCorrectedDistance() {
        val summary = SummaryBuilder.build(currentRun, listOf(previousRun))
        val previous = requireNotNull(summary.lastRound)
        assertEquals(previousRun.id, previous.id)
        assertEquals(2000.0, previous.distance, 0.001)
        assertEquals(1080.0, previous.active, 0.001)
        assertEquals(currentRun.meters, summary.distance, 0.001)
        assertEquals(1140.0, summary.activeSeconds, 0.001)
    }
}
