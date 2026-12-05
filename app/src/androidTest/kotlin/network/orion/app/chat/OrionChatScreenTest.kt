package network.orion.app.chat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import network.orion.app.openOrionDestination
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
import network.orion.core.queries.memories.GetMemories
import network.orion.core.model.OrionMemoryOrigin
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
    private fun grantNotificationPermission() {
        val app = compose.activity.application
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @Test fun colloquialMeetingInChatAsksForItsPeriodAndShowsTheSavedNotice() {
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        grantNotificationPermission()
        val zone = java.time.ZoneId.systemDefault()
        val tomorrow = java.time.LocalDate.now(zone).plusDays(1)
        val meeting = tomorrow.atTime(14, 30).atZone(zone).toInstant()
        val notice = network.orion.app.reminderdelivery.OrionForegroundNotice(meeting, zone, 10,
            network.orion.app.voice.OrionAmbientCommitment.Kind.MEETING)
        val kernel = checkNotNull(runtime.reminderKernel)
        send("Tenho uma reunião duas e meia amanhã")
        scroll("Sua reunião é às 02:30 ou às 14:30?")
        send("Da tarde.")
        val reply = "Vou te lembrar amanhã às 14:20 da reunião das 14:30."
        scroll(reply)
        compose.onNodeWithText(reply).assertIsDisplayed()
        val saved = runBlocking(Dispatchers.IO) { checkNotNull(kernel.query.find(notice.id)) }
        assertEquals(notice.due, saved.scheduledAt)
        assertEquals(zone.id, saved.zoneId)
        assertEquals("Reunião às 14:30", saved.title)
        assertTrue(saved.alertState in setOf(ReminderAlertState.AWAITING_SCHEDULE, ReminderAlertState.SCHEDULED))
        send("Tenho uma reunião amanhã às 14:30?")
        val format = java.time.format.DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm").withZone(zone)
        val answer = "Há um aviso automático em Lembretes para a reunião de ${format.format(meeting)}. O horário do aviso é ${format.format(notice.due)}."
        scroll(answer)
        compose.onNodeWithText(answer).assertIsDisplayed()
        assertEquals(saved.createdAt, runBlocking(Dispatchers.IO) { kernel.query.find(notice.id)?.createdAt })
    }

    @Test fun rememberingAPreferenceOpensTheEditorAndPersistsOnlyAfterConfirmation() {
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        val content = "prefiro café sem açúcar no projeto ${UUID.randomUUID()}."
        val memories = checkNotNull(runtime.memoryKernel).query
        fun saved() = runBlocking(Dispatchers.IO) { memories.get(GetMemories(limit = 100)).items.singleOrNull { it.content == content } }
        submit("Orion, lembra que $content")
        compose.onNodeWithTag("orion_memories_editor").assertExists()
        compose.onNode(hasSetTextAction() and hasText(content)).assertExists()
        assertNull(saved())
        compose.onNodeWithTag("orion_command_submit").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("orion_bound_summary").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("orion_bound_summary").assert(hasText(content, substring = true))
        assertNull(saved())
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
        compose.waitUntil(15_000) { saved() != null }
        assertEquals(OrionMemoryOrigin.USER_DECLARED, checkNotNull(saved()).provenance.origin)
    }
    @Test fun afterWorkErrandAsksForTimeAndSchedulesInChat() {
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        grantNotificationPermission()
        send("Amanhã preciso ir ao mercado depois do trabalho")
        val question = hasText("Que horas você sai do trabalho", substring = true)
        compose.onNodeWithTag("orion_chat").performScrollToNode(question)
        compose.onNode(question).assertIsDisplayed()

        send("às 18h")
        val reply = "Vou te lembrar amanhã às 17:50 de ir ao mercado."
        scroll(reply)
        compose.onNodeWithText(reply).assertIsDisplayed()
        compose.onNodeWithTag("orion_reminders_editor").assertDoesNotExist()
        val zone = java.time.ZoneId.systemDefault()
        val departure = java.time.LocalDate.now(zone).plusDays(1).atTime(18, 0).atZone(zone).toInstant()
        val notice = network.orion.app.reminderdelivery.OrionForegroundNotice(departure, zone, 10,
            network.orion.app.voice.OrionAmbientCommitment.Kind.GROCERIES)
        val kernel = checkNotNull(runtime.reminderKernel)
        val saved = runBlocking(Dispatchers.IO) { checkNotNull(kernel.query.find(notice.id)) }
        assertEquals(notice.due, saved.scheduledAt)
        assertTrue(saved.alertState in setOf(ReminderAlertState.AWAITING_SCHEDULE, ReminderAlertState.SCHEDULED))
        val bound = runBlocking(Dispatchers.IO) { (kernel.actions.read(notice.id) as ActionReadResult.Ready).action }
        assertEquals(ActionStatus.CONFIRMED, bound.status)
        assertFalse(bound.requiresConfirmation)
    }
    @Test fun afterWorkNoticeFiresOnceWithThePhysicalScreenOff() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("orionWorkdayScreenOff") == "true")
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        val app = compose.activity.application
        val zone = java.time.ZoneId.systemDefault()
        val power = app.getSystemService(android.os.PowerManager::class.java)
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        assertTrue(manager.areNotificationsEnabled())
        compose.openOrionDestination("Chat")
        send("Devo ir ao mercado após o trabalho")
        scroll("Que horas você sai do trabalho?")
        val due = java.time.Instant.now().plusSeconds(115).truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
        val notice = network.orion.app.reminderdelivery.OrionForegroundNotice(due.plusSeconds(600), zone, 10,
            network.orion.app.voice.OrionAmbientCommitment.Kind.GROCERIES)
        val kernel = checkNotNull(runtime.reminderKernel)
        fun row() = runBlocking(Dispatchers.IO) { kernel.query.find(notice.id) }
        assertNull("Test occurrence already exists", row())
        val hour = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        send("Saio às " + hour.format(notice.eventAt))
        scroll(notice.message(java.time.Instant.now()))
        assertEquals(due, row()?.scheduledAt)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun key(name: String) = automation.executeShellCommand("input keyevent $name").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        try {
            key("KEYCODE_SLEEP")
            compose.waitUntil(5_000) { !power.isInteractive }
            val wait = kotlin.time.TimeSource.Monotonic.markNow()
            while (wait.elapsedNow().inWholeSeconds < 125 && row()?.state != network.orion.core.queries.reminders.ReminderState.FIRED) {
                assertFalse("Screen woke before delivery", power.isInteractive)
                Thread.sleep(250)
            }
            assertFalse(power.isInteractive)
            assertEquals(network.orion.core.queries.reminders.ReminderState.FIRED, row()?.state)
            android.database.sqlite.SQLiteDatabase.openDatabase(app.getDatabasePath("orion.db").path, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT eventType FROM orion_domain_event_outbox WHERE aggregateId=? AND correlationId=? " +
                    "AND eventType IN ('REMINDER_SPOKEN','REMINDER_SPEECH_FALLBACK','REMINDER_SPEECH_SUPPRESSED')",
                    arrayOf(notice.id.toString(), notice.id.toString())).use { cursor ->
                    assertTrue("Missing delivery outcome", cursor.moveToFirst())
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                        putString("screenOffDelivery", cursor.getString(0))
                        putLong("observedDelayMs", java.time.Duration.between(due, java.time.Instant.now()).toMillis())
                    })
                    assertFalse("Duplicate delivery", cursor.moveToNext())
                }
            }
        } finally {
            manager.activeNotifications.filter { it.tag == notice.id.toString() }.forEach { manager.cancel(it.tag, it.id) }
            key("KEYCODE_WAKEUP")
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
