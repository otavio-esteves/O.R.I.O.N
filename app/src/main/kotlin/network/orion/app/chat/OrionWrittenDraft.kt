package network.orion.app.chat

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import network.orion.app.voice.OrionSpokenReminder
import network.orion.core.commands.memories.OrionCreateMemoryPreparer
import network.orion.core.commands.reminders.OrionCreateReminderPreparer
import network.orion.core.commands.timers.OrionCreateTimerPreparer
import network.orion.core.orchestrator.chat.OrionChatInputPolicy

/** Presentation-only input for an editable form. Contains no command, authority or idempotency key. */
internal sealed class OrionWrittenDraft {
    class Task(val title: String) : OrionWrittenDraft()
    class Timer(val title: String, val seconds: Long) : OrionWrittenDraft()
    class Reminder(val title: String, val afterMinutes: Long?, val civilTime: ZonedDateTime?) : OrionWrittenDraft()
    class Memory(val content: String) : OrionWrittenDraft()
}

private val timerRequest = Regex(
    """(?:(?:inicie|crie) (?:um )?)?(?:timer|temporizador|cron[oô]metro) de (\d{1,8}) (segundos?|minutos?|horas?)(?: para (.+?))?[.!]?""",
    RegexOption.IGNORE_CASE,
)
private val taskRequest = Regex(
    """(?:(?:cri[ea]|criar|adicione|incluir|inclua|registre) (?:uma |a )?(?:nova )?|nova )?tarefa\s+(?:para |de )?(.+)""",
    RegexOption.IGNORE_CASE,
)
private val memoryRequest = Regex("""(?:guarde|registre|anote|memorize) (?:na mem[óo]ria )?que (.+)""", RegexOption.IGNORE_CASE)
private val datedReminder = Regex(
    """(?:me lembr[ae] de|lembre-me de|crie (?:um )?lembrete para) (.+?) (hoje|amanh[ãa]) [àa]s (\d{1,2})(?:h(\d{2})?|:(\d{2})| horas?)?[.!]?""",
    RegexOption.IGNORE_CASE,
)

internal fun parseWrittenDraft(text: String, now: Instant, zone: ZoneId): OrionWrittenDraft? {
    if (OrionChatInputPolicy.validate(text) != null || '?' in text) return null
    val phrase = text.trim()
    taskRequest.matchEntire(phrase)?.let {
        val title = it.groupValues[1].trim()
        if (title.isNotEmpty() && title.toByteArray().size <= network.orion.core.commands.tasks.OrionCreateTaskPreparer.MAX_TITLE_UTF8_BYTES)
            return OrionWrittenDraft.Task(title)
        return null
    }
    memoryRequest.matchEntire(phrase)?.let {
        val content = it.groupValues[1].trim()
        return if (content.isNotEmpty() && content.toByteArray().size <= OrionCreateMemoryPreparer.MAX_CONTENT_UTF8_BYTES)
            OrionWrittenDraft.Memory(content) else null
    }
    timerRequest.matchEntire(phrase)?.let {
        val (value, unit, label) = it.destructured
        val factor = when (unit.first().lowercaseChar()) { 'h' -> 3600L; 'm' -> 60L; else -> 1L }
        val seconds = value.toLong() * factor
        val title = label.trim().ifEmpty { "Timer" }
        return if (seconds in 1..(OrionCreateTimerPreparer.MAX_DURATION_MILLIS / 1000) &&
            title.toByteArray().size <= OrionCreateTimerPreparer.MAX_TITLE_UTF8_BYTES) OrionWrittenDraft.Timer(title, seconds) else null
    }
    OrionSpokenReminder.parse(phrase)?.let { return OrionWrittenDraft.Reminder(it.title, it.afterMinutes, null) }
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
    return if (whenDue.toInstant() > now) OrionWrittenDraft.Reminder(title, null, whenDue) else null
}
