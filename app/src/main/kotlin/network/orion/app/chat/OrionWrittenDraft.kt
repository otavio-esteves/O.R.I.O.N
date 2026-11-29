package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import network.orion.app.voice.OrionSpokenReminder
import network.orion.app.voice.OrionReminderDialogue
import network.orion.app.voice.OrionReminderQuestion
import network.orion.core.commands.memories.OrionCreateMemoryPreparer
import network.orion.core.commands.timers.OrionCreateTimerPreparer
import network.orion.core.orchestrator.chat.OrionChatInputPolicy

/** Presentation-only input for an editable form. Contains no command, authority or idempotency key. */
internal sealed class OrionWrittenDraft {
    class AskTime(val question: String) : OrionWrittenDraft()
    class Task(val title: String) : OrionWrittenDraft()
    class Timer(val title: String, val seconds: Long) : OrionWrittenDraft()
    class Reminder(val title: String, val afterMinutes: Long?, val civilTime: ZonedDateTime?, val reviewMessage: String) : OrionWrittenDraft()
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

internal fun parseWrittenDraft(
    text: String, now: Instant, zone: ZoneId, dialogue: OrionReminderDialogue = OrionReminderDialogue(),
): OrionWrittenDraft? {
    when (val turn = dialogue.interpret(text, now, zone)) {
        is OrionSpokenReminder -> return OrionWrittenDraft.Reminder(turn.title, turn.afterMinutes, turn.civilTime, turn.reviewMessage)
        is OrionReminderQuestion -> return OrionWrittenDraft.AskTime(turn.question)
        network.orion.app.voice.OrionReminderTimeDeclined, null -> Unit
    }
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
    return null
}
