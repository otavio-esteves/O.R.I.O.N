package network.orion.app.voice

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import network.orion.app.MainActivity
import network.orion.app.OrionTheme
import network.orion.voice.service.OrionVoiceSessionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class OrionVoicePresencePageTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun theRealTranscriptStaysVisibleWhenTheCoreCannotReplyAndRetryStartsTheMicrophone() {
        val phrase = "Quanto é dois mais dois?"
        var recordings = 0
        val state = mutableStateOf(OrionVoiceSessionState.WAITING_FOR_CORE)
        compose.runOnUiThread {
            compose.activity.setContent {
                OrionTheme {
                    OrionVoicePresencePage(state.value, false, false, true, null, phrase, null, false, 0f,
                        listen = { recordings++ }, finish = {}, stop = {}, cancel = {}, write = {},
                        submit = { error("O texto não pode ser reenviado automaticamente") }, review = {})
                }
            }
        }
        compose.onNodeWithText(phrase).assertIsDisplayed()
        compose.runOnIdle { state.value = OrionVoiceSessionState.CORE_UNAVAILABLE }
        compose.onNodeWithText(phrase).assertIsDisplayed()
        compose.onNodeWithText("Falar de novo").performClick()
        compose.runOnIdle { assertEquals(1, recordings) }
    }

    @Test fun aTurnThatHasNotStartedCanBeOpenedWithTheMicrophoneButton() {
        var recordings = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                OrionTheme {
                    OrionVoicePresencePage(null, false, false, true, null, null, null, false, 0f,
                        listen = { recordings++ }, finish = {}, stop = {}, cancel = {}, write = {}, submit = {}, review = {})
                }
            }
        }
        compose.onNodeWithText("Falar").performClick()
        compose.runOnIdle { assertEquals(1, recordings) }
    }

    @Test fun unavailableMicrophoneOffersAnEditableExampleAndOnlyContinuesOnRequest() {
        var recordings = 0
        val submitted = mutableListOf<String>()
        compose.runOnUiThread {
            compose.activity.setContent {
                OrionTheme {
                    OrionVoicePresencePage(null, false, true, true, null, null, null, false, 0f,
                        listen = { recordings++ }, finish = {}, stop = {}, cancel = {}, write = {},
                        submit = { submitted += it }, review = {})
                }
            }
        }
        compose.onNodeWithText("Seguimos por aqui.").assertIsDisplayed()
        compose.onNodeWithText("Usar exemplo").performClick()
        compose.mainClock.advanceTimeBy(3_200)
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Foi isso?").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Foi isso?").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("Me lembra de testar o retorno amanhã às 10h.")
        compose.runOnIdle { assertEquals(0, recordings); assertEquals(emptyList<String>(), submitted) }
        compose.onNodeWithText("Continuar").performClick()
        compose.runOnIdle { assertEquals(listOf("Me lembra de testar o retorno amanhã às 10h."), submitted) }
    }
}
