package network.orion.app.voice

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.StartupBarrier
import network.orion.core.ipc.IpcSchemaVersion
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.security.FieldKeyProvider
import network.orion.core.security.FieldKeyResult
import network.orion.core.security.OrionFieldEncryption
import network.orion.core.time.WallClock
import network.orion.data.database.OrionDatabase
import network.orion.voice.ipc.IOrionPushToTalk
import network.orion.voice.ipc.IOrionVoiceIntensity
import network.orion.voice.ipc.IOrionPushToTalkCallback
import network.orion.voice.ipc.OrionVoiceAdmission
import network.orion.voice.service.OrionVoiceSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionForegroundConversationTest {
    @Test fun aBoundServiceThatNeverOpensTheMicrophoneReleasesTheTurnForRetry() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val voice = TestVoiceBinding(instrumentation.targetContext)
        val failed = java.util.concurrent.CountDownLatch(1)
        val controller = OrionPushToTalkController(voice, OrionVoiceTranscriptPreview(), { true },
            microphoneStartTimeoutMs = 100) { state, _, _ -> if (state == OrionVoiceSessionState.FAILED) failed.countDown() }
        try {
            instrumentation.runOnMainSync { controller.begin() }
            assertTrue(failed.await(4, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(voice.cancelled.contains(voice.turns.single().id))
            instrumentation.runOnMainSync { controller.begin() }
            assertEquals(2, voice.turns.size)
        } finally { instrumentation.runOnMainSync { controller.close() } }
    }

    @Test fun explicitCaptureWaitsForDelayedWindowFocusButCannotStartAfterTheScreenStops() = runBlocking {
        withContext(Dispatchers.Main) {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
            val focus = MutableStateFlow(false)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            val request = async { awaitVoiceFocus(owner.lifecycle, focus) }
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            // Android's permission window may take longer than the former four-second deadline.
            delay(4_100)
            assertFalse(request.isCompleted)
            focus.value = true
            assertTrue(withTimeout(2_000) { request.await() })

            focus.value = false
            val abandoned = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                awaitVoiceFocus(owner.lifecycle, focus)
            }
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            assertFalse(withTimeout(2_000) { abandoned.await() })
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test fun aSingleSpokenRequestListensForItsMissingTimeThenStops() = withVoice {
        main { controller.begin() }
        val first = voice.turns.single()
        val at = java.time.Instant.parse("2026-11-29T13:00:00Z")
        val zone = java.time.ZoneId.of("America/Sao_Paulo")
        assertTrue(preview.interpretReminder(UUID.fromString(first.id), "Devo ir ao mercado após o trabalho", at, zone) is OrionReminderQuestion)
        emit(first, OrionVoiceSessionState.SUCCEEDED)
        val followup = voice.turns.last()
        assertEquals(2, voice.turns.size)
        assertFalse(controller.conversation.value)
        assertTrue(preview.interpretReminder(UUID.fromString(followup.id), "Saio às 18h", at, zone) is OrionSpokenReminder)
        emit(followup, OrionVoiceSessionState.SUCCEEDED)
        assertEquals(2, voice.turns.size)
    }

    @Test fun startsAnotherTurnAfterTheReplyAndStopsOnSilence() = withVoice {
        main { controller.begin(conversing = true) }
        val first = voice.turns.single()
        emit(first, OrionVoiceSessionState.SPEAKING)
        assertEquals(1, voice.turns.size)

        emit(first, OrionVoiceSessionState.SUCCEEDED)
        val second = voice.turns.last()
        assertEquals(2, voice.turns.size)
        assertNotEquals(first.id, second.id)
        assertTrue(controller.conversation.value)

        emit(second, OrionVoiceSessionState.NO_SPEECH)
        assertFalse(controller.conversation.value)
        assertNull(controller.transcript.value)
        emit(second, OrionVoiceSessionState.SUCCEEDED, "Tem uma reunião, 12h30.")
        assertNull(completedReply)
        assertNull(controller.transcript.value)
        assertEquals(2, voice.turns.size)
    }

    @Test fun neverRearmsAfterFocusLossOrAStoppedTurn() = withVoice {
        main { controller.begin(conversing = true) }
        val original = voice.turns.single()
        main { focused = false }
        emit(original, OrionVoiceSessionState.SUCCEEDED)
        assertFalse(controller.conversation.value)
        assertEquals(1, voice.turns.size)

        main {
            focused = true
            controller.begin(conversing = true)
        }
        val stopped = voice.turns.last()
        main { controller.close() }
        emit(stopped, OrionVoiceSessionState.SUCCEEDED)
        assertEquals(2, voice.turns.size)
        assertFalse(controller.conversation.value)
        assertTrue(stopped.id in voice.cancelled)
    }

    @Test fun singleTurnAndReminderReviewDoNotRearm() = withVoice {
        main { controller.begin() }
        emit(voice.turns.single(), OrionVoiceSessionState.SUCCEEDED)
        assertEquals(1, voice.turns.size)

        main { controller.begin(conversing = true) }
        val review = voice.turns.last()
        val reminder = checkNotNull(OrionSpokenReminder.parse("Me lembre de ler em dez minutos."))
        assertTrue(preview.publishReminder(UUID.fromString(review.id), reminder))
        emit(review, OrionVoiceSessionState.SUCCEEDED)
        assertEquals(reminder, controller.reminder.value)
        assertEquals(2, voice.turns.size)
        assertFalse(controller.conversation.value)
    }

    @Test fun memoryReviewStaysWithTheFinalTurnUntilTheUserOpensIt() = withVoice {
        main { controller.begin(conversing = true) }
        val turn = voice.turns.single()
        val sessionId = UUID.fromString(turn.id)
        val request = "Orion, guarda na memória que prefiro café sem açúcar."
        assertNull(preview.offerMemory(UUID.randomUUID(), request))
        assertTrue(checkNotNull(preview.offerMemory(sessionId, request)).contains("Memórias"))
        emit(turn, OrionVoiceSessionState.SUCCEEDED)
        assertEquals("prefiro café sem açúcar.", controller.memory.value?.content)
        assertFalse(controller.conversation.value)
        assertEquals(1, voice.turns.size)
        main { controller.begin() }
        assertNull(controller.memory.value)
        assertNull(preview.offerMemory(sessionId, request))
    }

    @Test fun permissionDialogFocusCanReturnAfterListeningWithoutASecondCapture() = withVoice {
        voice.intensitySupported = true
        main { focused = false; controller.begin() }
        val turn = voice.turns.single()
        emit(turn, OrionVoiceSessionState.LISTENING)
        assertNull(turn.observer)
        main { focused = true; controller.refreshForeground() }
        val prior = checkNotNull(turn.observer)
        main { controller.refreshForeground() }
        assertTrue(prior === turn.observer)
        main { focused = false; controller.refreshForeground() }
        assertNull(turn.observer)
        main { focused = true; controller.refreshForeground() }
        assertTrue(checkNotNull(turn.observer) !== prior)
        prior.onIntensity(1,turn.id,15)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(0f,controller.volume.value,0f)
        assertEquals(1,voice.turns.size)
    }

    @Test fun legacyEndpointWithoutTheAppendedTransactionCapturesExactlyOnce() = withVoice {
        voice.legacy = true
        main { controller.begin() }
        val turn = voice.turns.single()
        assertNull(turn.observer)
        emit(turn,OrionVoiceSessionState.LISTENING)
        assertEquals(0f,controller.volume.value,0f)
        emit(turn,OrionVoiceSessionState.SUCCEEDED)
        assertEquals(listOf(turn.id),voice.turns.map { it.id })
    }

    @Test fun optionalIntensityIsBoundToTheVisibleListeningTurn() = withVoice {
        voice.intensitySupported = true
        main { controller.begin() }
        val first = voice.turns.single()
        fun level(turn: TestVoiceBinding.Turn, value: Int) {
            checkNotNull(turn.observer).onIntensity(1,turn.id,value)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        level(first,10)
        assertEquals(0f,controller.volume.value,0f)
        emit(first, OrionVoiceSessionState.LISTENING)
        level(first,12)
        assertEquals(.8f,controller.volume.value,.001f)
        main { controller.finishCapture() }
        level(first,8)
        assertEquals(0f,controller.volume.value,0f)
        emit(first, OrionVoiceSessionState.SUCCEEDED)
        main { controller.begin() }
        val second = voice.turns.last()
        emit(second, OrionVoiceSessionState.LISTENING)
        level(first,15)
        assertEquals(0f,controller.volume.value,0f)
        main { focused = false }
        level(second,15)
        assertEquals(0f,controller.volume.value,0f)
        main { focused = true }
        level(second,15)
        assertEquals(1f,controller.volume.value,0f)
        emit(second, OrionVoiceSessionState.TRANSCRIBING)
        level(second,7)
        assertEquals(0f,controller.volume.value,0f)
    }

    @Test fun finalRequestsWaitForRecoveryAndClarifyTheGroceryTimeAcrossVoiceTurns() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, OrionDatabase::class.java).build()
        try {
            val preview = OrionVoiceTranscriptPreview()
            val output = MutableStateFlow<OrionSpokenReminder?>(null)
            val session = UUID.randomUUID()
            val dialogue = OrionReminderDialogue()
            preview.watch(session, MutableStateFlow(null), output, dialogue)
            val barrier = StartupBarrier()
            val ticket = barrier.beginRecovery()
            var readiness = CoreReadiness.RECOVERING
            val time = java.time.LocalDateTime.of(2026, 11, 24, 10, 42)
                .atZone(java.time.ZoneId.systemDefault()).toInstant()
            val key = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32) { 1 }, "AES"))
            val encryption = OrionFieldEncryption(object : FieldKeyProvider {
                override fun currentKey() = key
                override fun keyForVersion(version: Int) = key
            })
            val ingress = OrionVoiceIngress(db, encryption, WallClock { time }, barrier, { readiness }, { true },
                { 50 }, { 0 }, { error("The spoken reminder must only prepare a review.") }, transcriptPreview = preview)
            fun request(id: UUID, final: Boolean, text: String = "Me lembre de ler em dez minutos.") =
                VoiceUtteranceRequest(IpcSchemaVersion(1), id, session, text,
                    final, "pt-BR", time, OrionVoiceSource.PUSH_TO_TALK, 0, id)

            val id = UUID.randomUUID()
            assertEquals(OrionVoiceAdmission.REJECTED_INVALID, ingress.submit(request(id, false)))
            assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, ingress.submit(request(id, true)))
            ingress.drain()
            assertNull(output.value)
            assertNull(db.ingress().find(id.toString()))
            readiness = CoreReadiness.DEGRADED_SAFE
            assertTrue(barrier.releaseAfterRecovery(ticket, readiness))
            ingress.drain()
            assertEquals("ler", output.value?.title)
            assertEquals(10L, output.value?.afterMinutes)
            assertNull(db.ingress().find(id.toString()))
            assertNull(db.records().reminder(id.toString()))
            assertNull(db.actions().findByKey("reminder.create", id.toString()))

            for ((phrase, minute) in listOf("Tenho uma reunião meio dia." to 0, "Orion, tenho uma reunião meio dia e meia." to 30)) {
                val meetingId = UUID.randomUUID()
                output.value = null
                assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request(meetingId, true, phrase)))
                ingress.drain()
                val meeting = time.atZone(java.time.ZoneId.systemDefault()).withHour(12).withMinute(minute)
                assertEquals(meeting.toInstant(), output.value?.automaticReminder?.startsAt)
                assertEquals(meeting.minusMinutes(10), output.value?.civilTime)
                assertNull(db.records().reminder(meetingId.toString()))
                assertNull(db.actions().findByKey("reminder.create", meetingId.toString()))
            }

            preview.stop(session)
            val marketSession = UUID.randomUUID()
            val answerSession = UUID.randomUUID()
            fun spokenTurn(turn: UUID, text: String): UUID {
                val turnId = UUID.randomUUID()
                preview.watch(turn, MutableStateFlow(null), output, dialogue)
                val utterance = VoiceUtteranceRequest(IpcSchemaVersion(1), turnId, turn, text,
                    true, "pt-BR", time, OrionVoiceSource.PUSH_TO_TALK, 0, turnId)
                assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(utterance))
                ingress.drain()
                preview.stop(turn)
                return turnId
            }
            output.value = null
            val market = spokenTurn(marketSession, "Preciso ir ao mercado depois do trabalho")
            assertNull(output.value)
            assertTrue(ingress.responses(market).any { it.textDelta?.contains("?") == true })
            spokenTurn(answerSession, "às 18h")
            assertEquals("Ir ao mercado", output.value?.title)
            assertEquals(17, output.value?.civilTime?.hour)
            assertEquals(50, output.value?.civilTime?.minute)

            for (agree in listOf(false, true)) {
                output.value = null
                spokenTurn(UUID.randomUUID(), "Preciso ir ao mercado depois do trabalho.")
                val uncertain = spokenTurn(UUID.randomUUID(), "Saiam às seis e meia da tarde.")
                assertNull(output.value)
                assertTrue(ingress.responses(uncertain).any { it.textDelta?.let { text ->
                    text.contains("mercado") && text.contains("18:30") && text.endsWith("?")
                } == true })
                val decision = spokenTurn(UUID.randomUUID(), if (agree) "Sim, é esse horário." else "Não, outro horário.")
                if (agree) {
                    assertEquals("Ir ao mercado", output.value?.title)
                    val whenDue = time.atZone(java.time.ZoneId.systemDefault()).withHour(18).withMinute(20).toInstant()
                    assertEquals(whenDue, output.value?.civilTime?.toInstant())
                } else {
                    assertNull(output.value)
                    assertTrue(ingress.responses(decision).any { it.textDelta?.contains("Descartei") == true })
                }
                assertNull(db.records().reminder(decision.toString()))
                assertNull(db.actions().findByKey("reminder.create", decision.toString()))
            }

            output.value = null
            val uncertainWord = spokenTurn(UUID.randomUUID(), "Embridge.")
            assertEquals("Você quis dizer “lembrete”?", ingress.responses(uncertainWord).first().textDelta)
            val agreed = spokenTurn(UUID.randomUUID(), "Sim.")
            assertEquals("Do que você quer se lembrar e quando?", ingress.responses(agreed).first().textDelta)
            val incomplete = spokenTurn(UUID.randomUUID(), "Pagar a conta amanhã")
            assertNull(output.value)
            assertTrue(ingress.responses(incomplete).first().textDelta.orEmpty().contains("pagar a conta", ignoreCase = true))
            val period = spokenTurn(UUID.randomUUID(), "Às nove.")
            assertNull(output.value)
            val question = ingress.responses(period).first().textDelta.orEmpty()
            assertTrue(question.contains("09:00") && question.contains("21:00"))
            spokenTurn(UUID.randomUUID(), "Da manhã.")
            assertEquals("Pagar a conta", output.value?.title)
            assertEquals(time.atZone(java.time.ZoneId.systemDefault()).plusDays(1).withHour(9).withMinute(0), output.value?.civilTime)
            assertNull(output.value?.automaticReminder)

            output.value = null
            val checkWord = spokenTurn(UUID.randomUUID(), "Orion, crie um embridge para pagar a conta amanhã às nove da manhã.")
            assertTrue(ingress.responses(checkWord).any { it.textDelta?.contains("09:00") == true })
            assertNull(output.value)
            spokenTurn(UUID.randomUUID(), "Sim.")
            assertEquals("pagar a conta", output.value?.title)
            assertEquals(time.atZone(java.time.ZoneId.systemDefault()).plusDays(1).withHour(9).withMinute(0), output.value?.civilTime)
            assertNull(output.value?.automaticReminder)

            preview.watch(session, MutableStateFlow(null), output, dialogue)
            val abandoned = UUID.randomUUID()
            assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request(abandoned, true, "Tenho reunião às 19h")))
            preview.stop(session)
            ingress.drain()
            assertEquals(network.orion.core.ipc.OrionVoiceTerminalState.CANCELLED, ingress.responses(abandoned).last().terminalState)

            output.value = null
            assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request(UUID.randomUUID(), true)))
            ingress.drain()
            assertNull(output.value)
        } finally { db.close() }
    }

    private fun withVoice(block: ForegroundVoiceFixture.() -> Unit) {
        val fixture = ForegroundVoiceFixture()
        try { fixture.block() } finally { fixture.main { fixture.controller.close() } }
    }
}

internal class ForegroundVoiceFixture {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val voice = TestVoiceBinding(instrumentation.targetContext)
    val preview = OrionVoiceTranscriptPreview()
    var focused = true
    var completedReply: String? = null
        private set
    val controller = OrionPushToTalkController(voice, preview, { focused }) { state, text, _ ->
        if (state == OrionVoiceSessionState.SUCCEEDED) completedReply = text
    }

    fun main(block: () -> Unit) = instrumentation.runOnMainSync { block() }

    fun emit(turn: TestVoiceBinding.Turn, state: OrionVoiceSessionState, text: String? = null) {
        turn.callback.onState(turn.id, state.name, text, false)
        instrumentation.waitForIdleSync()
    }
}

internal class TestVoiceBinding(context: Context) : ContextWrapper(context) {
    class Turn(val id: String, val callback: IOrionPushToTalkCallback, var observer: IOrionVoiceIntensity? = null)
    var intensitySupported = false
    var legacy = false
    val turns = mutableListOf<Turn>()
    val cancelled = mutableSetOf<String>()
    private val endpoint = object : IOrionPushToTalk.Stub() {
        override fun begin(protocolMajor: Int, sessionId: String, callback: IOrionPushToTalkCallback) {
            turns += Turn(sessionId, callback)
        }

        override fun observeIntensity(protocolMajor: Int, extensionVersion: Int, sessionId: String,
            owner: IOrionPushToTalkCallback, observer: IOrionVoiceIntensity?): Boolean {
            if (!intensitySupported) return false
            turns.single { it.id == sessionId && it.callback === owner }.observer = observer
            return true
        }

        override fun finishCapture(protocolMajor: Int, sessionId: String) = Unit

        override fun cancel(protocolMajor: Int, sessionId: String) {
            cancelled += sessionId
        }
    }

    override fun getApplicationContext(): Context = this

    override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
        val serviceBinder = if (legacy) object : android.os.IBinder by endpoint {
            override fun queryLocalInterface(descriptor: String): android.os.IInterface? = null
            override fun transact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean =
                if (code == android.os.IBinder.FIRST_CALL_TRANSACTION + 3) false
                else endpoint.transact(code,data,reply,flags)
        } else endpoint
        connection.onServiceConnected(checkNotNull(service.component), serviceBinder)
        return true
    }

    override fun unbindService(connection: ServiceConnection) = Unit
}
