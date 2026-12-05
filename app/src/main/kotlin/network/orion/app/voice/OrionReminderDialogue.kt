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
        class Time(val question: OrionCommitmentInterpretation.NeedsTime, askedAt: TimeMark,
            val offerAfterAnswer: Boolean = false) : Pending(askedAt)
        class Verify(val candidate: OrionAmbientCommitment, val heardAt: Instant, askedAt: TimeMark,
            val offeredNotice: Instant? = null) : Pending(askedAt)
    }
    private var pending: Pending? = null

    @Synchronized fun fork() = OrionReminderDialogue(time).also { it.pending = pending }

    @Synchronized fun clear() { pending = null }

    fun interpret(text: String, now: Instant, zone: ZoneId) = interpret(text, now, zone, spoken = false)
    fun interpretSpoken(text: String, now: Instant, zone: ZoneId) = interpret(text, now, zone, spoken = true)

    @Synchronized private fun interpret(text: String, now: Instant, zone: ZoneId, spoken: Boolean): OrionReminderTurn? {
        val previous = pending?.takeIf { it.askedAt.elapsedNow() < 5.minutes }
        pending = null
        if (OrionChatInputPolicy.validate(text) != null) return null
        val phrase = if (spoken) text.trim().replaceFirst(assistantAddress, "") else text.trim()
        if (spoken && '?' !in phrase && appointmentFragment.containsMatchIn(phrase)) {
            val appointment = phrase.replaceFirst(appointmentFragment, "Minha ")
            val parsed = OrionAmbientCommitment.interpretForReview(appointment, now, zone, spoken = true)
            val candidate = (parsed as? OrionCommitmentInterpretation.Ready)?.commitment ?: return null
            if (candidate.kind == OrionAmbientCommitment.Kind.MEETING) {
                if (candidate.interactiveLeadMinutes == null) return null
                return offerMeeting(candidate, now)
            }
            val reminder = OrionSpokenReminder.forCommitment(candidate, now)
            val noticeAt = checkNotNull(reminder.civilTime)
            val due = CIVIL_TIME.format(noticeAt)
            pending = Pending.Verify(candidate, now, time.markNow(), offeredNotice = noticeAt.toInstant())
            return OrionReminderQuestion("Você quis criar um lembrete para “${reminder.title}” no dia $due?")
        }
        if ('?' in text) {
            if (!spoken || !phrase.endsWith('?') || phrase.indexOf('?') != phrase.lastIndex) return null
            val statement = phrase.dropLast(1).replaceFirst(impersonalMeeting, "Tenho ")
            val result = OrionAmbientCommitment.interpretForReview(statement, now, zone, spoken = true)
            return when {
                result is OrionCommitmentInterpretation.Ready && result.commitment.kind == OrionAmbientCommitment.Kind.MEETING &&
                    result.commitment.interactiveLeadMinutes != null -> offerMeeting(result.commitment, now)
                result is OrionCommitmentInterpretation.NeedsTime && result.personalMeeting && result.heardClock -> askMeetingTime(result)
                else -> null
            }
        }
        when (previous) {
            is Pending.Time -> if (zone == previous.question.zone && (!previous.offerAfterAnswer || spoken)) {
                when (val reply = previous.question.interpretAnswer(text, now, spoken)) {
                    is OrionCommitmentInterpretation.Ready -> return if (previous.offerAfterAnswer) offerMeeting(reply.commitment, now)
                        else OrionSpokenReminder.forCommitment(reply.commitment, now)
                    is OrionCommitmentInterpretation.NeedsTime -> {
                        pending = Pending.Time(reply, previous.askedAt, previous.offerAfterAnswer)
                        return OrionReminderQuestion(reply.question)
                    }
                    OrionCommitmentInterpretation.Unrecognized -> Unit
                }
                if (spoken) previous.question.possibleGroceryTime(text, now)?.let { candidate ->
                    pending = Pending.Verify(candidate, now, previous.askedAt)
                    val whenDue = CIVIL_TIME.format(candidate.startsAt.atZone(zone))
                    return OrionReminderQuestion("Dia $whenDue é um bom horário para você ir ao mercado?")
                }
            }
            is Pending.Verify -> if (spoken && zone == previous.candidate.zone && now >= previous.heardAt && now < previous.candidate.startsAt) {
                if (yes.matches(text.trim())) {
                    if (previous.offeredNotice != null && previous.offeredNotice <= now) {
                        if (previous.candidate.kind != OrionAmbientCommitment.Kind.MEETING) return null
                        return offerMeeting(previous.candidate, now)
                    }
                    return OrionSpokenReminder.forCommitment(previous.candidate, now)
                }
                if (no.matches(text.trim())) return OrionReminderTimeDeclined
            }
            null -> Unit
        }
        OrionSpokenReminder.parse(phrase)?.let { return it }
        OrionSpokenReminder.parseDated(phrase, now, zone)?.let { return it }
        if (spoken) verifyUncertainMeeting(phrase, now, zone)?.let { return it }
        return when (val result = OrionAmbientCommitment.interpretForReview(phrase, now, zone, spoken = spoken)) {
            is OrionCommitmentInterpretation.Ready -> OrionSpokenReminder.forCommitment(result.commitment, now)
            is OrionCommitmentInterpretation.NeedsTime -> {
                pending = Pending.Time(result, time.markNow())
                OrionReminderQuestion(result.question)
            }
            OrionCommitmentInterpretation.Unrecognized -> null
        }
    }

    private fun askMeetingTime(result: OrionCommitmentInterpretation.NeedsTime): OrionReminderQuestion {
        pending = Pending.Time(result, time.markNow(), offerAfterAnswer = true)
        return OrionReminderQuestion(result.question)
    }

    private fun offerMeeting(meeting: OrionAmbientCommitment, now: Instant): OrionReminderQuestion {
        val notice = meeting.interactiveReminderAt(now)
        val event = CIVIL_TIME.format(meeting.startsAt.atZone(meeting.zone))
        val whenDue = CIVIL_TIME.format(notice.atZone(meeting.zone))
        pending = Pending.Verify(meeting, now, time.markNow(), offeredNotice = notice)
        return OrionReminderQuestion("Quer que eu te avise em $whenDue sobre a sua reunião de $event?")
    }

    private fun verifyUncertainMeeting(phrase: String, now: Instant, zone: ZoneId): OrionReminderQuestion? {
        // A missing subject needs a spoken answer before a reminder is offered for review.
        val personal = phrase.replaceFirst(impersonalMeeting, "Tenho ")
        val hypothesis = personal.replaceFirst(uncertainNoon, "meio-dia e meia")
        if (hypothesis == phrase) return null
        val result = OrionAmbientCommitment.interpretForReview(hypothesis, now, zone, spoken = true)
        if (result is OrionCommitmentInterpretation.NeedsTime && result.personalMeeting && result.heardClock) {
            return askMeetingTime(result)
        }
        val meeting = (result as? OrionCommitmentInterpretation.Ready)?.commitment ?: return null
        if (meeting.kind != OrionAmbientCommitment.Kind.MEETING || meeting.interactiveLeadMinutes == null) return null
        return offerMeeting(meeting, now)
    }

    private companion object {
        val assistantAddress = Regex("""^[oó]rion[,.!]? +""", RegexOption.IGNORE_CASE)
        val CIVIL_TIME = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
        val impersonalMeeting = Regex("""^(?:(?:cara|putz|nossa|caramba)[,.!]? +)?tem +(?=(?:uma +)?reuni[ãa]o\b)""", RegexOption.IGNORE_CASE)
        val uncertainNoon = Regex("""\bmeio[- ]dia de meia\b""", RegexOption.IGNORE_CASE)
        val appointmentFragment = Regex("""^em +uma +(?=(?:consulta|reuni[ãa]o)\b)""", RegexOption.IGNORE_CASE)
        val yes = Regex("sim(?:[,.!]? +[ée] esse hor[áa]rio)?[.!]?", RegexOption.IGNORE_CASE)
        val no = Regex("(?:n[ãa]o|(?:(?:n[ãa]o|ent[ãa]o)[,.!]? +)?outro hor[áa]rio)[.!]?", RegexOption.IGNORE_CASE)
    }
}
