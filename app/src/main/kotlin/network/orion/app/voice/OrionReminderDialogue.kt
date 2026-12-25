package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import network.orion.core.orchestrator.chat.OrionChatInputPolicy
import network.orion.core.orchestrator.routing.explicitRequestBody
import network.orion.core.orchestrator.routing.withoutConversationalOpening
import network.orion.core.orchestrator.routing.withoutOrionAddress

internal sealed interface OrionReminderTurn
internal open class OrionReminderQuestion(val question: String) : OrionReminderTurn
internal sealed class OrionReminderDeclined(val message: String) : OrionReminderTurn
internal data object OrionReminderTimeDeclined : OrionReminderDeclined("Certo. Descartei esse horário.")
private data object ReminderWordDeclined : OrionReminderDeclined("Certo. Descartei o pedido de lembrete.")

/** Ephemeral context shared across the foreground turns of one conversation. */
internal class OrionReminderDialogue(private val time: TimeSource = TimeSource.Monotonic) {
    private sealed class Pending(val askedAt: TimeMark) {
        class Word(val candidate: OrionReminderTurn, val heardAt: Instant, val zone: ZoneId, askedAt: TimeMark) : Pending(askedAt)
        class Details(val prompt: OrionReminderDetails, val heardAt: Instant, val zone: ZoneId, askedAt: TimeMark) : Pending(askedAt)
        class Time(val question: OrionCommitmentInterpretation.NeedsTime, askedAt: TimeMark,
            val offerAfterAnswer: Boolean = false, val personalAppointment: Boolean = false) : Pending(askedAt)
        class Verify(val candidate: OrionAmbientCommitment, val heardAt: Instant, askedAt: TimeMark,
            val decline: OrionReminderDeclined = OrionReminderTimeDeclined, val offeredNotice: Instant? = null) : Pending(askedAt)
    }
    private var pending: Pending? = null

    @Synchronized fun fork() = OrionReminderDialogue(time).also { it.pending = pending }

    /** A fork is private to the admission that parsed the current utterance. */
    @Synchronized fun accept(fork: OrionReminderDialogue) { pending = fork.pending }

    @Synchronized fun clear() { pending = null }

    fun interpret(text: String, now: Instant, zone: ZoneId) = interpret(text, now, zone, spoken = false)
    fun interpretSpoken(text: String, now: Instant, zone: ZoneId) = interpret(text, now, zone, spoken = true)

    @Synchronized private fun interpret(text: String, now: Instant, zone: ZoneId, spoken: Boolean): OrionReminderTurn? {
        val previous = pending?.takeIf { it.askedAt.elapsedNow() < 5.minutes }
        pending = null
        if (OrionChatInputPolicy.validate(text) != null) return null
        val literalReply = withoutOrionAddress(text).trimEnd()
        val phrase = withoutConversationalOpening(text).trimEnd()
        val request = if (politeReminder.containsMatchIn(phrase)) phrase.replaceFirst(politeReminder, "").removeSuffix("?")
            .takeUnless { '?' in it } else explicitRequestBody(text)?.trimEnd()
        if (spoken) verifyUncertainRequest(phrase, now, zone)?.let { return it }
        if (spoken && phrase.trimEnd('.', '!', '?', ',', '…').equals("lembrete", ignoreCase = true)) {
            return keepDetails(OrionReminderDetails(), now, zone, time.markNow())
        }
        val affirmative = spoken && yes.matches(literalReply)
        val answersPendingQuestion = affirmative && (previous is Pending.Word || previous is Pending.Verify)
        if (request == null && '?' in text && !answersPendingQuestion) {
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
            is Pending.Word -> if (spoken && zone == previous.zone && now >= previous.heardAt) {
                if (no.matches(literalReply)) return ReminderWordDeclined
                if (affirmative) {
                    val due = (previous.candidate as? OrionSpokenReminder)?.civilTime?.toInstant()
                    if (due != null && due <= now) return null
                    return keepRequest(previous.candidate, now, zone, previous.askedAt)
                }
            }
            is Pending.Details -> if (zone == previous.zone && now >= previous.heardAt) {
                val result = OrionSpokenReminder.answer(previous.prompt, literalReply, now, zone, spoken)
                if (result != null) return keepRequest(result, now, zone, previous.askedAt)
            }
            is Pending.Time -> if (zone == previous.question.zone && (!previous.offerAfterAnswer || spoken)) {
                when (val reply = previous.question.interpretAnswer(text, now, spoken)) {
                    is OrionCommitmentInterpretation.Ready -> return if (previous.offerAfterAnswer) offerMeeting(reply.commitment, now)
                        else appointmentReminder(reply.commitment, now, previous.personalAppointment)
                    is OrionCommitmentInterpretation.NeedsTime -> {
                        pending = Pending.Time(reply, previous.askedAt, previous.offerAfterAnswer, previous.personalAppointment)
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
                if (affirmative) {
                    if (previous.offeredNotice != null && previous.offeredNotice <= now) return offerMeeting(previous.candidate, now)
                    return OrionSpokenReminder.forCommitment(previous.candidate, now)
                }
                if (no.matches(literalReply)) return previous.decline
            }
            null -> Unit
        }
        if (request != null) {
            val requested = OrionSpokenReminder.parse(request) ?: OrionSpokenReminder.directRequest(request, now, zone, spoken)
            requested?.let { return keepRequest(it, now, zone, time.markNow()) }
        }
        if (spoken) verifyUncertainMeeting(phrase, arielAddress.find(text.trim()), now, zone)?.let { return it }
        val personal = personalAppointment.containsMatchIn(phrase)
        return when (val result = OrionAmbientCommitment.interpretForReview(phrase, now, zone, spoken = spoken,
            clarifyPersonalAppointment = personal)) {
            is OrionCommitmentInterpretation.Ready -> appointmentReminder(result.commitment, now, personal)
            is OrionCommitmentInterpretation.NeedsTime -> {
                pending = Pending.Time(result, time.markNow(), personalAppointment = personal)
                OrionReminderQuestion(result.question)
            }
            OrionCommitmentInterpretation.Unrecognized -> null
        }
    }

    private fun appointmentReminder(commitment: OrionAmbientCommitment, now: Instant, personal: Boolean): OrionSpokenReminder {
        val reminder = OrionSpokenReminder.forCommitment(commitment, now)
        return if (personal && commitment.title == commitment.kind.label &&
            commitment.kind in setOf(OrionAmbientCommitment.Kind.CONSULTATION, OrionAmbientCommitment.Kind.APPOINTMENT))
            reminder.asExplicitRequest() else reminder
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

    private fun keepDetails(turn: OrionReminderTurn, now: Instant, zone: ZoneId, askedAt: TimeMark): OrionReminderTurn {
        if (turn is OrionReminderDetails) pending = Pending.Details(turn, now, zone, askedAt)
        return turn
    }

    private fun keepRequest(turn: OrionReminderTurn, now: Instant, zone: ZoneId, askedAt: TimeMark): OrionReminderTurn =
        if (turn is OrionSpokenReminder) turn.asExplicitRequest() else keepDetails(turn, now, zone, askedAt)

    private fun verifyUncertainRequest(phrase: String, now: Instant, zone: ZoneId): OrionReminderQuestion? {
        val candidate = when {
            uncertainReminderWord.matches(phrase) -> OrionReminderDetails()
            '?' in phrase -> return null
            appointmentFragment.containsMatchIn(phrase) -> {
                // A fragment has no speaker or request. Offer the parsed time for explicit review.
                val appointment = phrase.replaceFirst(appointmentFragment, "Minha ")
                val parsed = OrionAmbientCommitment.interpretForReview(appointment, now, zone, spoken = true)
                val ready = parsed as? OrionCommitmentInterpretation.Ready ?: return null
                if (ready.commitment.kind == OrionAmbientCommitment.Kind.MEETING) {
                    if (ready.commitment.interactiveLeadMinutes == null) return null
                    return offerMeeting(ready.commitment, now)
                }
                OrionSpokenReminder.forCommitment(ready.commitment, now)
            }
            else -> {
                val header = requestWithUncertainWord.matchAt(phrase, 0) ?: return null
                val suggested = "Crie um lembrete" + phrase.substring(header.value.length)
                OrionSpokenReminder.parse(suggested)?.fixRelativeTime(now, zone)
                    ?: OrionSpokenReminder.directRequest(suggested, now, zone, spoken = true) ?: return null
            }
        }
        val question = when (candidate) {
            is OrionSpokenReminder -> {
                val due = candidate.civilTime ?: return null
                "Você quis criar um lembrete para “${candidate.title}” no dia ${CIVIL_TIME.format(due)}?"
            }
            is OrionReminderDetails -> candidate.title?.let { "Você quis criar um lembrete para “$it”?" } ?: "Você quis dizer “lembrete”?"
            else -> return null
        }
        pending = Pending.Word(candidate, now, zone, time.markNow())
        return OrionReminderQuestion(question)
    }

    private fun verifyUncertainMeeting(phrase: String, address: MatchResult?, now: Instant, zone: ZoneId): OrionReminderQuestion? {
        // These ASR substitutions can suggest a question. Only the next spoken answer can authorize the event.
        val personal = if (address != null) phrase.removePrefix(address.value) else phrase.replaceFirst(impersonalMeeting, "Tenho ")
        val hypothesis = personal.replaceFirst(uncertainNoon, "meio-dia e meia")
        if (hypothesis == phrase) return null
        val result = OrionAmbientCommitment.interpretForReview(hypothesis, now, zone, spoken = true)
        if (address == null && result is OrionCommitmentInterpretation.NeedsTime && result.personalMeeting && result.heardClock) {
            return askMeetingTime(result)
        }
        val meeting = (result as? OrionCommitmentInterpretation.Ready)?.commitment ?: return null
        if (meeting.kind != OrionAmbientCommitment.Kind.MEETING || meeting.interactiveLeadMinutes == null) return null
        val whenLocal = CIVIL_TIME.format(meeting.startsAt.atZone(zone))
        if (address != null) {
            pending = Pending.Verify(meeting, now, time.markNow(), ReminderWordDeclined)
            return OrionReminderQuestion("Você estava falando com o Orion e quer um aviso para a sua reunião de $whenLocal?")
        }
        return offerMeeting(meeting, now)
    }

    private companion object {
        val CIVIL_TIME = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
        val impersonalMeeting = Regex("""^tem +(?=(?:uma +)?reuni[ãa]o\b)""", RegexOption.IGNORE_CASE)
        val personalAppointment = Regex("""^(?:(?:eu +)?tenho +(?:um[a]? +)?|minha +|meu +)(?:consulta|compromisso)\b""",
            RegexOption.IGNORE_CASE)
        val uncertainNoon = Regex("""\bmeio[- ]dia de meia\b""", RegexOption.IGNORE_CASE)
        val arielAddress = Regex("""^ariel[,.!]? +(?=(?:(?:eu +)?tenho|minha)\b)""", RegexOption.IGNORE_CASE)
        val uncertainReminderWord = Regex("""(?:e[mn]bridge|tem bridge|embrete)[.!,?…]*""", RegexOption.IGNORE_CASE)
        val appointmentFragment = Regex("""^em +uma +(?=(?:consulta|reuni[ãa]o)\b)""", RegexOption.IGNORE_CASE)
        val requestWithUncertainWord = Regex("""(?:cri[ae]|criar|coloque|coloca|adicione|adiciona|programe|quero(?: criar)?) +(?:um |o )?(?:e[mn]bridge|tem bridge|embrete)(?= +(?:para|de|daqui|em) +)""", RegexOption.IGNORE_CASE)
        val politeReminder = Regex("""^(?:por favor,? +)?(?:voc[êe] +)?(?:pode|poderia) +(?=me lembrar\b)""", RegexOption.IGNORE_CASE)
        val yes = Regex("""(?:sim[.?!…]?|(?:sim[,.!]? +)?(?:pode (?:criar|programar|agendar)|[ée] (?:isso|esse hor[áa]rio))[.!…]?)""", RegexOption.IGNORE_CASE)
        val no = Regex("(?:n[ãa]o|(?:(?:n[ãa]o|ent[ãa]o)[,.!]? +)?outro hor[áa]rio)[.!]?", RegexOption.IGNORE_CASE)
    }
}
