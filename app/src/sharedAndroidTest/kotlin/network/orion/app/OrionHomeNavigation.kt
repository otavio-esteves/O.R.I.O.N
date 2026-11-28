package network.orion.app

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

internal fun ComposeTestRule.openOrionDestination(label: String) {
    var backCount = 0
    while (onAllNodesWithTag("orion_home").fetchSemanticsNodes().isEmpty()) {
        check(backCount++ < 10) { "Could not return to the home screen." }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitForIdle()
    }
    when (label) {
        "Chat" -> { onNodeWithText("Escrever").performClick(); return }
        "Voz" -> {
            // Open voice settings without beginning a recording for navigation tests.
            onNodeWithContentDescription("Configurações").performClick()
            onNodeWithText("Voz e assistente").performScrollTo().performClick()
            onNodeWithText("Abrir voz").performScrollTo().performClick()
            return
        }
        "Ajustes" -> { onNodeWithContentDescription("Configurações").performClick(); return }
    }
    onNodeWithText("Arquivo").performClick()
    if (label in setOf("Lembretes", "Tarefas", "Memórias", "Timers")) {
        onNode(hasText(label) and hasClickAction()).performClick()
        return
    }
    onNodeWithContentDescription("Recursos").performClick()
    val option = onNode(hasText(label) and hasClickAction())
    if (!option.isDisplayed()) option.performScrollTo()
    option.performClick()
}
