package network.orion.app.resources

import androidx.activity.compose.setContent
import android.content.ComponentName
import android.content.Intent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import network.orion.app.MainActivity
import network.orion.app.OrionTheme
import network.orion.core.resources.OrionInteractivePower
import network.orion.core.resources.OrionPowerChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class OrionPowerConsentUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun privateAssistantEntryOpensTheForegroundVoicePage() {
        val app = compose.activity
        val component = ComponentName(app, network.orion.voice.ipc.OrionPowerNotice.ASSISTANT_TALK_COMPONENT)
        @Suppress("DEPRECATION") val entry = app.packageManager.getActivityInfo(component, 0)
        assertFalse(entry.exported)
        assertEquals(MainActivity::class.java.name, entry.targetActivity)
        val scenario = androidx.test.core.app.ActivityScenario.launch<MainActivity>(Intent().setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        scenario.use {
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Cancelar").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test fun dialogOffersContinueEvenForCriticalHeatAndBatteryAndCanBeDeclined() {
        for (choice in listOf("fundo", "Cancelar", "Continuar")) {
            val accept = choice == "Continuar"
            val power = OrionForegroundPower { OrionInteractivePower(2, 5, true) }
            val reply = CompletableDeferred<OrionPowerChoice?>()
            val start = CompletableDeferred<Unit>()
            compose.runOnUiThread {
                compose.activity.setContent {
                    OrionTheme {
                        OrionPowerConsentHost(power)
                        LaunchedEffect(power) {
                            start.await()
                            reply.complete(power.forInference(UUID.randomUUID(), null))
                        }
                    }
                }
            }
            compose.waitUntil(10_000) { compose.activity.hasWindowFocus() }
            start.complete(Unit)
            val message = "A bateria está em 2%. O Android indica risco de desligamento por temperatura. " +
                "A economia de energia está ativa. Quer continuar com este pedido?"
            compose.waitUntil(10_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            if (accept) {
                // A typed turn offers the microphone only after the voice service finishes the notice.
                compose.waitUntil(35_000) { compose.onAllNodesWithText("Responder por voz").fetchSemanticsNodes().isNotEmpty() }
            }
            if (choice == "fundo") {
                val scrim = compose.onNodeWithTag("orion_power_scrim")
                val bounds = scrim.fetchSemanticsNode().boundsInRoot
                scrim.performTouchInput { click(androidx.compose.ui.geometry.Offset(bounds.width * .02f, bounds.height * .45f)) }
            } else compose.onNodeWithText(choice).performClick()
            val result = runBlocking { withTimeout(10_000) { reply.await() } }
            assertEquals(if (accept) OrionPowerChoice.USER_CONFIRMED else null, result)
        }
    }
}
