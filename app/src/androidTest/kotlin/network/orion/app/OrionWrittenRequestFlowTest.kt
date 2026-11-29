package network.orion.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.UUID
import org.junit.Rule
import org.junit.Test

class OrionWrittenRequestFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun timerCanBeEditedConfirmedAndCancelledFromItsArchiveDetail() {
        val title = "Ensaio ${UUID.randomUUID().toString().take(8)}"
        compose.openOrionDestination("Chat")
        val input = hasTestTag("orion_chat_input") and isEnabled()
        compose.waitUntil(30_000) { compose.onAllNodes(input).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(input).performTextInput("Timer de 5 minutos para testar a interface")
        val send = hasContentDescription("Enviar mensagem") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(send).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(send).performClick()
        val titleInput = hasSetTextAction() and hasContentDescription("Nome do timer")
        compose.waitUntil(15_000) { compose.onAllNodes(titleInput).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(titleInput).assert(hasText("testar a interface")).performTextReplacement(title)
        compose.onNodeWithContentDescription("Minutos").assert(hasText("5")).performTextReplacement("10")
        compose.onNodeWithTag("orion_bound_summary").assertDoesNotExist()
        compose.onNodeWithText("Confirmar timer").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("orion_bound_summary").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("orion_bound_summary").assertTextContains(title, substring = true)
            .assertTextContains("00:10:00", substring = true)
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()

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
