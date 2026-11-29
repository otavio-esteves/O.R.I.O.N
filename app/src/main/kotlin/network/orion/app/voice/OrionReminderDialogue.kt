package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import network.orion.core.orchestrator.chat.OrionChatInputPolicy

internal sealed interface OrionReminderTurn
internal class OrionReminderQuestion(val question: String) : OrionReminderTurn
internal data object OrionReminderTimeDeclined : OrionReminderTurn

/** Ephemeral context shared across the foreground turns of one conversation. */
internal class OrionReminderDialogue(private val time: TimeSource = TimeSource.Monotonic) {
    private sealed class Pending(val askedAt: TimeMark) {
        class Time(val question: OrionCommitmentInterpretation.NeedsTime, askedAt: TimeMark) : Pending(askedAt)
        class Verify(val candidate: OrionAmbientCommitment, val heardAt: Instant, askedAt: TimeMark) : Pending(askedAt)
    }
    private var pending: Pending? = null

    @Synchronized fun fork() = OrionReminderDialogue(time).also { it.pending = pending }

    @Synchronized fun clear() { pending = null }

    fun interpret(text: String, now: Instant, zone: ZoneId) = interpret(text, now, zone, spoken = false)
    fun interpretSpoken(text: String, now: Instant, zone: ZoneId) = interpret(text, now, zone, spoken = true)

    @Synchronized private fun interpret(text: String, now: Instant, zone: ZoneId, spoken: Boolean): OrionReminderTurn? {
        val previous = pending?.takeIf { it.askedAt.elapsedNow() < 5.minutes }
        pending = null
        if (OrionChatInputPolicy.validate(text) != null || '?' in text) return null
        when (previous) {
            is Pending.Time -> {
                previous.question.resolve(text, now)?.let { return OrionSpokenReminder.forCommitment(it, now) }
                if (spoken) previous.question.possibleGroceryTime(text, now)?.takeIf { zone == it.zone }?.let { candidate ->
                    pending = Pending.Verify(candidate, now, previous.askedAt)
                    val whenDue = CIVIL_TIME.format(candidate.startsAt.atZone(zone))
                    return OrionReminderQuestion("Dia $whenDue é um bom horário para você ir ao mercado?")
                }
            }
            is Pending.Verify -> if (spoken && zone == previous.candidate.zone && now >= previous.heardAt && now < previous.candidate.startsAt) {
                if (yes.matches(text.trim())) return OrionSpokenReminder.forCommitment(previous.candidate, now)
                if (no.matches(text.trim())) return OrionReminderTimeDeclined
            }
            null -> Unit
        }
        OrionSpokenReminder.parse(text)?.let { return it }
        OrionSpokenReminder.parseDated(text.trim(), now, zone)?.let { return it }
        return when (val result = OrionAmbientCommitment.interpretForReview(text, now, zone)) {
            is OrionCommitmentInterpretation.Ready -> OrionSpokenReminder.forCommitment(result.commitment, now)
            is OrionCommitmentInterpretation.NeedsTime -> {
                pending = Pending.Time(result, time.markNow())
                OrionReminderQuestion(result.question)
            }
            OrionCommitmentInterpretation.Unrecognized -> null
        }
    }

    private companion object {
        val CIVIL_TIME = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
        val yes = Regex("sim(?:[,.!]? +[ée] esse hor[áa]rio)?[.!]?", RegexOption.IGNORE_CASE)
        val no = Regex("(?:n[ãa]o|(?:(?:n[ãa]o|ent[ãa]o)[,.!]? +)?outro hor[áa]rio)[.!]?", RegexOption.IGNORE_CASE)
    }
}
