package network.orion.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import network.orion.core.queries.timers.GetTimers
import org.junit.Rule
import org.junit.Test

class OrionWrittenRequestFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun chatStartsTimerDirectlyAndItsArchiveDetailCanCancelIt() {
        val title = "Ensaio ${UUID.randomUUID().toString().take(8)}"
        val runtime = checkNotNull((compose.activity.application as OrionApplication).mainRuntime)
        compose.waitUntil(30_000) { runtime.taskStartupBarrier.isOpen() && compose.activity.hasWindowFocus() }
        compose.openOrionDestination("Chat")
        val input = hasTestTag("orion_chat_input") and isEnabled()
        compose.waitUntil(30_000) { compose.onAllNodes(input).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(input).performTextInput("Timer de cinco minutos para $title")
        val send = hasContentDescription("Enviar mensagem") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(send).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(send).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
        compose.waitUntil(15_000) {
            runBlocking(Dispatchers.IO) { runtime.timerKernel!!.query.get(GetTimers()).items.any { it.title == title } }
        }
        compose.onNodeWithTag("orion_chat").performScrollToNode(hasText("Timer “$title” iniciado."))
        compose.onNodeWithTag("orion_bound_summary").assertDoesNotExist()
        compose.openOrionDestination("Timers")
        val timer = hasText(title) and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(timer).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(timer).performClick()

        val detail = hasTestTag("orion_archive_detail") and hasAnyDescendant(hasText(title))
        compose.waitUntil(15_000) { compose.onAllNodes(detail).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(detail).performScrollToNode(hasText("Cancelar timer"))
        compose.onNodeWithText("Cancelar timer").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Certeza?").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Confirmar cancelamento").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Cancelado").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Ver arquivo").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(title) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    }
}
