package network.orion.app.voice

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import network.orion.app.tasks.OrionCreateTaskActionStore
import network.orion.app.chat.OrionWrittenDraft
import network.orion.app.reminderdelivery.OrionDialogueNotice
import network.orion.core.actions.IdempotencyKeyPolicy
import network.orion.core.commands.tasks.OrionCreateTaskPreparer
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.StartupBarrier
import network.orion.core.ipc.*
import network.orion.core.model.Sensitivity
import network.orion.core.policy.tasks.OrionCreateTaskPolicy
import network.orion.core.security.*
import network.orion.core.time.WallClock
import network.orion.data.actions.ActionStoreOutcome
import network.orion.data.actions.OrionActionStore
import network.orion.data.database.DurableIngressStatus
import network.orion.data.database.OrionDatabase
import network.orion.voice.ipc.OrionVoiceAdmission
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionVoiceIngressTest {
    @Test fun acceptedDialogueMutationsSurviveReopenAndKeepTheirOriginalIdentity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "orion-voice-dialogue-${UUID.randomUUID()}.db"
        fun withDatabase(block: (OrionDatabase) -> Unit) {
            val db = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
            try { block(db) } finally { db.close() }
        }
        val captured = Instant.parse("2026-11-21T12:00:00Z")
        var now = captured
        var readiness = CoreReadiness.RECOVERING
        var foreground = true
        val barrier = StartupBarrier()
        val recovery = barrier.beginRecovery()
        val key = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32), "AES"))
        val crypto = OrionFieldEncryption(object : FieldKeyProvider {
            override fun currentKey() = key
            override fun keyForVersion(version: Int) = key
        })
        val session = UUID.randomUUID()
        val preview = OrionVoiceTranscriptPreview().apply { watch(session, MutableStateFlow(null), MutableStateFlow(null)) }
        val creations = linkedMapOf<UUID, OrionWrittenDraft.Creation>()
        val notices = linkedMapOf<UUID, OrionDialogueNotice>()
        fun ingress(db: OrionDatabase, livePreview: OrionVoiceTranscriptPreview? = null) =
            OrionVoiceIngress(db, crypto, WallClock { now }, barrier, { readiness }, { true }, { 50 }, { 0 },
                { error("A foreground request must not create an unconfirmed task proposal.") },
                transcriptPreview = livePreview, dialogueAvailable = { foreground },
                createDialogue = { draft, id, _ ->
                    assertTrue(db.inTransaction())
                    assertNull(creations.put(id, draft))
                    OrionVoiceDialogueHandoff("Registrado.")
                }, scheduleDialogueReminder = { notice ->
                    assertTrue(db.inTransaction())
                    assertNull(notices.put(notice.id, notice))
                    OrionVoiceDialogueHandoff("Programado.")
                })
        fun request(text: String, id: UUID = UUID.randomUUID(), correlation: UUID = UUID.randomUUID(),
            heardAt: Instant = captured) =
            VoiceUtteranceRequest(IpcSchemaVersion(1), id, session, text, true, "pt-BR", heardAt,
                OrionVoiceSource.PUSH_TO_TALK, 0, correlation)
        val task = request("Orion, preciso comprar café.")
        val timer = request("Inicie um timer de cinco minutos.")
        val reminder = request("Me lembre de ligar daqui a dez minutos.")
        val cancelled = request("Preciso pagar a conta.")
        val expired = request("Timer de um minuto.", heardAt = captured.minusSeconds(29))
        try {
            withDatabase { db ->
                val voice = ingress(db, preview)
                for (input in listOf(task, timer, reminder, cancelled, expired)) {
                    assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, voice.submit(input))
                    assertEquals(OrionVoiceResponseKind.STATUS, voice.responses(input.requestId).single().kind)
                }
                val queued = db.ingress().queued(10)
                assertEquals(5, queued.size)
                assertTrue(queued.all { it.payloadEnvelope.isNotEmpty() && it.payloadSensitivity == Sensitivity.SENSITIVE })
                assertTrue(voice.cancel(cancelled.requestId))
                voice.drain()
                assertTrue(creations.isEmpty())
                assertTrue(notices.isEmpty())
            }
            withDatabase { db ->
                val voice = ingress(db)
                assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, voice.submit(reminder))
                val changed = request("Me lembre de estudar daqui a dez minutos.", reminder.requestId, reminder.correlationId)
                assertEquals(OrionVoiceAdmission.REJECTED_INVALID, voice.submit(changed))
                readiness = CoreReadiness.DEGRADED_SAFE
                assertTrue(barrier.releaseAfterRecovery(recovery, readiness))
                foreground = false
                voice.drain()
                assertTrue(creations.isEmpty())
                assertTrue(notices.isEmpty())
                assertEquals(OrionVoiceResponseKind.STATUS, voice.responses(task.requestId).single().kind)
                assertEquals(OrionVoiceTerminalState.CANCELLED, voice.responses(cancelled.requestId).single().terminalState)
                foreground = true
                now = captured.plusSeconds(2)
                repeat(2) { voice.drain() }
                assertEquals(OrionVoiceTerminalState.TIMED_OUT, voice.responses(expired.requestId).single().terminalState)
                assertEquals("comprar café", (creations.getValue(task.requestId) as OrionWrittenDraft.Task).title)
                assertEquals(300L, (creations.getValue(timer.requestId) as OrionWrittenDraft.Timer).seconds)
                assertEquals(2, creations.size)
                assertEquals("ligar", notices.getValue(reminder.requestId).title)
                assertEquals(captured.plusSeconds(600), notices.getValue(reminder.requestId).due)
                assertEquals(OrionVoiceTerminalState.SUCCEEDED, voice.responses(reminder.requestId).last().terminalState)
                assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, ingress(db).submit(reminder))
                assertEquals(1, notices.size)
                assertTrue(db.ingress().queued(10).isEmpty())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun activeFalarRoutesLocalCreationsWithoutAskingCortexOrRepeatingTheTurn() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val at = Instant.parse("2026-11-21T12:00:00Z")
        val barrier = StartupBarrier()
        val ready = CoreReadiness.DEGRADED_SAFE
        check(barrier.releaseAfterRecovery(barrier.beginRecovery(), ready))
        val key = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32), "AES"))
        val crypto = OrionFieldEncryption(object : FieldKeyProvider {
            override fun currentKey() = key
            override fun keyForVersion(version: Int) = key
        })
        val session = UUID.randomUUID()
        val preview = OrionVoiceTranscriptPreview().apply { watch(session, MutableStateFlow(null), MutableStateFlow(null)) }
        val db = Room.inMemoryDatabaseBuilder(app, OrionDatabase::class.java).build()
        try {
            val created = mutableListOf<OrionWrittenDraft.Creation>()
            val ingress = OrionVoiceIngress(db, crypto, WallClock { at }, barrier, { ready }, { true }, { 50 }, { 0 },
                { error("Falar has an active dialogue") }, transcriptPreview = preview,
                createDialogue = { draft, _, _ -> created.add(draft); OrionVoiceDialogueHandoff("Registrado.") })
            for (text in listOf("Preciso comprar café.", "Coloque um timer de cinco minutos.", "Criar tarefa: buscar pão")) {
                val request = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), session,
                    text, true, "pt-BR", at, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
                assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request))
                ingress.drain()
                assertEquals("Registrado.", ingress.responses(request.requestId).first().textDelta)
                assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, ingress.submit(request))
            }
            assertEquals(3, created.size)
            assertEquals("comprar café", (created[0] as OrionWrittenDraft.Task).title)
            assertEquals(300L, (created[1] as OrionWrittenDraft.Timer).seconds)
            assertEquals("buscar pão", (created[2] as OrionWrittenDraft.Task).title)
        } finally {
            db.close()
        }
    }

    @Test fun liveCognitiveRequestStaysInMemoryAndCancellationPreventsAReply() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val at = Instant.parse("2026-11-21T12:00:00Z")
        val clock = WallClock { at }
        val barrier = StartupBarrier()
        val ready = CoreReadiness.DEGRADED_SAFE
        check(barrier.releaseAfterRecovery(barrier.beginRecovery(), ready))
        val key = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32) { it.toByte() }, "AES"))
        val crypto = OrionFieldEncryption(object : FieldKeyProvider {
            override fun currentKey() = key
            override fun keyForVersion(version: Int) = key
        })
        val db = Room.inMemoryDatabaseBuilder(app, OrionDatabase::class.java).build()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<String>()
        val id = UUID.randomUUID()
        val trace = UUID.randomUUID()
        val elapsed = TestTimeSource()
        val preview = OrionVoiceTranscriptPreview()
        val ingress = OrionVoiceIngress(db, crypto, clock, barrier, { ready }, { true }, { 50 }, { 0 },
            { error("A question must not prepare a task.") }, conversationScope = this,
            answerQuestion = { _, correlation, _ ->
                check(correlation == trace)
                check(db.ingress().count() == 0)
                started.complete(Unit)
                finish.await()
            }, timeSource = elapsed, transcriptPreview = preview,
            scheduleDialogueReminder = { error("An unregistered assistant turn cannot schedule a reminder.") })
        try {
            for ((text, expected) in listOf("Órion?" to "Estou aqui.", "Oriental." to
                "Ouvi “oriental”. Você quis me chamar ou quer saber algo sobre essa palavra?",
                "Tenho uma reunião quatro e meia." to "Para criar esse lembrete, abra o O.R.I.O.N., toque em Falar e repita o pedido.",
                "Você criou meu lembrete?" to "Não tenho uma confirmação desse lembrete aqui. Confira na tela Lembretes.")) {
                val call = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), UUID.randomUUID(), text, true,
                    "pt-BR", at, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
                assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(call))
                ingress.drain()
                assertEquals(expected, ingress.responses(call.requestId).first().textDelta)
                assertEquals(OrionVoiceTerminalState.SUCCEEDED, ingress.responses(call.requestId).last().terminalState)
            }
            val session = UUID.randomUUID()
            val memory = MutableStateFlow<OrionWrittenDraft.Memory?>(null)
            preview.watch(session, MutableStateFlow(null), MutableStateFlow(null), memory = memory)
            val preference = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), session,
                "Orion, guarda na memória que prefiro café sem açúcar.", true, "pt-BR", at, OrionVoiceSource.PUSH_TO_TALK, 0, trace)
            assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(preference))
            ingress.drain()
            assertEquals("prefiro café sem açúcar.", memory.value?.content)
            assertTrue(ingress.responses(preference.requestId).first().textDelta.orEmpty().contains("Memórias"))
            assertFalse(started.isCompleted)
            assertEquals(0, db.ingress().count())
            preview.stop(session)

            var history = emptyList<network.orion.core.orchestrator.chat.OrionChatTurn>()
            for ((spoken, expected) in listOf("Pô, quanto é quinze vezes três." to "45", "E mais dois." to "47")) {
                val turn = UUID.randomUUID()
                preview.watch(turn, MutableStateFlow(null), MutableStateFlow(null), conversation = history)
                val call = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), turn, spoken, true,
                    "pt-BR", at, OrionVoiceSource.PUSH_TO_TALK, 0, trace)
                assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(call))
                ingress.drain()
                assertEquals(expected, ingress.responses(call.requestId).first().textDelta)
                history = preview.conversationAfter(turn)
                assertEquals(network.orion.core.model.OrionMemoryOrigin.SYSTEM_DERIVED, history.last().origin)
                preview.stop(turn)
            }
            assertFalse(started.isCompleted)
            assertEquals(0, db.ingress().count())

            val request = VoiceUtteranceRequest(IpcSchemaVersion(1), id, UUID.randomUUID(), "Tudo bem?", true,
                "pt-BR", at, OrionVoiceSource.PUSH_TO_TALK, 0, trace)
            assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request))
            assertFalse(started.isCompleted)
            ingress.drain()
            withTimeout(5_000) { started.await() }
            elapsed += 16.seconds
            assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, ingress.submit(request))
            assertEquals(OrionVoiceResponseKind.STATUS, ingress.responses(id).single().kind)
            assertTrue(ingress.cancel(id))
            finish.complete("Resposta tardia")
            assertEquals(OrionVoiceTerminalState.CANCELLED, ingress.responses(id).single().terminalState)
        } finally {
            ingress.closeConversation()
            db.close()
        }
    }

    @Test fun readOnlyVoiceWorkWaitsInMemoryAndExpiresWithoutReplayingAfterRecovery() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val at = Instant.parse("2026-11-21T12:00:00Z")
        val elapsed = TestTimeSource()
        val barrier = StartupBarrier()
        val ticket = barrier.beginRecovery()
        var readiness = CoreReadiness.RECOVERING
        var queries = 0
        val crypto = OrionFieldEncryption(object : FieldKeyProvider {
            override fun currentKey() = error("An ephemeral read must not request a key.")
            override fun keyForVersion(version: Int) = error("An ephemeral read must not decrypt anything.")
        })
        val db = Room.inMemoryDatabaseBuilder(app, OrionDatabase::class.java).build()
        try {
            fun ingress() = OrionVoiceIngress(db, crypto, WallClock { at }, barrier, { readiness }, { true },
                { ++queries; 50 }, { 2 }, { error("A query must not prepare an action.") }, timeSource = elapsed)
            val live = ingress()
            fun request(text: String = "bateria", id: UUID = UUID.randomUUID()) = VoiceUtteranceRequest(
                IpcSchemaVersion(1), id, UUID.randomUUID(), text, true, "pt-BR", at,
                OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID(),
            )
            val expired = request()
            assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, live.submit(expired))
            live.drain()
            assertEquals(0, queries)
            assertEquals(OrionVoiceResponseKind.STATUS, live.responses(expired.requestId).single().kind)
            elapsed += 91.seconds
            assertEquals(OrionVoiceTerminalState.TIMED_OUT, live.responses(expired.requestId).single().terminalState)

            val accepted = request()
            assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, live.submit(accepted))
            assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, live.submit(accepted))
            assertEquals(OrionVoiceAdmission.REJECTED_INVALID, live.submit(request("listar tarefas", accepted.requestId)))
            readiness = CoreReadiness.DEGRADED_SAFE
            assertTrue(barrier.releaseAfterRecovery(ticket, readiness))
            repeat(2) { live.drain() }
            assertEquals(1, queries)
            assertEquals("Bateria em 50 por cento.", live.responses(accepted.requestId).first().textDelta)
            assertEquals(OrionVoiceTerminalState.SUCCEEDED, live.responses(accepted.requestId).last().terminalState)
            assertEquals(0, db.ingress().count())
            assertTrue(ingress().responses(accepted.requestId).isEmpty())

            repeat(62) { assertEquals(OrionVoiceAdmission.ACCEPTED, live.submit(request())) }
            assertEquals(OrionVoiceAdmission.CORE_UNAVAILABLE, live.submit(request()))
            assertEquals(0, db.ingress().count())
            elapsed += 221.seconds
            assertEquals(OrionVoiceAdmission.ACCEPTED, live.submit(request()))
        } finally { db.close() }
    }

    @Test fun partialNeverEnqueuesAndRecoveryProcessesFinalOnlyOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var at = Instant.parse("2026-11-21T12:00:00Z")
        val clock = WallClock { at }
        val barrier = StartupBarrier()
        val ticket = barrier.beginRecovery()
        var readiness = CoreReadiness.RECOVERING
        var proposals = 0
        val key = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32) { it.toByte() }, "AES"))
        val crypto = OrionFieldEncryption(object : FieldKeyProvider {
            override fun currentKey() = key
            override fun keyForVersion(version: Int) = key
        })
        val db = Room.inMemoryDatabaseBuilder(context, OrionDatabase::class.java).build()
        try {
            val actions = OrionActionStore(db, crypto, clock)
            val policy = IdempotencyKeyPolicy("MAIN_UI", "task.create", java.time.Duration.ofDays(90), 1,
                OrionActionStore.IDEMPOTENCY_UNIQUE_CONSTRAINT)
            fun createIngress() = OrionVoiceIngress(db, crypto, clock, barrier, { readiness }, { true },
                { 70 }, { 0 }, { task ->
                    proposals++
                    val action = OrionCreateTaskActionStore.normalized(UUID.randomUUID(), task, OrionCreateTaskPolicy.POLICY_VERSION)
                    val registered = actions.register(action, policy, task.idempotencyKey.toString(), task.correlationId,
                        Sensitivity.SENSITIVE, true)
                    check(registered.outcome == ActionStoreOutcome.REGISTERED)
                    actions.requireConfirmation(action.actionId, 0).outcome == ActionStoreOutcome.APPLIED
                })
            val ingress = createIngress()
            val id = UUID.randomUUID()
            val session = UUID.randomUUID()
            val trace = UUID.randomUUID()
            fun utterance(final: Boolean, text: String = "criar tarefa estudar") =
                VoiceUtteranceRequest(IpcSchemaVersion(1), id, session, text, final, "pt-BR", at,
                    OrionVoiceSource.PUSH_TO_TALK, 0, trace)
            assertEquals(OrionVoiceAdmission.REJECTED_INVALID, ingress.submit(utterance(false)))
            assertEquals(0, db.ingress().count())
            assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, ingress.submit(utterance(true)))
            val encrypted = checkNotNull(db.ingress().find(id.toString())).payloadEnvelope
            assertTrue(encrypted.isNotEmpty())
            assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, ingress.submit(utterance(true)))
            assertEquals(OrionVoiceAdmission.REJECTED_INVALID, ingress.submit(utterance(true, "criar tarefa: alterar")))
            val cancelledId = UUID.randomUUID()
            val cancelled = VoiceUtteranceRequest(IpcSchemaVersion(1), cancelledId, session,
                "criar tarefa cancelar", true, "pt-BR", at, OrionVoiceSource.PUSH_TO_TALK, 0, trace)
            assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, ingress.submit(cancelled))
            assertTrue(ingress.cancel(cancelledId))
            assertTrue(checkNotNull(db.ingress().find(cancelledId.toString())).payloadEnvelope.isEmpty())
            assertEquals(OrionVoiceTerminalState.CANCELLED, ingress.responses(cancelledId).single().terminalState)
            ingress.drain()
            assertEquals(0, proposals)
            assertEquals(OrionVoiceResponseKind.STATUS, ingress.responses(id).single().kind)
            readiness = CoreReadiness.DEGRADED_SAFE
            assertTrue(barrier.releaseAfterRecovery(ticket, readiness))
            repeat(2) { ingress.drain() }
            assertEquals(1, proposals)
            val responses = ingress.responses(id)
            assertEquals(listOf(1L, 2L), responses.map { it.sequence })
            assertTrue(responses.all { it.requiresConfirmation })
            assertEquals(OrionVoiceTerminalState.SUCCEEDED, responses.last().terminalState)
            assertFalse(ingress.cancel(id))
            assertTrue(checkNotNull(db.ingress().find(id.toString())).payloadEnvelope.isEmpty())

            val restarted = createIngress()
            val recovered = restarted.responses(id)
            assertEquals(responses.first().textDelta, recovered.first().textDelta)
            assertEquals(listOf(1L, 2L), recovered.map { it.sequence })
            assertTrue(recovered.all { it.requiresConfirmation })
            assertEquals(OrionVoiceTerminalState.SUCCEEDED, recovered.last().terminalState)
            assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, restarted.submit(utterance(true)))
            assertEquals(OrionVoiceAdmission.REJECTED_INVALID, restarted.submit(utterance(true, "criar tarefa: alterar")))
            restarted.drain()
            assertEquals(1, proposals)

            // Simulate a terminal voice row written before this change. Retention clears only its content.
            db.openHelper.writableDatabase.execSQL("UPDATE orion_ingress_envelopes SET payloadEnvelope = ? WHERE ingressId = ?",
                arrayOf(encrypted, id.toString()))
            val epoch = at.toEpochMilli()
            val pruned = db.retention().prune(epoch, 0, 0, 0, 0, 0, 100, 1)
            assertEquals(1, pruned.voicePayloadsErased)
            assertTrue(pruned.needsContinuation(1))
            assertTrue(checkNotNull(db.ingress().find(id.toString())).payloadEnvelope.isEmpty())
            assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, restarted.submit(utterance(true)))

            fun submitText(text: String): UUID {
                val requestId = UUID.randomUUID()
                assertEquals(OrionVoiceAdmission.ACCEPTED, restarted.submit(VoiceUtteranceRequest(
                    IpcSchemaVersion(1), requestId, session, text, true, "pt-BR", at,
                    OrionVoiceSource.PUSH_TO_TALK, 0, trace)))
                return requestId
            }
            val rejectedId = UUID.randomUUID()
            val tooLong = "criar tarefa: " + "x".repeat(OrionCreateTaskPreparer.MAX_TITLE_UTF8_BYTES + 1)
            assertEquals(OrionVoiceAdmission.REJECTED_INVALID, restarted.submit(VoiceUtteranceRequest(
                IpcSchemaVersion(1), rejectedId, session, tooLong, true, "pt-BR", at,
                OrionVoiceSource.PUSH_TO_TALK, 0, trace)))
            assertNull(db.ingress().find(rejectedId.toString()))
            val expiredId = submitText("criar tarefa expirar")
            at = at.plusSeconds(91)
            restarted.drain()
            assertEquals(OrionVoiceTerminalState.TIMED_OUT, restarted.responses(expiredId).single().terminalState)
            assertTrue(checkNotNull(db.ingress().find(expiredId.toString())).payloadEnvelope.isEmpty())
            val queryId = submitText("bateria")
            restarted.drain()
            assertTrue(createIngress().responses(queryId).isEmpty())
            assertEquals(1, proposals)

            val naturalTask = submitText("Orion, você pode adicionar comprar pão à minha lista de tarefas?")
            repeat(2) { restarted.drain() }
            assertEquals(2, proposals)
            val proposed = checkNotNull(db.actions().findByKey(policy.scope, naturalTask.toString()))
            assertEquals(network.orion.core.actions.ActionStatus.NEEDS_CONFIRMATION, proposed.status)
            assertEquals(proposed.actionId, db.actions().taskConfirmations(10).single { it.idempotencyKey == naturalTask.toString() }.actionId)
            val naturalReply = restarted.responses(naturalTask)
            assertEquals(OrionVoiceTerminalState.SUCCEEDED, naturalReply.last().terminalState)
            assertTrue(naturalReply.all { it.requiresConfirmation })
        } finally { db.close() }
    }
}
