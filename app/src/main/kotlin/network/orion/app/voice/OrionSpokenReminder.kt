package network.orion.app.voice

import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import network.orion.core.commands.reminders.CreateReminder
import network.orion.core.commands.reminders.OrionCreateReminderPreparer
import network.orion.core.orchestrator.chat.OrionChatInputPolicy
import network.orion.core.orchestrator.reminders.ReminderGateway

/** Interprets a direct reminder request for review in the active voice UI. */
@ConsistentCopyVisibility
internal data class OrionSpokenReminder private constructor(
    val title: String,
    val afterMinutes: Long?,
    val civilTime: ZonedDateTime? = null,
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

    companion object {
        private val REVIEW_TIME = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
        private val request = Regex(
            "(?:me lembr[ea] de|lembre-me de|cri(?:e|ar) (?:um )?lembrete (?:para|de)) +" +
                "(.+?) +em +([0-9]{1,6}|[\\p{L} ]{1,18}?) +(minutos?|horas?)[.!?]?",
            RegexOption.IGNORE_CASE,
        )
        private val numbers = mapOf(
            "um" to 1L, "uma" to 1L, "dois" to 2L, "duas" to 2L, "três" to 3L, "tres" to 3L,
            "quatro" to 4L, "cinco" to 5L, "seis" to 6L, "sete" to 7L, "oito" to 8L,
            "nove" to 9L, "dez" to 10L, "quinze" to 15L, "vinte" to 20L, "trinta" to 30L,
        )

        fun parse(text: String): OrionSpokenReminder? {
            if (OrionChatInputPolicy.validate(text) != null) return null
            val match = request.matchEntire(text.trim()) ?: return null
            val (rawTitle, value, unit) = match.destructured
            val title = rawTitle.trim()
            if (title.isEmpty() || title.toByteArray(Charsets.UTF_8).size > OrionCreateReminderPreparer.MAX_TITLE_UTF8_BYTES)
                return null
            val amount = value.toLongOrNull() ?: numbers[value.trim().lowercase(Locale.ROOT)] ?: return null
            val minutes = if (unit.startsWith("hora", ignoreCase = true)) amount * 60L else amount
            return if (minutes in 1..525_600) OrionSpokenReminder(title, minutes) else null
        }

        fun forCommitment(commitment: OrionAmbientCommitment, now: Instant) = OrionSpokenReminder(
            commitment.interactiveReminderTitle(now), null, commitment.interactiveReminderAt(now).atZone(commitment.zone),
        )

        fun parseDated(phrase: String, now: Instant, zone: ZoneId): OrionSpokenReminder? {
            val match = datedReminder.matchEntire(phrase) ?: return null
            val (rawTitle, day, hourText, afterH, afterColon) = match.destructured
            val title = rawTitle.trim()
            if (title.isEmpty() || title.toByteArray().size > OrionCreateReminderPreparer.MAX_TITLE_UTF8_BYTES) return null
            val hour = hourText.toInt()
            val minute = (afterH + afterColon).ifEmpty { "0" }.toInt()
            if (hour !in 0..23 || minute !in 0..59) return null
            val date = now.atZone(zone).toLocalDate().plusDays(if (day.equals("hoje", true)) 0 else 1)
            val local = date.atTime(LocalTime.of(hour, minute))
            val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
            val whenDue = ZonedDateTime.ofStrict(local, offset, zone)
            return if (whenDue.toInstant() > now) OrionSpokenReminder(title, null, whenDue) else null
        }
    }
}

private val datedReminder = Regex(
    """(?:me lembr[ae] de|lembre-me de|crie (?:um )?lembrete para) (.+?) (hoje|amanh[ãa]) [àa]s (\d{1,2})(?:h(\d{2})?|:(\d{2})| horas?)?[.!]?""",
    RegexOption.IGNORE_CASE,
)
