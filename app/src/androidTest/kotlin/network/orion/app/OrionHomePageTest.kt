package network.orion.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import network.orion.feature.home.HomeScreen
import network.orion.feature.home.OrionHomeEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class OrionHomePageTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun showHome(content: @Composable () -> Unit) {
        compose.runOnUiThread { compose.activity.setContent(content = content) }
    }

    @Test fun distinguishesUnavailableFromEmptyHistoryAndRoutesConversationActions() {
        val entries = mutableStateOf<List<OrionHomeEntry>?>(null)
        val destinations = mutableListOf<String>()
        showHome {
            OrionTheme {
                HomeScreen(listOf("Chat", "Voz", "Ajustes"), entries.value, { destinations += it }, {})
            }
        }
        compose.onNodeWithText("Estou aqui.").assertIsDisplayed()
        compose.onNodeWithText("Histórico indisponível no momento.").assertDoesNotExist()
        compose.onNodeWithTag("orion_history_handle").performClick()
        compose.onNodeWithText("Histórico indisponível no momento.").assertIsDisplayed()
        compose.runOnIdle { entries.value = emptyList() }
        compose.onNodeWithText("Seus pedidos e conversas aparecem aqui.").assertIsDisplayed()
        compose.onNodeWithTag("orion_history_handle").performClick()
        compose.onNodeWithText("Falar").performClick()
        compose.onNodeWithText("Escrever").performClick()
        compose.onNodeWithContentDescription("Configurações").performClick()
        compose.onNodeWithText("Arquivo").performClick()
        compose.runOnIdle { assertEquals(listOf("Voz", "Chat", "Ajustes", "Arquivo"), destinations) }
    }

    @Test fun collapsedEmptyHomeUsesThePrototypeCanvasAndControlMargins() {
        showHome { OrionTheme { HomeScreen(listOf("Chat", "Voz", "Ajustes"), emptyList(), {}, {}) } }
        val home = compose.onNodeWithTag("orion_home").fetchSemanticsNode()
        val art = compose.onNodeWithTag("orion_globe").fetchSemanticsNode()
        val speak = compose.onNodeWithText("Falar").fetchSemanticsNode()
        val sheet = compose.onNodeWithTag("orion_history_sheet").fetchSemanticsNode()
        val density = compose.activity.resources.displayMetrics.density
        val height = home.size.height / density
        val width = home.size.width / density
        org.junit.Assume.assumeTrue(width in 321f..530f && height > 480f &&
            compose.activity.resources.configuration.fontScale == 1f)
        assertEquals(if (height <= 620f) 61f else 71f,
            (art.positionInRoot.y-home.positionInRoot.y)/density, 1.1f)
        assertEquals(24f, (speak.positionInRoot.x-home.positionInRoot.x)/density, 1.1f)
        assertEquals(48f, speak.size.height/density, 1.1f)
        assertEquals(57f, sheet.boundsInRoot.height/density, 1.1f)
        assertEquals(20f, (sheet.positionInRoot.y-speak.positionInRoot.y-speak.size.height)/density, 1.1f)
    }

    @Test fun swipingTheSheetRevealsOlderRowsAndOpensTheExactRecord() {
        val instant = Instant.parse("2026-09-01T10:43:00Z")
        val local = instant.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm"))
        val entries = listOf(OrionHomeEntry("t1", "Lembretes", "Cabos do estúdio", "Lembrete · Pendente", instant),
            OrionHomeEntry("m1", "Memórias", "Medidas da mesa", "Memória", instant.minusSeconds(60)))
        var selected = ""
        showHome {
            OrionTheme { HomeScreen(listOf("Chat", "Voz", "Ajustes"), entries, {}, { selected = it.id }) }
        }
        compose.onNodeWithText("Cabos do estúdio").assertIsDisplayed()
        compose.onNodeWithText(local, substring = true).assertIsDisplayed()
        val stamp = compose.onNodeWithText(local, substring = true, useUnmergedTree = true).fetchSemanticsNode()
        val sheet = compose.onNodeWithTag("orion_history_sheet").fetchSemanticsNode()
        org.junit.Assert.assertTrue("The complete creation timestamp must fit inside the collapsed sheet",
            stamp.boundsInRoot.bottom <= sheet.boundsInRoot.bottom)
        compose.onNodeWithText("Medidas da mesa").assertDoesNotExist()
        compose.onNodeWithTag("orion_history_sheet").performTouchInput { swipeUp() }
        compose.onNodeWithText("Medidas da mesa").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("m1", selected) }
        compose.onNodeWithTag("orion_history_handle").performTouchInput { swipe(center, center + Offset(0f, height * 2f)) }
        compose.onNodeWithText("Medidas da mesa").assertDoesNotExist()
        compose.onNodeWithText("Falar").assertIsDisplayed()
    }
}
