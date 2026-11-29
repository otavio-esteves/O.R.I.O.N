package network.orion.app.timers

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import network.orion.app.MainActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import network.orion.core.commands.timers.*
import network.orion.core.orchestrator.timers.*
import network.orion.core.queries.timers.*
import network.orion.feature.timers.TimersScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionTimerScreenTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun timerUiShowsExactDurationBeforeSendingSeparateHumanConfirmation() {
        val port=FakeGateway()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { MaterialTheme { TimersScreen(port) } }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Nome do timer").performTextInput("Preparar café")
        compose.onNodeWithText("Duração em segundos").performTextClearance()
        compose.onNodeWithText("Duração em segundos").performTextInput("30")
        compose.onNodeWithText("Revisar timer").performClick()
        compose.waitUntil { port.last!=null }
        assertEquals(30_000L,port.last!!.durationMillis)
        assertEquals(0,port.confirmations)
        compose.onNodeWithText("Duração: 30 segundos").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
        compose.waitUntil { port.confirmations==1 }
        compose.onNodeWithText("Alertas em segundo plano ainda não estão disponíveis.",substring=true).assertExists()
    }
    @Test fun restoredFractionalSecondDurationIsDisplayedExactlyBeforeConsent() {
        val port=FakeGateway().apply { last=CreateTimer(UUID.randomUUID(),"Dose",1,UUID.randomUUID(),UUID.randomUUID()) }
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { MaterialTheme { TimersScreen(port) } }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Duração: 1 ms").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Duração: 0 segundos").assertDoesNotExist()
        assertEquals(0,port.confirmations)
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
        compose.waitUntil { port.confirmations==1 }
    }
    @Test fun cancellationIsBoundToItsTimerAndWaitsForTheCheckmark() {
        val id = UUID.randomUUID()
        val action = UUID.randomUUID()
        val row = TimerSummary(id, "Passagem de som", TimerState.ACTIVE, 2, TimerContentState.READABLE,
            30000, 22000, TimerClockBasis.MONOTONIC)
        val port = object : TimerGateway by FakeGateway() {
            var asked = false
            var confirmed: Pair<UUID, Long>? = null
            override suspend fun list(request: GetTimers) = TimerPage(listOf(row), null)
            override suspend fun change(command: TimerStatusCommand): TimerStatusResult {
                assertEquals(id, command.timerId)
                assertEquals(row.version, command.expectedVersion)
                asked = true
                return TimerStatusResult.QUEUED
            }
            override suspend fun pending() = if (asked)
                listOf(TimerConfirmation(action, 5, TimerOperation.CANCEL, row.title, row.durationMillis, id))
                else emptyList()
            override suspend fun confirm(actionId: UUID, displayedVersion: Long): TimerOperationOutcome {
                confirmed = actionId to displayedVersion
                asked = false
                return TimerOperationOutcome.APPLIED
            }
        }
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { MaterialTheme { TimersScreen(port) } }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Cancelar timer"))
        compose.onNodeWithText("Cancelar timer").performClick()
        val approval = hasContentDescription("Confirmar cancelamento") and
            hasAnyAncestor(hasTestTag("orion_timer_row") and hasAnyDescendant(hasText(row.title!!)))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(approval)
        compose.onNodeWithText("Certeza?").assertExists()
        compose.runOnIdle { assertNull(port.confirmed) }
        compose.onNode(approval).performClick()
        compose.runOnIdle { assertEquals(action to 5L, port.confirmed) }
    }
    private class FakeGateway:TimerGateway {
        @Volatile var last:CreateTimer?=null
        @Volatile var confirmations=0
        private val id=UUID.randomUUID()
        override suspend fun create(command:CreateTimer):CreateTimerResult { last=command;return CreateTimerResult.QUEUED }
        override suspend fun change(command:TimerStatusCommand)=TimerStatusResult.UNAVAILABLE
        override suspend fun list(request:GetTimers)=TimerPage(emptyList(),null)
        override suspend fun status(request:GetTimerStatus):TimerSummary?=null
        override suspend fun pending()=last?.let { listOf(TimerConfirmation(id,1,TimerOperation.CREATE,it.title,it.durationMillis)) } ?: emptyList()
        override suspend fun confirm(actionId:UUID,displayedVersion:Long):TimerOperationOutcome { confirmations++;last=null;return TimerOperationOutcome.APPLIED }
        override suspend fun dismiss(actionId:UUID,displayedVersion:Long)=TimerOperationOutcome.UNAVAILABLE
        override suspend fun processPending()=0
    }
}
