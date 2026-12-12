package network.orion.app.voice

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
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
import org.junit.Assert.assertNull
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

    @Test fun archivedAmbientMeetingOffersOneReviewAndPersistsOnlyAfterConfirmation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_transcript_emulator_fixture") == "true")
        val runtime = checkNotNull((compose.activity.application as OrionApplication).mainRuntime)
        compose.waitUntil(30_000) { runtime.health.value.core.readiness.isStartupBarrierOpen }
        val history = checkNotNull(runtime.transcriptHistory.value)
        val kernel = checkNotNull(runtime.reminderKernel)
        val historyWasEnabled = history.revision() > 0
        val negative = UUID.randomUUID()
        val positive = UUID.randomUUID()
        val recorded = Instant.now()
        val zone = ZoneId.systemDefault()
        val meetingDay = recorded.atZone(zone).toLocalDate().plusDays(1)
        val notice = meetingDay.atTime(LocalTime.of(9, 30)).atZone(zone).toInstant()
        val title = "Reunião às 10h30"
        val review = hasText("Revisar “$title”", substring = true)
        fun reminderId(observation: UUID) =
            UUID.nameUUIDFromBytes("orion_transcript_reminder/$observation".toByteArray())

        fun archive(id: UUID, text: String) {
            val request = VoiceUtteranceRequest(IpcSchemaVersion(1), id, id, text, true, "pt-BR",
                recorded, OrionVoiceSource.AMBIENT_QUALIFICATION, 0, id)
            assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(request, history.revision()))
            history.drain()
        }

        try {
            assertTrue(history.setEnabled(true))
            val negated = "Não tenho uma reunião amanhã às dez e meia."
            archive(negative, negated)
            compose.openOrionDestination("Voz")
            compose.onNodeWithText("Histórico de transcrições").performScrollTo().performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Transcrições guardadas").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(negated))
            compose.onNodeWithText("Revisar “", substring = true).assertDoesNotExist()
            val affirmed = "Tenho uma reunião amanhã às dez e meia."
            archive(positive, affirmed)
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(review)
            compose.onNode(review).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Para revisar").fetchSemanticsNodes().isNotEmpty() }
            val target = reminderId(positive)
            val pending = kernel.pending().single { it.display.targetId == target }
            assertEquals(notice, checkNotNull(pending.create).reminder.scheduledAt)
            assertTrue(kernel.pending().none { it.display.targetId == reminderId(negative) })
            assertNull(kernel.query.find(reminderId(negative)))
            assertNull(kernel.query.find(target))
            val preview = checkNotNull(pending.display.title)
            compose.onNodeWithTag("orion_archive").performScrollToNode(hasText(preview))
            compose.onNodeWithText(preview).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText(preview).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Confirmar criação").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("orion_bound_summary").assertTextEquals(preview)
            assertNull(kernel.query.find(target))
            compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
            compose.waitUntil(15_000) { kernel.query.find(target) != null }
            val saved = checkNotNull(kernel.query.find(target))
            assertEquals(title, saved.title)
            assertEquals(notice, saved.scheduledAt)
            assertEquals(zone.id, saved.zoneId)
        } finally {
            history.delete(negative)
            history.delete(positive)
            if (!historyWasEnabled) history.setEnabled(false)
        }
    }
}
