package network.orion.app.voice

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import network.orion.app.MainActivity
import network.orion.app.OrionApplication
import network.orion.app.openOrionDestination
import network.orion.core.ipc.IpcSchemaVersion
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.voice.ipc.OrionBoundVoiceCoreClient
import network.orion.voice.ipc.OrionTranscriptArchiveResult
import network.orion.voice.ipc.VoiceCoreConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class OrionTranscriptHistoryNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun voiceOpensAnInitiallyEmptyAndDisabledHistory() {
        compose.openOrionDestination("Voz")
        compose.onNodeWithText("Histórico de transcrições").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Nenhuma transcrição guardada.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(isToggleable() and hasText("Guardar transcrições")).assertIsOff()
        compose.onNodeWithText("Voltar").performClick()
        compose.onNodeWithText("Histórico de transcrições").assertHasClickAction()
    }

    @Test fun approvedPlainSpeechReachesTheArchiveOverThePrivateGateway() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_transcript_emulator_fixture") == "true")
        val display = compose.activity.application as OrionApplication
        val runtime = checkNotNull(display.mainRuntime)
        compose.waitUntil(30_000) { runtime.health.value.core.readiness.isStartupBarrierOpen }
        val history = checkNotNull(runtime.transcriptHistory.value)
        compose.openOrionDestination("Voz")
        compose.onNodeWithText("Histórico de transcrições").performScrollTo().performClick()
        val toggle = isToggleable() and hasText("Guardar transcrições")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Nenhuma transcrição guardada.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(toggle).assertIsOff().performClick()
        val id = UUID.randomUUID()
        val text = "Aqui está uma frase comum de teste. Sem pedido."
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Guardando desde", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking {
                val core = OrionBoundVoiceCoreClient(display)
                try {
                    assertEquals(VoiceCoreConnectionState.CONNECTED, core.connect())
                    val request = VoiceUtteranceRequest(IpcSchemaVersion(1), id, id, text, true, "pt-BR",
                        Instant.now(), OrionVoiceSource.PUSH_TO_TALK, 0, id)
                    assertEquals(OrionTranscriptArchiveResult.QUEUED, core.archiveTranscript(request))
                } finally { core.disconnect() }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(text).performScrollTo().assertExists()
        } finally {
            assertTrue(history.setEnabled(false))
            assertTrue(history.delete(id))
        }
    }
}
