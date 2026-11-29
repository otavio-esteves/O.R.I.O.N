package network.orion.app.chat

import android.Manifest
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import network.orion.app.openOrionDestination
import network.orion.app.reminderdelivery.OrionReminderDeliveryPolicy
import network.orion.core.actions.ActionStatus
import network.orion.core.queries.reminders.ReminderAlertState
import network.orion.data.actions.ActionReadResult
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
        fun waitForReminderScreen() {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("orion_reminders").fetchSemanticsNodes().singleOrNull()?.config
                    ?.getOrNull(SemanticsProperties.StateDescription) == "Lembretes atualizados"
            }
        }
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        val app = compose.activity.application
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        send("Amanhã preciso ir ao mercado depois do trabalho")
        val question = hasText("Que horas você sai do trabalho", substring = true)
        compose.onNodeWithTag("orion_chat").performScrollToNode(question)
        compose.onNode(question).assertIsDisplayed()

        submit("às 18h")
        compose.onNodeWithTag("orion_reminders_editor").assertExists()
        compose.onNodeWithText("Ir ao mercado").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Escolher hora").performScrollTo().assertTextContains("18:00")
        val action = compose.onNodeWithTag("orion_command_submit")
        val kernel = checkNotNull(runtime.reminderKernel)
        val existing = runBlocking(Dispatchers.IO) { kernel.pending().map { it.display.actionId }.toSet() }
        action.performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("orion_bound_summary").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("orion_bound_summary").assertTextContains("Ir ao mercado", substring = true)
            .assertTextContains("18:00", substring = true)
        val reminderId = runBlocking(Dispatchers.IO) {
            checkNotNull(kernel.pending().single { it.display.actionId !in existing }.display.targetId)
        }
        action.performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Configurar aviso falado").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Configurar aviso falado").performClick()
        waitForReminderScreen()
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText("Ativar aviso falado"))
        compose.onNodeWithTag("orion_reminder_delivery_confirmation").assertDoesNotExist()
        compose.onNodeWithText("Ativar aviso falado").assertIsEnabled().performClick()
        waitForReminderScreen()
        val phrase = "Lembrete das 18h. Ir ao mercado"
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText("“$phrase”"))
        compose.onNodeWithText("“$phrase”").assertIsDisplayed()
        val saved = runBlocking(Dispatchers.IO) { checkNotNull(kernel.query.find(reminderId)) }
        assertEquals(ReminderAlertState.DISABLED, saved.alertState)
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText("Confirmar alerta único"))
        compose.onNodeWithText("Confirmar alerta único").assertIsEnabled().performClick()
        compose.waitUntil(15_000) {
            runBlocking(Dispatchers.IO) {
                kernel.query.find(reminderId)?.alertState in setOf(
                    ReminderAlertState.AWAITING_SCHEDULE,
                    ReminderAlertState.SCHEDULED)
            }
        }
        runBlocking(Dispatchers.IO) {
            val (actionId, generation) = SQLiteDatabase.openDatabase(
                app.getDatabasePath("orion.db").path, null, SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                db.rawQuery("SELECT deliveryActionId, fireGeneration FROM orion_reminders WHERE reminderId = ?",
                    arrayOf(reminderId.toString())).use { row ->
                    assertTrue(row.moveToFirst())
                    UUID.fromString(row.getString(0)) to row.getLong(1)
                }
            }
            val bound = (kernel.actions.read(actionId) as ActionReadResult.Ready).action
            assertEquals(actionId, bound.confirmation?.actionId)
            assertEquals(ActionStatus.CONFIRMED, bound.status)
            assertEquals("reminder/$reminderId", bound.request.normalizedTarget)
            assertEquals(phrase, OrionReminderDeliveryPolicy.boundSpokenText(
                reminderId, generation, saved.scheduledAt, bound.request.canonicalNormalizedArguments))
        }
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
