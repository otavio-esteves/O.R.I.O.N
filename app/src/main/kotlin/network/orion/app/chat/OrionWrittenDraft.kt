package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.text.Normalizer
import java.util.Locale
import network.orion.app.voice.OrionSpokenReminder
import network.orion.app.voice.OrionReminderDialogue
import network.orion.app.voice.OrionReminderQuestion
import network.orion.core.commands.memories.OrionCreateMemoryPreparer
import network.orion.core.commands.tasks.OrionCreateTaskPreparer
import network.orion.core.commands.timers.OrionCreateTimerPreparer
import network.orion.core.orchestrator.routing.OrionIntentRouter
import network.orion.core.orchestrator.routing.explicitRequestBody

/** Presentation-only input for an editable form. Contains no command, authority or idempotency key. */
internal sealed class OrionWrittenDraft {
    class AskTime(val question: String) : OrionWrittenDraft()
    sealed class Creation : OrionWrittenDraft()
    class Task(val title: String) : Creation()
    class Timer(val title: String, val seconds: Long) : Creation()
    class Reminder(val title: String, val afterMinutes: Long?, val civilTime: ZonedDateTime?, val reviewMessage: String,
        val automaticReminder: network.orion.app.voice.OrionAmbientCommitment? = null,
        val requested: OrionSpokenReminder? = null) : OrionWrittenDraft()
    class Memory(val content: String) : OrionWrittenDraft()
}

private val timerRequest = Regex(
    """(?:(?:inici[ae]r?|cri[ae]r?|coloque|colocar?|ponha|fa[çc]a|at[ií]v[ae]r?) (?:um )?)?(?:timer|temporizador|cron[oô]metro) (?:de|por|para) (\d{1,8}|[\p{L} ]{1,24}?) (segundos?|minutos?|horas?)(?: para (.+?))?[.!]?""",
    RegexOption.IGNORE_CASE,
)
private val timerNumbers = mapOf("um" to 1L, "uma" to 1L, "dois" to 2L, "duas" to 2L, "três" to 3L, "tres" to 3L,
    "quatro" to 4L, "cinco" to 5L, "seis" to 6L, "sete" to 7L, "oito" to 8L, "nove" to 9L, "dez" to 10L,
    "quinze" to 15L, "vinte" to 20L, "trinta" to 30L, "quarenta" to 40L, "cinquenta" to 50L, "sessenta" to 60L)
private val taskShorthand = Regex("""(?:nova )?tarefa +(?:para |de )?(.+)""", RegexOption.IGNORE_CASE)
private val personalTask = Regex(
    """(?:eu +)?(?:preciso(?: +de)?|tenho +que) +((?:comprar|buscar|levar|enviar|entregar|organizar|separar|preparar|""" +
        """pagar|ligar|revisar|estudar|responder|resolver|renovar|marcar|conferir|terminar|agendar|fazer)(?: +[^.!?]+))[.!]?""",
    RegexOption.IGNORE_CASE,
)
private val taskUncertainty = Regex(
    """\b(?:se|talvez|n[ãa]o|poderia|precisaria|desde que|contanto que|a menos que|na hip[óo]tese de)\b|""" +
        """(?<!\bo )(?<!\bum )(?<!\besse )(?<!\beste )(?<!\baquele )\bcaso(?= +\p{L})|[“”«»":;]""",
    RegexOption.IGNORE_CASE,
)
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

internal fun parseDialogueCreation(text: String): OrionWrittenDraft.Creation? {
    val phrase = explicitRequestBody(text)?.trimEnd() ?: return null
    val taskTitle = OrionIntentRouter.requestedTaskTitle(text)
        ?: taskShorthand.matchEntire(phrase)?.groupValues?.get(1)
        ?: personalTask.matchEntire(phrase)?.groupValues?.get(1)?.takeUnless(taskUncertainty::containsMatchIn)
    if (taskTitle != null) return validatedDraftField(taskTitle, OrionCreateTaskPreparer.MAX_TITLE_UTF8_BYTES)?.let(OrionWrittenDraft::Task)
    val match = timerRequest.matchEntire(phrase) ?: return null
    val (value, unit, label) = match.destructured
    val kind = unit.first().lowercaseChar()
    val word = value.lowercase(Locale.ROOT)
    val seconds = if (word == "meia" && kind == 'h') 1800L else {
        val amount = value.toLongOrNull() ?: timerNumbers[word] ?: timerCompoundNumber(word) ?: return null
        amount * when (kind) { 'h' -> 3600L; 'm' -> 60L; else -> 1L }
    }
    if (seconds !in 1..(OrionCreateTimerPreparer.MAX_DURATION_MILLIS / 1000)) return null
    return validatedDraftField(label.ifBlank { "Timer" }, OrionCreateTimerPreparer.MAX_TITLE_UTF8_BYTES)
        ?.let { OrionWrittenDraft.Timer(it, seconds) }
}

private fun timerCompoundNumber(words: String): Long? {
    val parts = words.split(" e ", limit = 2)
    if (parts.size != 2) return null
    val tens = timerNumbers[parts[0]]?.takeIf { it >= 20 && it % 10L == 0L } ?: return null
    return timerNumbers[parts[1]]?.takeIf { it < 10 }?.let { tens + it }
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
    parseDialogueCreation(text)?.let { return it }
    parseMemoryDraft(text)?.let { return it }
    return null
}
