package de.laufklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveRunTransitionsTest {
    private val transitions = ActiveRunTransitions()
    private val snapshot get() = transitions.snapshot

    @Test fun manualPausePreservesTheStartOfAnAutomaticPause() {
        start()
        assertEquals(PauseChange.PAUSED, transitions.pause(automatic = true, now = { 2_000 }) {})
        assertEquals(RunControl.RESUME, snapshot.control)
        assertTrue(snapshot.autoPaused)

        assertEquals(PauseChange.KEPT_PAUSE, transitions.pause(automatic = false, now = { error("Already paused") }) {})
        assertFalse(snapshot.autoPaused)
        assertFalse(transitions.resume(automatic = true, now = 4_000))
        assertTrue(transitions.resume(automatic = false, now = 5_000))
        assertEquals(listOf(PauseSpan(2_000, 5_000)), snapshot.run!!.pauses)
        assertEquals(RunControl.PAUSE, snapshot.control)
    }

    @Test fun closingReviewResumesRecordingAndCountsOnlyOnePause() {
        start()
        assertEquals(PauseChange.PAUSED, transitions.review(now = { 2_000 }) {
            transitions.updateRun(snapshot.run!!.copy(meters = 30.0))
        })
        assertEquals(RunControl.OPEN_REVIEW, snapshot.control)
        assertFalse(snapshot.canEditBelt)
        assertEquals(30.0, snapshot.run!!.meters, 0.0)
        assertNull(transitions.review(now = { error("Already reviewing") }) {})
        assertFalse(transitions.resume(automatic = false, now = 3_000))

        assertEquals(ReviewCancellation.RESUMED, transitions.cancelReview(5_000))
        assertEquals(listOf(PauseSpan(2_000, 5_000)), snapshot.run!!.pauses)
        assertTrue(snapshot.canEditBelt)
    }

    @Test fun closingReviewRestoresTheOriginalPause() {
        start()
        transitions.pause(automatic = true, now = { 2_000 }) {}
        assertEquals(PauseChange.KEPT_PAUSE, transitions.review(now = { 3_000 }) { error("Already paused") })
        assertFalse(snapshot.autoPaused)
        assertEquals(3_000L, snapshot.checkpointCutoff)

        assertEquals(ReviewCancellation.RESTORED_PAUSE, transitions.cancelReview(4_000))
        assertEquals(RunPhase.Paused(2_000, automatic = true), snapshot.phase)
        assertTrue(snapshot.run!!.pauses.isEmpty())
        assertTrue(transitions.resume(automatic = true, now = 5_000))
        assertEquals(listOf(PauseSpan(2_000, 5_000)), snapshot.run!!.pauses)
    }

    @Test fun finishUsesTheReviewCutoffAndControlsRemainLockedThroughCooldown() {
        start()
        transitions.pause(automatic = false, now = { 2_000 }) {}
        transitions.review(now = { 3_000 }) { error("Already paused") }
        val finished = requireNotNull(transitions.beginFinish(discard = false, now = { 5_000 }, settle = {}) { run, timing ->
            RunCompletion.finishRecording(run, timing.cutoff, timing.pausedSince, 5_000, 200.0, 130, 60, false)
        })
        assertEquals(3_000L, finished.ended)
        assertEquals(listOf(PauseSpan(2_000, 3_000)), finished.pauses)
        assertEquals(RunControl.OPEN_COMPLETION, snapshot.control)
        assertFalse(snapshot.canEditBelt)
        assertFalse(transitions.resume(automatic = false, now = 6_000))
        transitions.stopCooldown()
        transitions.startCooldown(60)
        assertFalse(snapshot.coolingDown!!.stopRequested)
        assertTrue(transitions.updateCooldown(59))
        assertNull(transitions.beginFinish(discard = true, now = { error("Already saving") }, settle = {}) { _, _ ->
            error("Already saving")
        })
        transitions.stopCooldown()
        assertTrue(snapshot.coolingDown!!.stopRequested)

        transitions.endCooldown(RunCompletion.endCooldown(finished, 7_000))
        assertTrue(snapshot.saving)
        assertEquals(CooldownState.INTERRUPTED, snapshot.run!!.cooldown!!.state)
        transitions.clear()
        assertEquals(RunControl.NONE, snapshot.control)
    }

    @Test fun failedDiscardKeepsItsIntentAndCutoffForRetry() {
        start()
        transitions.review(now = { 2_000 }) {}
        val unsaved = requireNotNull(transitions.beginFinish(discard = true, now = { 3_000 }, settle = {}) { run, _ -> run })
        transitions.failFinish(unsaved)
        assertEquals(RunPhase.SaveFailed(FinishTiming(2_000, 2_000), discard = true), snapshot.phase)
        assertEquals(RunControl.OPEN_COMPLETION, snapshot.control)

        transitions.beginFinish(discard = true, now = { error("Use the original cutoff") }, settle = {}) { run, timing ->
            assertEquals(2_000L, timing.cutoff)
            run
        }
        assertTrue(snapshot.saving)
    }

    private fun start() {
        transitions.start(Run(started = 1_000, mode = RunMode.TREADMILL, workout = Workout.EASY, zoneBounds = Profile().bounds))
        assertEquals(RunControl.PAUSE, snapshot.control)
    }
}
