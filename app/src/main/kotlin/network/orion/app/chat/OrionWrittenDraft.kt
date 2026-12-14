package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.text.Normalizer
import network.orion.app.voice.OrionSpokenReminder
import network.orion.app.voice.OrionReminderDialogue
import network.orion.app.voice.OrionReminderQuestion
import network.orion.core.commands.memories.OrionCreateMemoryPreparer
import network.orion.core.commands.tasks.OrionCreateTaskPreparer
import network.orion.core.commands.timers.OrionCreateTimerPreparer
import network.orion.core.orchestrator.chat.OrionChatInputPolicy
import network.orion.core.orchestrator.routing.OrionIntentRouter
import network.orion.core.orchestrator.routing.explicitRequestBody
import network.orion.core.orchestrator.routing.withoutConversationalOpening

/** Presentation-only input for an editable form. Contains no command, authority or idempotency key. */
internal sealed class OrionWrittenDraft {
    class AskTime(val question: String) : OrionWrittenDraft()
    class Task(val title: String) : OrionWrittenDraft()
    class Timer(val title: String, val seconds: Long) : OrionWrittenDraft()
    class Reminder(val title: String, val afterMinutes: Long?, val civilTime: ZonedDateTime?, val reviewMessage: String,
        val automaticReminder: network.orion.app.voice.OrionAmbientCommitment? = null,
        val requested: OrionSpokenReminder? = null) : OrionWrittenDraft()
    class Memory(val content: String) : OrionWrittenDraft()
}

private val timerRequest = Regex(
    """(?:(?:inicie|crie) (?:um )?)?(?:timer|temporizador|cron[oô]metro) de (\d{1,8}) (segundos?|minutos?|horas?)(?: para (.+?))?[.!]?""",
    RegexOption.IGNORE_CASE,
)
private val taskShorthand = Regex("""(?:nova )?tarefa +(?:para |de )?(.+)""", RegexOption.IGNORE_CASE)
private val memoryRequest = Regex(
    """(?:(?:guard[ea]|guardar|registr[ea]|registrar|anot[ea]|anotar|memorize|memorizar) (?:na mem[óo]ria )?|(?:lembr[ae]|lembrar)(?:-se)? (?:de )?|quero que voc[êe] se lembre (?:de )?)que (.+)""",
    RegexOption.IGNORE_CASE,
)

/** Editable content from an explicit request to remember. The memory editor owns its admission and confirmation. */
internal fun parseMemoryDraft(text: String): OrionWrittenDraft.Memory? {
    val phrase = explicitRequestBody(text) ?: return null
    val content = memoryRequest.matchEntire(phrase)?.groupValues?.get(1) ?: return null
    return validatedDraftField(content, OrionCreateMemoryPreparer.MAX_CONTENT_UTF8_BYTES)?.let(OrionWrittenDraft::Memory)
}

private fun validatedDraftField(raw: String, maxBytes: Int): String? {
    if (raw.toByteArray().size > maxBytes) return null
    val field = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
    return field.takeIf { it.isNotEmpty() && it.toByteArray().size <= maxBytes }
}

internal fun parseWrittenDraft(
    text: String, now: Instant, zone: ZoneId, dialogue: OrionReminderDialogue = OrionReminderDialogue(),
): OrionWrittenDraft? {
    when (val turn = dialogue.interpret(text, now, zone)) {
        is OrionSpokenReminder -> return OrionWrittenDraft.Reminder(turn.title, turn.afterMinutes, turn.civilTime, turn.reviewMessage,
            turn.automaticReminder, turn.takeIf { it.explicitlyRequested })
        is OrionReminderQuestion -> return OrionWrittenDraft.AskTime(turn.question)
        is network.orion.app.voice.OrionReminderDeclined, null -> Unit
    }
    if (OrionChatInputPolicy.validate(text) != null) return null
    val phrase = withoutConversationalOpening(text)
    val taskTitle = OrionIntentRouter.requestedTaskTitle(text)
        ?: if ('?' in text) null else taskShorthand.matchEntire(phrase)?.groupValues?.get(1)
    if (taskTitle != null) {
        return validatedDraftField(taskTitle, OrionCreateTaskPreparer.MAX_TITLE_UTF8_BYTES)?.let(OrionWrittenDraft::Task)
    }
    parseMemoryDraft(text)?.let { return it }
    if ('?' in text) return null
    timerRequest.matchEntire(phrase.trimEnd())?.let {
        val (value, unit, label) = it.destructured
        val factor = when (unit.first().lowercaseChar()) { 'h' -> 3600L; 'm' -> 60L; else -> 1L }
        val seconds = value.toLong() * factor
        val title = label.trim().ifEmpty { "Timer" }
        return if (seconds in 1..(OrionCreateTimerPreparer.MAX_DURATION_MILLIS / 1000) &&
            title.toByteArray().size <= OrionCreateTimerPreparer.MAX_TITLE_UTF8_BYTES) OrionWrittenDraft.Timer(title, seconds) else null
    }
    return null
}
