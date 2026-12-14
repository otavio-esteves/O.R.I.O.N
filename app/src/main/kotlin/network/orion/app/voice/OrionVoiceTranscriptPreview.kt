package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import network.orion.app.chat.OrionWrittenDraft
import network.orion.app.chat.parseMemoryDraft
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.model.OrionMemoryOrigin
import network.orion.core.orchestrator.chat.OrionChatTurn

/** Delivers the final transcript only to the foreground screen that started the session. */
internal class OrionVoiceTranscriptPreview {
    private class Registration(
        val sessionId: UUID,
        val output: MutableStateFlow<String?>,
        val reminder: MutableStateFlow<OrionSpokenReminder?>?,
        val dialogue: OrionReminderDialogue,
        val conversation: List<OrionChatTurn>?,
        val memory: MutableStateFlow<OrionWrittenDraft.Memory?>?,
    ) {
        var requestedTime = false
        var completed: List<OrionChatTurn>? = null
    }
    private var active: Registration? = null

    @Synchronized fun watch(
        sessionId: UUID,
        output: MutableStateFlow<String?>,
        reminder: MutableStateFlow<OrionSpokenReminder?>? = null,
        dialogue: OrionReminderDialogue = OrionReminderDialogue(),
        conversation: List<OrionChatTurn>? = null,
        memory: MutableStateFlow<OrionWrittenDraft.Memory?>? = null,
    ) {
        active = Registration(sessionId, output, reminder, dialogue, conversation?.takeLast(MAX_HISTORY), memory)
    }

    @Synchronized fun conversationBefore(sessionId: UUID): List<OrionChatTurn> =
        active?.takeIf { it.sessionId == sessionId }?.conversation.orEmpty()

    @Synchronized fun stageExchange(sessionId: UUID, question: String, answer: String, answerOrigin: OrionMemoryOrigin) {
        val current = active?.takeIf { it.sessionId == sessionId && it.completed == null } ?: return
        val previous = current.conversation ?: return
        current.completed = previous.takeLast(MAX_HISTORY - 2) + listOf(
            OrionChatTurn(UUID.randomUUID(), true, question),
            OrionChatTurn(UUID.randomUUID(), false, answer, origin = answerOrigin),
        )
    }

    @Synchronized fun conversationAfter(sessionId: UUID): List<OrionChatTurn> {
        val current = active?.takeIf { it.sessionId == sessionId } ?: return emptyList()
        return current.completed ?: current.conversation.orEmpty()
    }

    @Synchronized fun publish(request: VoiceUtteranceRequest) {
        val current = active ?: return
        if (request.isFinalTranscript && request.sessionId == current.sessionId) {
            current.output.compareAndSet(null, request.text)
        }
    }

    @Synchronized fun stop(sessionId: UUID) {
        if (active?.sessionId == sessionId) active = null
    }

    @Synchronized fun watchesReminders(sessionId: UUID): Boolean =
        active?.takeIf { it.sessionId == sessionId }?.reminder != null

    fun interpretReminder(sessionId: UUID, text: String, capturedAt: Instant, zone: ZoneId): OrionReminderTurn? =
        inspectReminder(sessionId, text, capturedAt, zone)?.also { it.accept() }?.turn

    class ReminderReading(val turn: OrionReminderTurn?, val accept: () -> Unit)

    @Synchronized fun inspectReminder(sessionId: UUID, text: String, capturedAt: Instant, zone: ZoneId): ReminderReading? {
        val current = active?.takeIf { it.sessionId == sessionId && it.reminder != null } ?: return null
        val fork = current.dialogue.fork()
        val turn = fork.interpretSpoken(text, capturedAt, zone)
        return ReminderReading(turn) {
            synchronized(this) {
                if (active === current) {
                    current.dialogue.accept(fork)
                    current.requestedTime = turn is OrionReminderQuestion
                }
            }
        }
    }

    @Synchronized fun expectsTimeAnswer(sessionId: UUID): Boolean =
        active?.takeIf { it.sessionId == sessionId }?.requestedTime == true

    @Synchronized fun publishReminder(sessionId: UUID, request: OrionSpokenReminder): Boolean {
        val output = active?.takeIf { it.sessionId == sessionId }?.reminder ?: return false
        return output.compareAndSet(null, request) || output.value == request
    }

    @Synchronized fun offerMemory(sessionId: UUID, text: String): String? {
        val output = active?.takeIf { it.sessionId == sessionId }?.memory ?: return null
        val draft = parseMemoryDraft(text) ?: return null
        return if (output.compareAndSet(null, draft) || output.value?.content == draft.content)
            "Revise o conteúdo em Memórias para guardá-lo."
        else "Já há uma memória para revisar nesta conversa."
    }

    private companion object { const val MAX_HISTORY = 8 }
}
