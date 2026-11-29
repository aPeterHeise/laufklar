package de.laufklar.app

data class SpeechCue(
    val text: String,
    val key: String? = null,
    val validUntil: Long = Long.MAX_VALUE,
    val relevant: () -> Boolean = { true },
    val onComplete: ((Boolean) -> Unit)? = null
)

/** Ordinary coaching is FIFO. Short status updates replace older updates and go next. */
class SpeechQueue {
    private val pending = ArrayDeque<SpeechCue>()
    fun add(cue: SpeechCue, next: Boolean = false) {
        cue.key?.let(::remove)
        if (next) pending.addFirst(cue) else pending.addLast(cue)
    }
    fun remove(key: String) {
        val removed = pending.filter { it.key == key }
        pending.removeAll { it.key == key }
        removed.forEach { it.onComplete?.invoke(false) }
    }
    fun poll(now: Long): SpeechCue? {
        while (pending.isNotEmpty()) {
            val cue = pending.removeFirst()
            if (now <= cue.validUntil && cue.relevant()) return cue
            cue.onComplete?.invoke(false)
        }
        return null
    }
    fun clear() {
        val removed = pending.toList()
        pending.clear()
        removed.forEach { it.onComplete?.invoke(false) }
    }
}

internal data class LiveSpeechState(
    val run: Run, val paused: Boolean, val autoPaused: Boolean, val reviewing: Boolean,
    val speed: Double, val grade: Double?, val pulse: Int?, val audioEnabled: Boolean
)

internal class LiveAudioScheduler(
    private val now: () -> Long,
    private val state: () -> LiveSpeechState? = { null }
) {
    private val queue = SpeechQueue()

    fun enqueue(cue: SpeechCue) = queue.add(cue)
    fun retry(cue: SpeechCue) = queue.add(cue, next = true)
    fun next() = queue.poll(now())
    fun clear() = queue.clear()
    fun clearMovement() = queue.remove("movement")

    fun coach(event: CoachEvent, activeKey: String?): Boolean {
        val sent = state() ?: return false
        if (!sent.audioEnabled) return false
        val urgent = event.kind == CueKind.EFFORT
        val skipping = event.kind == CueKind.SKIP
        val priority = urgent || skipping || event.kind == CueKind.PHASE || event.kind == CueKind.TASK
        val attempt = sent.run.missionAttempts.lastOrNull()
        val key = when (event.kind) {
            CueKind.EFFORT -> "effort"
            CueKind.DISTANCE, CueKind.PROGRESS -> "distance"
            CueKind.PHASE -> "phase"
            CueKind.GUIDANCE -> "guidance"
            CueKind.SKIP -> "skip"
            else -> null
        }
        val lifetime = when {
            event.kind == CueKind.PHASE || attempt?.let { it.id.intense && !it.state.terminal } == true -> 5_000L
            priority -> 12_000L
            else -> 20_000L
        }
        queue.add(SpeechCue(event.text, key, now() + lifetime, relevant = {
            val current = state()
            current != null && current.run.id == sent.run.id && current.run.ended == null &&
                current.audioEnabled && !current.paused && !current.reviewing &&
                (urgent || stillRelevant(event, sent, current))
        }), next = priority)
        return (urgent || skipping) && activeKey != null && activeKey != "effort"
    }

    fun movement(text: String, paused: Boolean) {
        clearMovement()
        val runId = state()?.run?.id ?: return
        queue.add(SpeechCue(text, "movement", now() + 5_000, relevant = {
            val current = state()
            current != null && current.run.id == runId && current.run.ended == null &&
                current.audioEnabled && !current.reviewing &&
                if (paused) current.paused && current.autoPaused else !current.paused
        }), next = true)
    }

    private fun stillRelevant(event: CoachEvent, sent: LiveSpeechState, current: LiveSpeechState): Boolean {
        val before = sent.run.missionAttempts.lastOrNull()
        val after = current.run.missionAttempts.lastOrNull()
        if (before?.id != after?.id || before?.startedAt != after?.startedAt ||
            before?.phase != after?.phase || before?.state != after?.state) return false
        if (event.kind != CueKind.GUIDANCE || sent.run.mode != RunMode.TREADMILL) return true
        if (sent.speed != current.speed || sent.grade != current.grade ||
            (sent.pulse == null) != (current.pulse == null)) return false
        val limit = event.speedUpBelow ?: return true
        return current.pulse != null && current.pulse <= limit &&
            TreadmillGuidance.steadyBelow(current.run, limit + 5)
    }
}
