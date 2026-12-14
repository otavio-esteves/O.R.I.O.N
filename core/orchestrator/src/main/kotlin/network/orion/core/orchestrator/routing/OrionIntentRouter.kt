package network.orion.core.orchestrator.routing

import java.util.Locale
import java.util.UUID
import network.orion.core.commands.tasks.CreateTask
import network.orion.core.commands.tasks.CreateTaskPreparation
import network.orion.core.commands.tasks.CreateTaskRejection
import network.orion.core.commands.tasks.OrionCreateTaskPreparer
import network.orion.core.commands.tasks.ValidatedCreateTask
import network.orion.core.model.OrionIntent
import network.orion.core.orchestrator.chat.OrionChatInputPolicy
import network.orion.core.orchestrator.chat.OrionChatInputError
import network.orion.core.queries.device.GetDeviceInformation
import network.orion.core.queries.tasks.GetTasks
import network.orion.core.skills.metadata.device.OrionDeviceDescriptors
import network.orion.core.skills.metadata.tasks.OrionCreateTaskDescriptor

/** Producer metadata only. A source label is never user presence, policy or execution authority. */
enum class OrionRoutingSource { UI_TEXT, EXTERNAL_CONTENT, VOICE_FINAL }

private val assistantAddress = Regex("""^[oó]rion[,.!]? +""", RegexOption.IGNORE_CASE)

/** Remove a leading vocative from an interactive request after validating the original text. */
fun withoutOrionAddress(text: String): String = text.trimStart().replaceFirst(assistantAddress, "")

// Only a contiguous opening can precede a command. Never scan past other words,
// question marks or quotes, and never rewrite the arguments or confirmation replies.
// A lone "então" can be a misheard "não". Do not drop it as an opening.
private val opening = Regex(
    """(?:[oó]rion|oi|ol[áa]|ei|ah(?:,? +ent[ãa]o)?|ahn|hum|p[oô]|poxa|putz|caramba|cara|mano|nossa|meu deus|""" +
        """tipo assim|porra|caralho|cacete|merda|droga|puta merda|puta que pariu)[,.!…]* +""",
    RegexOption.IGNORE_CASE,
)

fun withoutConversationalOpening(text: String): String {
    val phrase = text.trimStart()
    var start = 0
    while (start < phrase.length) {
        val match = opening.matchAt(phrase, start) ?: break
        start = match.range.last + 1
    }
    return phrase.substring(start)
}

private val please = Regex("""^por favor,? +""", RegexOption.IGNORE_CASE)
private val politeModal = Regex("""^(?:voc[êe] )?(?:pode|poderia) +(?=(?:adicionar|colocar|incluir|criar|registrar|guardar|anotar|memorizar|lembrar) )""", RegexOption.IGNORE_CASE)
private val finalQuestionMark = Regex("""\?(?= *$)""")

/** A polite request can have one final question mark after a concrete requested operation. */
fun explicitRequestBody(text: String): String? {
    if (OrionChatInputPolicy.validate(text) != null) return null
    val phrase = withoutConversationalOpening(text).replaceFirst(please, "")
    val modal = politeModal.find(phrase)
    val body = if (modal == null) phrase else phrase.substring(modal.value.length).replace(finalQuestionMark, "")
    return body.takeUnless { '?' in it }
}

/** Retain inputId across replay; a new explicit request gets a new inputId. Never persist raw text here. */
class OrionRoutingInput(
    val text: String,
    val inputId: UUID,
    val correlationId: UUID,
    val source: OrionRoutingSource,
    val isFinal: Boolean,
) {
    override fun toString() = "OrionRoutingInput(<redacted>)"
}

enum class OrionRoutingClarification { EMPTY_INPUT, MISSING_TASK_TITLE }
enum class OrionRoutingRejection {
    UNTRUSTED_SOURCE, INPUT_TOO_LARGE, INVALID_UNICODE, INVALID_CHARACTER, INVALID_TASK_ARGUMENTS,
}

/** In-memory interpretation only. No result dispatches a query/command, authorizes a Skill or starts Cortex. */
sealed interface OrionIntentRoute {
    class TaskList(val intent: OrionIntent<GetTasks>) : OrionIntentRoute {
        override fun toString() = "OrionIntentRoute.TaskList(<redacted>)"
    }
    class TaskCreation(val intent: OrionIntent<ValidatedCreateTask>) : OrionIntentRoute {
        override fun toString() = "OrionIntentRoute.TaskCreation(<redacted>)"
    }
    class BatteryQuery(val intent: OrionIntent<GetDeviceInformation>) : OrionIntentRoute {
        override fun toString() = "OrionIntentRoute.BatteryQuery(<redacted>)"
    }
    class CognitiveCandidate(val intent: OrionIntent<Unit>) : OrionIntentRoute {
        val correlationId: UUID get() = intent.correlationId
        override fun toString() = "OrionIntentRoute.CognitiveCandidate(<redacted>)"
    }
    class AwaitingFinalInput(val correlationId: UUID) : OrionIntentRoute {
        override fun toString() = "OrionIntentRoute.AwaitingFinalInput(<redacted>)"
    }
    class Clarification(val reason: OrionRoutingClarification, val correlationId: UUID) : OrionIntentRoute {
        override fun toString() = "OrionIntentRoute.Clarification(reason=$reason)"
    }
    class Rejected(val reason: OrionRoutingRejection, val correlationId: UUID,
        val taskRejection: CreateTaskRejection? = null) : OrionIntentRoute {
        override fun toString() = "OrionIntentRoute.Rejected(reason=$reason)"
    }
}

/**
 * Closed, bounded task/battery grammar. Unmatched trusted final text is a cognitive intent.
 * All text after `criar tarefa:` is one literal title. Schema validation is reused
 * from core:commands; no authorization/confirmation field is accepted from text.
 *
 * The trusted chat adapter submits through the existing gateway/ingress,
 * obtains policy/capability/permission decisions and binds human confirmation.
 * CognitiveCandidate means no deterministic match, not ResourceGovernor approval
 * or permission to bind/load/infer. Partial and external input cannot select it.
 */
class OrionIntentRouter {
    fun route(input: OrionRoutingInput): OrionIntentRoute {
        fun rejected(reason: OrionRoutingRejection) = OrionIntentRoute.Rejected(reason, input.correlationId)
        if (input.source == OrionRoutingSource.EXTERNAL_CONTENT) return rejected(OrionRoutingRejection.UNTRUSTED_SOURCE)
        if (!input.isFinal) return OrionIntentRoute.AwaitingFinalInput(input.correlationId)
        OrionChatInputPolicy.validate(input.text)?.let { failure ->
            return when (failure) {
                OrionChatInputError.EMPTY_INPUT -> OrionIntentRoute.Clarification(OrionRoutingClarification.EMPTY_INPUT, input.correlationId)
                OrionChatInputError.INPUT_TOO_LARGE -> rejected(OrionRoutingRejection.INPUT_TOO_LARGE)
                OrionChatInputError.INVALID_UNICODE -> rejected(OrionRoutingRejection.INVALID_UNICODE)
                OrionChatInputError.INVALID_CHARACTER -> rejected(OrionRoutingRejection.INVALID_CHARACTER)
                else -> error("Raw input policy returned a domain rejection.")
            }
        }
        val request = withoutConversationalOpening(input.text)
        val text = request.trimEnd()
        val command = text.lowercase(Locale.ROOT)
        if (text.isEmpty()) return OrionIntentRoute.Clarification(OrionRoutingClarification.EMPTY_INPUT, input.correlationId)
        val query = queryExpression(command)
        if (query in TASK_LIST_ALIASES) {
            return OrionIntentRoute.TaskList(OrionIntent("task.list", 1.0, GetTasks(),
                input.source.name, false, input.correlationId))
        }
        if (query in BATTERY_ALIASES || input.source == OrionRoutingSource.VOICE_FINAL && query in SPOKEN_BATTERY_ALIASES) {
            return OrionIntentRoute.BatteryQuery(OrionIntent(OrionDeviceDescriptors.battery.name, 1.0,
                GetDeviceInformation, input.source.name, false, input.correlationId))
        }
        if (command == "criar tarefa") {
            return OrionIntentRoute.Clarification(OrionRoutingClarification.MISSING_TASK_TITLE, input.correlationId)
        }
        val colon = request.indexOf(':')
        val title = when {
            colon >= 0 && request.substring(0, colon).trim().lowercase(Locale.ROOT) == "criar tarefa" ->
                request.substring(colon + 1)
            input.source == OrionRoutingSource.VOICE_FINAL && command.startsWith("criar tarefa ") ->
                request.substring("criar tarefa ".length)
            input.source == OrionRoutingSource.VOICE_FINAL -> requestedTaskTitle(input.text)
            else -> null
        }
        if (title != null) {
            // Domain identity and idempotency key come from this same retained producer request.
            // This is not an ActionRequest identity, an inference ID or an authorization token.
            val prepared = OrionCreateTaskPreparer.prepare(CreateTask(input.inputId,
                title, input.inputId, input.correlationId))
            return when (prepared) {
                is CreateTaskPreparation.Ready -> OrionIntentRoute.TaskCreation(OrionIntent(
                    OrionCreateTaskDescriptor.value.name, 1.0, prepared.task, input.source.name, false, input.correlationId))
                is CreateTaskPreparation.Rejected -> if (prepared.reason == CreateTaskRejection.BLANK_TITLE)
                    OrionIntentRoute.Clarification(OrionRoutingClarification.MISSING_TASK_TITLE, input.correlationId)
                else OrionIntentRoute.Rejected(OrionRoutingRejection.INVALID_TASK_ARGUMENTS, input.correlationId, prepared.reason)
            }
        }
        return OrionIntentRoute.CognitiveCandidate(OrionIntent("cognitive.request", 0.0, Unit,
            input.source.name, true, input.correlationId))
    }

    /** Queries only: whole expression, Locale.ROOT case, runs of ASCII spaces and
     * at most one terminal '?' or '.', optionally preceded by ASCII spaces.
     * Never remove quotes, words, negation, filters or punctuation from task arguments.
     */
    private fun queryExpression(command: String): String {
        val expression = if (command.lastOrNull() in setOf('?', '.')) command.dropLast(1).trimEnd(' ') else command
        return ASCII_SPACES.replace(expression, " ")
    }
    companion object {
        const val MAX_INPUT_UTF8_BYTES = OrionChatInputPolicy.MAX_UTF8_BYTES
        private val createTask = Regex(
            """(?:cri[ea]|criar|adicion[ae]|adicionar|incluir|inclu[ai]|registr[ae]|registrar) (?:uma |a )?(?:nova )?tarefa(?: *: *| +(?:para |de )?)(.+)""",
            RegexOption.IGNORE_CASE,
        )
        private val addToTaskList = Regex(
            """(?:adicion[ae]|adicionar|coloca|coloque|colocar|inclu[ai]|incluir) (.+?) (?:[àa]|na) (?:minha )?lista de tarefas[.!]? *""",
            RegexOption.IGNORE_CASE,
        )

        /** Extracts a literal title for validation by the existing task flow. */
        fun requestedTaskTitle(text: String): String? {
            val phrase = explicitRequestBody(text) ?: return null
            val listItem = addToTaskList.matchEntire(phrase)
            if (listItem != null) return listItem.groupValues[1]
            return createTask.matchEntire(phrase)?.groupValues?.get(1)
        }
        private val ASCII_SPACES = Regex(" +")
        private val TASK_LIST_ALIASES = setOf("listar tarefas", "ver tarefas", "minhas tarefas", "quais são minhas tarefas")
        private val BATTERY_ALIASES = setOf("bateria", "consultar bateria", "como está a bateria")
        private val SPOKEN_BATTERY_ALIASES = setOf("a bateria", "como tá a bateria", "como está bateria",
            "qual a bateria", "qual é a bateria", "qual a carga da bateria", "qual é a carga da bateria",
            "qual é o nível da bateria", "qual o nível da bateria", "qual a porcentagem da bateria",
            "qual é a porcentagem da bateria", "quanto de bateria", "quanto de bateria eu tenho",
            "quanto tem de bateria", "quanto resta de bateria", "quanto está a bateria")
    }
}
