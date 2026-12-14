package network.orion.app.voice

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import network.orion.app.chat.parseMemoryDraft
import network.orion.core.commands.reminders.CreateReminder
import network.orion.core.commands.reminders.OrionCreateReminderPreparer
import network.orion.core.orchestrator.chat.OrionChatInputPolicy
import network.orion.core.orchestrator.reminders.ReminderGateway
import network.orion.core.orchestrator.routing.OrionIntentRouter

/** A reminder interpreted in the active dialogue, including requests still subject to review. */
@ConsistentCopyVisibility
internal data class OrionSpokenReminder private constructor(
    val title: String,
    val afterMinutes: Long?,
    val civilTime: ZonedDateTime? = null,
    val automaticReminder: OrionAmbientCommitment? = null,
    val explicitlyRequested: Boolean = false,
) : OrionReminderTurn {
    override fun toString() = "OrionSpokenReminder(<redacted>)"

    val reviewMessage: String get() {
        val whenDue = civilTime?.let(REVIEW_TIME::format)
            ?: if (afterMinutes == 1L) "daqui a 1 minuto" else "daqui a $afterMinutes minutos"
        return "Revise o lembrete “$title” para $whenDue."
    }

    fun prepare(gateway: ReminderGateway, id: UUID, trace: UUID): CreateReminder? =
        civilTime?.let { CreateReminder(id, title, it.toInstant(), it.zone, id, trace) }
            ?: afterMinutes?.let { gateway.prepareCreate(id, title, it, id, trace) }

    fun asExplicitRequest() = copy(explicitlyRequested = true)

    fun fixRelativeTime(now: Instant, zone: ZoneId) = afterMinutes?.let {
        copy(afterMinutes = null, civilTime = now.plusSeconds(it * 60).atZone(zone))
    } ?: this

    fun requestedCommand(id: UUID, heardAt: Instant, zone: ZoneId): CreateReminder? {
        if (!explicitlyRequested) return null
        val due = civilTime?.toInstant() ?: heardAt.plusSeconds(checkNotNull(afterMinutes) * 60)
        return CreateReminder(id, title, Instant.ofEpochMilli(due.toEpochMilli()), civilTime?.zone ?: zone, id, id)
    }

    companion object {
        private val REVIEW_TIME = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
        private const val REMIND_ME = "(?:me lembrar?|me lembre|lembre-me)"
        private const val CREATE = "(?:(?:cri[ea]|criar|coloque|colocar?|adicion[ea]r?|program[ea]r?|quero(?: criar)?) (?:(?:um|o) )?)?lembrete"
        private const val ABOUT = "d[aeo]"
        private const val DELAY = "(?:daqui +a|em) +(?<amount>[0-9]{1,6}|[\\p{L} ]{1,18}?) +(?<unit>minutos?|horas?)"
        private val titleFirst = Regex("(?:$REMIND_ME $ABOUT|$CREATE (?:para|$ABOUT)) +(?<title>.+?) +$DELAY[.!?]?", RegexOption.IGNORE_CASE)
        private val delayFirst = Regex("(?:$REMIND_ME|$CREATE) +$DELAY +(?:$ABOUT|para) +(?<title>.+?)[.!?]?", RegexOption.IGNORE_CASE)
        private val additionalDelay = Regex("\\b$DELAY\\b", RegexOption.IGNORE_CASE)
        private val requestWithTitle = Regex("(?:$REMIND_ME(?: $ABOUT (.+))?|$CREATE(?: (?:para|$ABOUT) (.+))?)", RegexOption.IGNORE_CASE)
        private val day = Regex("""(?:depois de amanh[ãa]|amanh[ãa]|hoje)\b""", RegexOption.IGNORE_CASE)
        private val timeStart = Regex("""(?<!\S)(?:depois de amanh[ãa]|amanh[ãa]|hoje|[àa]s?|ao|meio[- ]dia|\d{1,2}(?:h\d{0,2}|:\d{2}))\b""", RegexOption.IGNORE_CASE)
        private val numericClock = Regex("""(?:[àa]s? +)?\d+(?:[h:]|\b)""", RegexOption.IGNORE_CASE)
        private val titleAnswer = Regex("""[\p{L}]+r\b""", RegexOption.IGNORE_CASE)
        private val nounPhrase = Regex("""(?:(?:um|uma|a|o) +)?\p{L}+(?: +(?:de|da|do|com|no|na) +\p{L}+){0,2}""", RegexOption.IGNORE_CASE)
        private val nonSubject = Regex("""^(?:n[ãa]o|sim|talvez|se|ele|ela|eu|voc[êe]|cancel[ae]|esque[çc]a|pare|desista|bateria|tarefas?)\b""", RegexOption.IGNORE_CASE)
        private val numbers = mapOf(
            "um" to 1L, "uma" to 1L, "dois" to 2L, "duas" to 2L, "três" to 3L, "tres" to 3L,
            "quatro" to 4L, "cinco" to 5L, "seis" to 6L, "sete" to 7L, "oito" to 8L,
            "nove" to 9L, "dez" to 10L, "quinze" to 15L, "vinte" to 20L, "trinta" to 30L,
        )

        fun parse(text: String): OrionSpokenReminder? {
            if (OrionChatInputPolicy.validate(text) != null) return null
            val phrase = text.trim()
            val match = titleFirst.matchEntire(phrase) ?: delayFirst.matchEntire(phrase) ?: return null
            val title = match.groups["title"]!!.value.trim()
            if (title.isEmpty() || title.toByteArray(Charsets.UTF_8).size > OrionCreateReminderPreparer.MAX_TITLE_UTF8_BYTES ||
                additionalDelay.containsMatchIn(title))
                return null
            val value = match.groups["amount"]!!.value
            val unit = match.groups["unit"]!!.value
            val amount = value.toLongOrNull() ?: numbers[value.trim().lowercase(Locale.ROOT)] ?: return null
            val minutes = if (unit.startsWith("hora", ignoreCase = true)) amount * 60L else amount
            return if (minutes in 1..525_600) OrionSpokenReminder(title, minutes) else null
        }

        fun forCommitment(commitment: OrionAmbientCommitment, now: Instant) = OrionSpokenReminder(
            commitment.interactiveReminderTitle(now), null, commitment.interactiveReminderAt(now).atZone(commitment.zone),
            commitment.takeIf { it.interactiveLeadMinutes != null && (it.kind == OrionAmbientCommitment.Kind.MEETING || it.interactiveReminderAt(now) < it.startsAt) },
        )

        fun directRequest(phrase: String, now: Instant, zone: ZoneId, spoken: Boolean): OrionReminderTurn? {
            val match = requestWithTitle.matchEntire(phrase.trimEnd('.', '!')) ?: return null
            val body = match.groups[1]?.value ?: match.groups[2]?.value ?: return OrionReminderDetails()
            return readBody(body, now, zone, spoken)
        }

        fun answer(details: OrionReminderDetails, phrase: String, now: Instant, zone: ZoneId, spoken: Boolean): OrionReminderTurn? {
            val body = phrase.trim().trimEnd('.', '!')
            val title = details.title
            if (title == null) {
                if (OrionIntentRouter.requestedTaskTitle(phrase) != null || parseMemoryDraft(phrase) != null) return null
                val infinitive = titleAnswer.matchAt(body, 0) != null
                val result = parse("Me lembre de $body") ?: readBody(body, now, zone, spoken)
                if (infinitive) return result
                val subject = when (result) {
                    is OrionSpokenReminder -> result.title
                    is OrionReminderDetails -> result.title?.takeIf { result.period != null }
                    else -> null
                } ?: return null
                return result.takeIf { nounPhrase.matches(subject) && !nonSubject.containsMatchIn(subject) }
            }
            details.period?.let { period ->
                val time = OrionCommitmentGrammar.choosePeriod(body, period.morning, spoken)
                    ?: return details.takeIf { OrionCommitmentGrammar.readClockAnswer(body, spoken = spoken)?.let { clock ->
                        clock.needsPeriod && clock.time == period.morning
                    } == true }
                return atTime(title, details.date, time, period.heardAt, now, zone)
            }
            if (details.date == null) {
                parse("Me lembre de $title $body")?.takeIf { it.title == title }?.let { return it }
            }
            return resolveCivil(title, details.date, body, now, zone, spoken)
        }

        private fun readBody(body: String, now: Instant, zone: ZoneId, spoken: Boolean): OrionReminderTurn? {
            // An article in “ligar para a Ana” belongs to the title. A clock must consume its whole clause.
            val boundary = timeStart.findAll(body).firstOrNull { match ->
                val suffix = body.substring(match.range.first)
                day.matchAt(suffix, 0) != null || numericClock.matchAt(suffix, 0) != null ||
                    OrionCommitmentGrammar.startsClockPhrase(suffix)
            }?.range?.first ?: body.length
            val title = body.substring(0, boundary).trim().trimEnd(',').trimEnd()
            if (title.isBlank() || title.toByteArray().size > OrionCreateReminderPreparer.MAX_TITLE_UTF8_BYTES ||
                additionalDelay.containsMatchIn(title)) return null
            return resolveCivil(title, null, body.substring(boundary), now, zone, spoken)
        }

        private fun resolveCivil(title: String, fixedDate: LocalDate?, clause: String, now: Instant, zone: ZoneId,
            spoken: Boolean): OrionReminderTurn? {
            val today = now.atZone(zone).toLocalDate()
            val statedDay = day.matchAt(clause, 0)
            val date = when (statedDay?.value?.lowercase(Locale.ROOT)) {
                null -> fixedDate
                "hoje" -> today
                "amanhã", "amanha" -> today.plusDays(1)
                else -> today.plusDays(2)
            }
            if (fixedDate != null && date != fixedDate) return null
            val clock = clause.substring(statedDay?.value?.length ?: 0).trimStart(',', ' ')
            if (clock.isEmpty()) return OrionReminderDetails(title, date)
            val reading = OrionCommitmentGrammar.readClockAnswer(clock, spoken = spoken) ?: return null
            if (reading.needsPeriod) return OrionReminderDetails(title, date, OrionReminderDetails.Period(reading.time, now))
            return atTime(title, date, reading.time, now, now, zone)
        }

        private fun atTime(title: String, date: LocalDate?, time: LocalTime, heardAt: Instant,
            now: Instant, zone: ZoneId): OrionSpokenReminder? {
            val heard = heardAt.atZone(zone)
            val nextDate = if (time <= heard.toLocalTime()) heard.toLocalDate().plusDays(1) else heard.toLocalDate()
            val local = (date ?: nextDate).atTime(time)
            val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
            val whenDue = ZonedDateTime.ofStrict(local, offset, zone)
            return if (whenDue.toInstant() > now) OrionSpokenReminder(title, null, whenDue) else null
        }
    }
}

internal class OrionReminderDetails(val title: String? = null, val date: LocalDate? = null, val period: Period? = null) :
    OrionReminderQuestion(when {
        period != null -> OrionCommitmentGrammar.reminderPeriodQuestion(period.morning)
        title == null -> "Do que você quer se lembrar e quando?"
        else -> "Quando devo lembrar você de $title?"
    }) {
    class Period(val morning: LocalTime, val heardAt: Instant)
}
