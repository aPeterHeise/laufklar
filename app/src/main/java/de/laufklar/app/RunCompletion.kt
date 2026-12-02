package de.laufklar.app

internal data class RunEdits(
    val correctedMeters: Double?, val note: String, val unusualConditions: Boolean,
    val confirmedStrides: Boolean
)

internal data class CompletedRun(val run: Run, val automaticSpeech: RunSummary?)

internal object RunCompletion {
    fun finishRecording(
        run: Run, ended: Long, pausedAt: Long?, now: Long, correctedMeters: Double?,
        freshPulse: Int?, restingHr: Int?, exportEnabled: Boolean
    ): Run {
        if (run.ended != null) return run
        val end = ended.coerceAtLeast(run.started + 1)
        val cooldown = freshPulse?.takeIf { restingHr == null || it > restingHr }?.let { Cooldown(now, it, restingHr) }
        return run.copy(
            ended = end, correctedMeters = correctedMeters ?: run.correctedMeters, cooldown = cooldown,
            exportStatus = if (exportEnabled) "Ausstehend: Automatische Übergabe nach dem Cooldown" else run.exportStatus,
            pauses = run.pauses + listOfNotNull(pausedAt?.takeIf { it < end }?.let { PauseSpan(it, end) })
        )
    }

    fun endCooldown(run: Run, now: Long, interrupted: Boolean = false): Run {
        val cooldown = run.cooldown?.takeIf { it.state == CooldownState.MEASURING } ?: return run
        val deadline = cooldown.started + Cooldown.DURATION_MS
        val complete = !interrupted && now >= deadline
        return run.copy(cooldown = cooldown.copy(
            ended = now.coerceIn(cooldown.started, deadline),
            state = if (complete) CooldownState.COMPLETE else CooldownState.INTERRUPTED
        ), revision = run.revision + 1)
    }

    fun complete(run: Run, history: List<Run>, wantsAudio: Boolean, profile: Profile? = null): CompletedRun {
        if (run.summary != null) return CompletedRun(run, null)
        check(run.ended != null && run.cooldown?.state != CooldownState.MEASURING)
        val speech = if (wantsAudio) SummarySpeech.ATTEMPTED else SummarySpeech.AVAILABLE
        val summary = summarize(run, history, speech, profile)
        return CompletedRun(run.copy(summary = summary), summary.takeIf { wantsAudio })
    }

    fun recover(run: Run, history: List<Run>): Run {
        val cooldown = run.cooldown
        val settled = if (cooldown?.state == CooldownState.MEASURING)
            endCooldown(run, cooldown.pulses.lastOrNull()?.time ?: cooldown.started, interrupted = true)
        else run
        if (settled.ended == null || settled.summary != null || settled.sessionPlan == null) return settled
        val recovered = settled.copy(missionAttempts = settled.missionAttempts.map { attempt ->
            if (attempt.state.terminal) attempt else attempt.copy(
                state = if (attempt.startedAt == null) MissionState.ABORTED else MissionState.PARTIAL,
                endedAt = settled.activeSeconds, endedMeters = settled.meters,
                result = "Die Aufzeichnung endete vor der vollständigen Auswertung."
            )
        })
        return complete(recovered, history, wantsAudio = false).run
    }

    fun edit(run: Run, edits: RunEdits, history: List<Run>, profile: Profile? = null): Run {
        val updated = run.copy(
            correctedMeters = edits.correctedMeters, note = edits.note.take(2000),
            unusualConditions = edits.unusualConditions,
            revision = run.revision + 1,
            missionAttempts = run.missionAttempts.map { attempt ->
                if (attempt.id != MissionId.M08 || attempt.measuredFraction != 1.0) attempt
                else if (edits.confirmedStrides) attempt.copy(state = MissionState.SUCCEEDED,
                    result = "Vier Steigerungen mit Bewegungsdaten und bestätigter Ausführung.")
                else attempt.copy(state = MissionState.PARTIAL,
                    result = "Vier Steigerungen begleitet. Die Ausführung ist offen.")
            }
        )
        return run.summary?.let { updated.copy(summary = summarize(updated, history, it.speech, profile)) } ?: updated
    }

    fun refreshBeltSummary(run: Run, history: List<Run>, profile: Profile, force: Boolean = false): Run {
        if (run.mode != RunMode.TREADMILL || run.ended == null || run.cooldown?.state == CooldownState.MEASURING) return run
        val summary = run.summary ?: return if (run.recovered) run
            else run.copy(summary = summarize(run, history, SummarySpeech.AVAILABLE, profile))
        val match = summary.beltComparison
        val changed = match != null && history.any { it.id == match.referenceId && it.revision != match.referenceRevision }
        if (summary.version >= 2 && !changed && !force) return run
        if (match != null && history.none { it.id == match.referenceId }) return run
        val refreshed = summarize(run, history, summary.speech, profile)
        return if (refreshed == summary) run else run.copy(summary = refreshed)
    }

    private fun summarize(run: Run, history: List<Run>, speech: SummarySpeech, profile: Profile?) =
        SummaryBuilder.build(run, history, profile).copy(speech = speech)
}
