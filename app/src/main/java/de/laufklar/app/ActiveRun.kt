package de.laufklar.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface RunPhase {
    data object Idle : RunPhase
    data object Recording : RunPhase
    data class Paused(val since: Long, val automatic: Boolean) : RunPhase
    data class Reviewing(val cutoff: Long, val pause: Paused, val priorPause: Paused?) : RunPhase
    data class Saving(val timing: FinishTiming, val discard: Boolean) : RunPhase
    data class CoolingDown(
        val timing: FinishTiming,
        val remaining: Int,
        val stopRequested: Boolean = false,
    ) : RunPhase
    data class SaveFailed(val timing: FinishTiming, val discard: Boolean) : RunPhase
}

internal data class FinishTiming(val cutoff: Long, val pausedSince: Long?)

internal enum class RunControl { PAUSE, RESUME, OPEN_REVIEW, OPEN_COMPLETION, NONE }
internal enum class PauseChange { PAUSED, KEPT_PAUSE }
internal enum class ReviewCancellation { RESUMED, RESTORED_PAUSE }

internal data class ActiveRunSnapshot(
    val run: Run? = null,
    val phase: RunPhase = RunPhase.Idle,
) {
    val recording get() = phase == RunPhase.Recording
    val paused get() = phase is RunPhase.Paused || reviewing
    val autoPaused get() = (phase as? RunPhase.Paused)?.automatic == true
    val reviewing get() = phase is RunPhase.Reviewing
    val saving get() = phase is RunPhase.Saving
    val coolingDown get() = phase as? RunPhase.CoolingDown
    val acceptsLocation get() = recording || phase is RunPhase.Paused
    val canEditBelt get() = acceptsLocation && run?.mode == RunMode.TREADMILL
    val checkpointCutoff get() = (phase as? RunPhase.Reviewing)?.cutoff
    val control: RunControl
        get() = when (phase) {
            RunPhase.Idle -> RunControl.NONE
            RunPhase.Recording -> RunControl.PAUSE
            is RunPhase.Paused -> RunControl.RESUME
            is RunPhase.Reviewing -> RunControl.OPEN_REVIEW
            is RunPhase.SaveFailed -> RunControl.OPEN_COMPLETION
            is RunPhase.Saving, is RunPhase.CoolingDown -> RunControl.OPEN_COMPLETION
        }
}

/** All transitions run on the recording thread. The published phase and run change together. */
internal class ActiveRunTransitions {
    private val current = MutableStateFlow(ActiveRunSnapshot())
    val state = current.asStateFlow()
    val snapshot get() = current.value

    fun start(run: Run) {
        check(snapshot.phase == RunPhase.Idle && run.ended == null)
        current.value = ActiveRunSnapshot(run, RunPhase.Recording)
    }

    fun updateRun(run: Run) {
        check(snapshot.run?.id == run.id)
        current.value = snapshot.copy(run = run)
    }

    fun pause(automatic: Boolean, now: () -> Long, settle: () -> Unit): PauseChange? =
        when (val phase = snapshot.phase) {
            RunPhase.Recording -> {
                settle()
                current.value = snapshot.copy(phase = RunPhase.Paused(now(), automatic))
                PauseChange.PAUSED
            }
            is RunPhase.Paused -> if (automatic) null else {
                current.value = snapshot.copy(phase = phase.copy(automatic = false))
                PauseChange.KEPT_PAUSE
            }
            else -> null
        }

    fun resume(automatic: Boolean, now: Long): Boolean {
        val pause = snapshot.phase as? RunPhase.Paused ?: return false
        if (automatic && !pause.automatic) return false
        resumeFrom(pause, now)
        return true
    }

    fun review(now: () -> Long, settle: () -> Unit): PauseChange? {
        val phase = snapshot.phase
        val priorPause = phase as? RunPhase.Paused
        val pause = when (phase) {
            RunPhase.Recording -> {
                settle()
                RunPhase.Paused(now(), automatic = false)
            }
            is RunPhase.Paused -> phase
            else -> return null
        }
        current.value = snapshot.copy(phase = RunPhase.Reviewing(now(), pause, priorPause))
        return if (priorPause == null) PauseChange.PAUSED else PauseChange.KEPT_PAUSE
    }

    fun cancelReview(now: Long): ReviewCancellation? {
        val review = snapshot.phase as? RunPhase.Reviewing ?: return null
        if (review.priorPause != null) {
            current.value = snapshot.copy(phase = review.priorPause)
            return ReviewCancellation.RESTORED_PAUSE
        }
        resumeFrom(review.pause, now)
        return ReviewCancellation.RESUMED
    }

    fun beginFinish(
        discard: Boolean,
        now: () -> Long,
        settle: () -> Unit,
        prepare: (Run, FinishTiming) -> Run,
    ): Run? {
        val timing = when (val phase = snapshot.phase) {
            RunPhase.Recording -> {
                settle()
                FinishTiming(now(), null)
            }
            is RunPhase.Paused -> FinishTiming(now(), phase.since)
            is RunPhase.Reviewing -> FinishTiming(phase.cutoff, phase.pause.since)
            is RunPhase.SaveFailed -> phase.timing
            else -> return null
        }
        val run = prepare(checkNotNull(snapshot.run), timing)
        current.value = ActiveRunSnapshot(run, RunPhase.Saving(timing, discard))
        return run
    }

    fun startCooldown(remaining: Int) {
        val saving = snapshot.phase as RunPhase.Saving
        check(!saving.discard && snapshot.run?.cooldown?.state == CooldownState.MEASURING)
        current.value = snapshot.copy(phase = RunPhase.CoolingDown(saving.timing, remaining))
    }

    fun updateCooldown(remaining: Int): Boolean {
        val cooldown = snapshot.coolingDown ?: return false
        if (cooldown.remaining == remaining) return false
        current.value = snapshot.copy(phase = cooldown.copy(remaining = remaining))
        return true
    }

    fun stopCooldown() {
        val cooldown = snapshot.coolingDown ?: return
        current.value = snapshot.copy(phase = cooldown.copy(stopRequested = true))
    }

    fun endCooldown(run: Run) {
        val cooldown = checkNotNull(snapshot.coolingDown)
        current.value = ActiveRunSnapshot(run, RunPhase.Saving(cooldown.timing, discard = false))
    }

    fun failFinish(run: Run) {
        val failed = when (val phase = snapshot.phase) {
            is RunPhase.CoolingDown -> RunPhase.SaveFailed(phase.timing, discard = false)
            is RunPhase.Saving -> RunPhase.SaveFailed(phase.timing, phase.discard)
            else -> error("No run is being saved")
        }
        current.value = ActiveRunSnapshot(run, failed)
    }

    fun clear() {
        current.value = ActiveRunSnapshot()
    }

    private fun resumeFrom(pause: RunPhase.Paused, now: Long) {
        val run = checkNotNull(snapshot.run)
        val resumed = if (pause.since < now) run.copy(pauses = run.pauses + PauseSpan(pause.since, now)) else run
        current.value = ActiveRunSnapshot(resumed, RunPhase.Recording)
    }
}
