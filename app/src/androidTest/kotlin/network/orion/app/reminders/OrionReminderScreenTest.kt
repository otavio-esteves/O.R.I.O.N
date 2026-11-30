package network.orion.app.reminders

import android.view.WindowInsets
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.espresso.Espresso.closeSoftKeyboard
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import network.orion.app.MainActivity
import network.orion.app.OrionApplication
import network.orion.app.openOrionDestination
import network.orion.core.orchestrator.reminders.ReminderOperation
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class OrionReminderScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.activity.hasWindowFocus() && compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun currentPreview(title: String, operation: ReminderOperation): String {
        val runtime = checkNotNull((compose.activity.application as OrionApplication).mainRuntime)
        var display: String? = null
        compose.waitUntil(15_000) {
            display = runBlocking(Dispatchers.IO) {
                runtime.reminderKernel?.pending().orEmpty().map { it.display }
                    .singleOrNull { it.operation == operation && it.title?.startsWith("$title — ") == true }?.title
            }
            display != null
        }
        return checkNotNull(display)
    }

    private fun rowAction(label: String, tag: String = "orion_archive_detail") {
        val action = (hasText(label) or hasContentDescription(label)) and hasClickAction()
        compose.onNodeWithTag(tag).performScrollToNode(action)
        compose.onNode(action).performClick()
    }

    private fun create(title: String, recreate: Boolean = false): String {
        compose.openOrionDestination("Lembretes")
        rowAction("Criar lembrete", "orion_archive")
        compose.onNodeWithText("Usar intervalo em minutos").performScrollTo().performClick()
        val subject = compose.onNodeWithContentDescription("Assunto")
        subject.performTextInput(title)
        subject.assert(hasText(title))
        closeSoftKeyboard()
        compose.waitUntil(15_000) {
            val window = compose.activity.window
            window.decorView.hasWindowFocus() && window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
        }
        compose.onNodeWithTag("orion_command_submit").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        val display = currentPreview(title, ReminderOperation.CREATE)
        waitFor(hasTestTag("orion_bound_summary"))
        compose.onNodeWithTag("orion_bound_summary").assertTextEquals(display)
        compose.onNodeWithTag("orion_archive_detail").assertDoesNotExist()
        if (recreate) {
            compose.activityRule.scenario.recreate()
            waitFor(hasTestTag("orion_bound_summary"))
            compose.onNodeWithTag("orion_bound_summary").assertTextEquals(display)
        }
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
        waitFor(hasTestTag("orion_archive_detail") and hasAnyDescendant(hasText(title)))
        return display
    }

    @Test fun reminderRequiresExplicitConfirmationAndSurvivesRecreationBeforeCompletion() {
        compose.waitUntil(30_000) {
            checkNotNull((compose.activity.application as OrionApplication).mainRuntime).taskStartupBarrier.isOpen()
        }
        val first = "Revisão UI ${UUID.randomUUID()}"
        val original = create(first, recreate = true)
        rowAction("Alertas e adiamento")
        waitFor(hasTestTag("orion_reminder_row") and hasAnyDescendant(hasText(first)))
        rowAction("Adiar 10 min", "orion_reminders")
        val deferred = currentPreview(first, ReminderOperation.SNOOZE)
        assertNotEquals(original, deferred)
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText(deferred))
        compose.activityRule.scenario.recreate()
        waitFor(hasText("Aguardando sua confirmação"))
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText(deferred))
        rowAction("Confirmar adiamento", "orion_reminders")
        waitFor(hasText("Alteração concluída."))
        create("Cancelar UI ${UUID.randomUUID()}")
        rowAction("Cancelar lembrete")
        waitFor(hasContentDescription("Confirmar cancelamento"))
        rowAction("Confirmar cancelamento")
        waitFor(hasText("Lembrete cancelado."))
    }
}
