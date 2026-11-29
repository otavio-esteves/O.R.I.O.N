package network.orion.app.tasks

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.util.UUID
import network.orion.app.MainActivity
import network.orion.app.OrionApplication
import network.orion.app.openOrionDestination
import org.junit.Rule
import org.junit.Test

class OrionTaskScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.activity.hasWindowFocus() && compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun create(title: String, recreate: Boolean = false) {
        compose.openOrionDestination("Tarefas")
        val create = hasText("Criar tarefa") and hasClickAction()
        compose.onNodeWithTag("orion_archive").performScrollToNode(create)
        compose.onNode(create).performClick()
        compose.onNodeWithContentDescription("Tarefa").performTextInput(title)
        compose.onNodeWithTag("orion_command_submit").performScrollTo().performClick()
        waitFor(hasTestTag("orion_bound_summary"))
        compose.onNodeWithTag("orion_bound_summary").assertTextEquals(title)
        compose.onNodeWithTag("orion_archive_detail").assertDoesNotExist()
        if (recreate) {
            compose.activityRule.scenario.recreate()
            waitFor(hasTestTag("orion_bound_summary"))
            compose.onNodeWithTag("orion_bound_summary").assertTextEquals(title)
        }
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
        waitFor(hasTestTag("orion_archive_detail") and hasAnyDescendant(hasText(title)))
    }

    private fun detailAction(label: String) {
        val match = (hasText(label) or hasContentDescription(label)) and hasClickAction()
        compose.onNodeWithTag("orion_archive_detail").performScrollToNode(match)
        waitFor(match and isEnabled())
        compose.onNode(match and isEnabled()).performClick()
    }

    @Test fun taskRequiresExplicitConfirmationAndSurvivesRecreationBeforeCompletion() {
        compose.waitUntil(30_000) {
            checkNotNull((compose.activity.application as OrionApplication).mainRuntime).taskStartupBarrier.isOpen()
        }
        val first = "Revisão UI ${UUID.randomUUID()}"
        create(first, recreate = true)
        detailAction("Marcar como concluída")
        waitFor(hasContentDescription("Confirmar conclusão"))
        // Leave the detail before deciding. The Archive must recover the selected
        // pending operation beside the still-open record with the same title.
        compose.openOrionDestination("Tarefas")
        val pending = hasText(first) and hasText("Concluir tarefa") and hasClickAction()
        waitFor(pending)
        compose.onNodeWithContentDescription(first).assertIsOff()
        compose.onNode(pending).performClick()
        compose.onNodeWithText("Confirmar").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Alteração concluída.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Fechar").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription(first) and isOn()).fetchSemanticsNodes().isNotEmpty()
        }
        create("Cancelar UI ${UUID.randomUUID()}")
        detailAction("Cancelar tarefa")
        waitFor(hasText("Certeza?"))
        detailAction("Descartar pedido")
        waitFor(hasText("Pedido descartado."))
        detailAction("Cancelar tarefa")
        waitFor(hasText("Certeza?"))
        detailAction("Confirmar cancelamento")
        waitFor(hasText("Tarefa cancelada."))
    }
}
