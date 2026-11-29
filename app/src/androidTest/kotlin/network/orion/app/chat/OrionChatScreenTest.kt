package network.orion.app.chat

import network.orion.app.openOrionDestination
import java.util.UUID
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import network.orion.app.MainActivity
import network.orion.app.OrionApplication
import network.orion.core.queries.tasks.GetTasks
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class OrionChatScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val runtime get() = checkNotNull((compose.activity.application as OrionApplication).mainRuntime)
    private fun scroll(text: String) {
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasText(text))
    }
    private fun awaitChatIdle() {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("orion_chat").fetchSemanticsNodes().singleOrNull()?.config
            ?.getOrNull(SemanticsProperties.StateDescription) == "Chat disponível" }
    }
    private fun submit(text: String) {
        awaitChatIdle()
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasTestTag("orion_chat_input")); compose.onNodeWithTag("orion_chat_input").assertIsEnabled().performTextReplacement(text)
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasContentDescription("Enviar mensagem"))
        compose.onNodeWithContentDescription("Enviar mensagem").assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { assertTrue(it()) }
    }
    private fun send(text: String) {
        submit(text)
        // Observe this submission rather than an idle snapshot from the previous request.
        scroll(text)
        compose.onNode(hasText(text, substring = false) and !hasSetTextAction()).assertIsDisplayed()
        awaitChatIdle()
    }
    @Test fun afterWorkErrandAsksForTheTimeAndOpensSpokenAlertSetupForTheConfirmedReminder() {
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        send("Amanhã preciso ir ao mercado depois do trabalho")
        val question = hasText("Que horas você sai do trabalho", substring = true)
        compose.onNodeWithTag("orion_chat").performScrollToNode(question)
        compose.onNode(question).assertIsDisplayed()

        submit("às 18h")
        compose.onNodeWithTag("orion_reminders_editor").assertExists()
        compose.onNodeWithText("Ir ao mercado").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Escolher hora").performScrollTo().assertTextContains("18:00")
        val action = compose.onNodeWithTag("orion_command_submit")
        action.performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("orion_bound_summary").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("orion_bound_summary").assertTextContains("Ir ao mercado", substring = true)
            .assertTextContains("18:00", substring = true)
        action.performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Configurar aviso falado").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Configurar aviso falado").performClick()
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText("Ativar aviso falado"))
        compose.onNodeWithText("Ativar aviso falado").assertIsEnabled()
        compose.onNodeWithTag("orion_reminder_delivery_confirmation").assertDoesNotExist()
    }
    @Test fun rejectedTaskDraftRemainsEditableAndCanBeCorrected() {
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        awaitChatIdle()
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasTestTag("orion_chat_input"))
        compose.onNodeWithTag("orion_chat_input").performTextReplacement("criar tarefa:")
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasContentDescription("Enviar mensagem"))
        compose.onNodeWithContentDescription("Enviar mensagem").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasTestTag("orion_chat_input"))
        compose.onNodeWithTag("orion_chat_input").assert(SemanticsMatcher("Exact rejected draft") {
            it.config.getOrNull(SemanticsProperties.EditableText)?.text == "criar tarefa:"
        }).assertIsEnabled()
        scroll("Informe o título da tarefa.")
        compose.onNodeWithText("Informe o título da tarefa.").assertIsDisplayed()
        compose.onAllNodes(hasText("criar tarefa:", substring = false) and !hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasTestTag("orion_chat_input")); compose.onNodeWithTag("orion_chat_input").performTextReplacement("bateria")
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasContentDescription("Enviar mensagem"))
        compose.onNodeWithContentDescription("Enviar mensagem").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasTestTag("orion_chat_input")); compose.onNodeWithTag("orion_chat_input").assert(SemanticsMatcher("Empty admitted draft") {
            it.config.getOrNull(SemanticsProperties.EditableText)?.text == ""
        })
        scroll("bateria"); compose.onNode(hasText("bateria", substring = false) and !hasSetTextAction()).assertIsDisplayed()
    }
    @Test fun actualChatFastPathsAndDurableExactConfirmationWorkWithoutCortex() {
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        compose.waitForIdle()
        val title = "Chat F6 " + UUID.randomUUID()
        send("bateria")
        scroll("Cortex: Sob demanda")
        send("criar tarefa: $title")
        val before = runBlocking(Dispatchers.IO) { runtime.taskKernel!!.query.get(GetTasks()).items }
        assertFalse(before.any { it.title == title })
        scroll("Confirmar criação"); compose.onNodeWithText("Confirmar criação").performClick()
        compose.waitUntil(15_000) {
            runBlocking(Dispatchers.IO) { runtime.taskKernel!!.query.get(GetTasks()).items.any { it.title == title } }
        }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) { runtime.taskStartupBarrier.isOpen() && compose.onAllNodesWithTag("orion_chat").fetchSemanticsNodes().size == 1 }
        send("minhas tarefas")
        assertEquals(1, runBlocking(Dispatchers.IO) { runtime.taskKernel!!.query.get(GetTasks()).items.count { it.title == title } })
        send("Olá, pode conversar?")
        scroll("Cortex: Indisponível")
        val retry = "Tentar inferência novamente"
        scroll(retry)
        compose.onNodeWithText(retry).assertIsEnabled()
        scroll("Atualizar pedidos")
        compose.onNodeWithText("Atualizar pedidos").performClick()
        awaitChatIdle()
        scroll(retry)
        compose.onNodeWithText(retry).assertIsEnabled()
        compose.onNodeWithText("Início", useUnmergedTree = true).performClick()
        compose.openOrionDestination("Chat")
        awaitChatIdle()
        scroll(retry)
        compose.onNodeWithText(retry).assertIsEnabled()
        send("bateria")
    }
}
