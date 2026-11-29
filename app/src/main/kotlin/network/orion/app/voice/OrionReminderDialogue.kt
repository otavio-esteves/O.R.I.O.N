package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import network.orion.core.orchestrator.chat.OrionChatInputPolicy

internal sealed interface OrionReminderTurn
internal class OrionReminderQuestion(val question: String) : OrionReminderTurn

/** Ephemeral context shared across the foreground turns of one conversation. */
internal class OrionReminderDialogue(private val time: TimeSource = TimeSource.Monotonic) {
    private class Pending(val question: OrionCommitmentInterpretation.NeedsTime, val askedAt: TimeMark)
    private var pending: Pending? = null

    @Synchronized fun fork() = OrionReminderDialogue(time).also { it.pending = pending }

    @Synchronized fun clear() { pending = null }

    @Synchronized fun interpret(text: String, now: Instant, zone: ZoneId): OrionReminderTurn? {
        val previous = pending
        pending = null
        if (OrionChatInputPolicy.validate(text) != null || '?' in text) return null
        if (previous != null && previous.askedAt.elapsedNow() < 5.minutes) {
            previous.question.resolve(text, now)?.let { return OrionSpokenReminder.forCommitment(it, now) }
        }
        OrionSpokenReminder.parse(text)?.let { return it }
        OrionSpokenReminder.parseDated(text.trim(), now, zone)?.let { return it }
        return when (val result = OrionAmbientCommitment.interpretForReview(text, now, zone)) {
            is OrionCommitmentInterpretation.Ready -> OrionSpokenReminder.forCommitment(result.commitment, now)
            is OrionCommitmentInterpretation.NeedsTime -> {
                pending = Pending(result, time.markNow())
                OrionReminderQuestion(result.question)
            }
            OrionCommitmentInterpretation.Unrecognized -> null
        }
    }
}
