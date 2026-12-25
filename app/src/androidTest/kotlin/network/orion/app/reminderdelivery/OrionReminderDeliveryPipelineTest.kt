package network.orion.app.reminderdelivery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import network.orion.app.OrionMaintenancePasses
import network.orion.app.chat.OrionWrittenDraft
import network.orion.app.chat.parseWrittenDraft
import network.orion.app.notifications.*
import network.orion.app.reminders.OrionReminderAdmissionOwner
import network.orion.app.reminders.OrionReminderKernel
import network.orion.app.reminders.OrionReminderUiGateway
import network.orion.app.scheduling.OrionReconciliationCursors
import network.orion.app.scheduling.OrionSchedulingCoordinator
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.ForegroundVoiceFixture
import network.orion.app.voice.withRecordedSpeech
import network.orion.app.voice.OrionVoiceIngress
import network.orion.app.voice.OrionVoiceTranscriptPreview
import network.orion.core.ipc.IpcSchemaVersion
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.voice.ipc.OrionVoiceAdmission
import network.orion.voice.ipc.OrionVoiceWire
import network.orion.voice.service.OrionVoiceSessionState
import kotlinx.coroutines.flow.MutableStateFlow
import network.orion.app.voice.OrionSpokenReminder
import network.orion.app.voice.OrionVoiceDialogueHandoff
import network.orion.app.voice.OrionReminderQuestion
import network.orion.app.voice.OrionReminderDialogue
import network.orion.core.commands.reminders.CreateReminder
import network.orion.core.commands.reminders.CreateReminderResult
import network.orion.core.policy.reminders.OrionPolicyEvidence
import network.orion.scheduler.alarms.*
import network.orion.core.actions.*
import network.orion.core.commands.notifications.ValidatedPostNotification
import network.orion.core.common.process.OrionProcessRole
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.StartupBarrier
import network.orion.core.model.Sensitivity
import network.orion.core.model.OrionReminderRecurrenceFrequency
import network.orion.core.model.OrionReminderRecurrenceRule
import network.orion.core.orchestrator.notifications.NotificationAvailability
import network.orion.core.orchestrator.reminders.*
import network.orion.core.security.*
import network.orion.core.time.*
import network.orion.data.database.*
import network.orion.data.reminders.OrionReminderQuery
import network.orion.data.reminders.OrionReminderStore
import network.orion.skills.notifications.NotificationPostResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real SQLite, synthetic MAIN UI and platform proof. Not physical process-death qualification. */
@RunWith(AndroidJUnit4::class)
class OrionReminderDeliveryPipelineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "orion_delivery_${UUID.randomUUID()}.db"
    private lateinit var db: OrionDatabase
    private lateinit var pipeline: OrionReminderDeliveryPipeline
    private lateinit var gateway: ReminderDeliveryGateway
    private lateinit var channel: OrionReminderDeliveryAdmissions.UiChannel
    private val barrier = StartupBarrier()
    private var zone: ZoneId = ZoneOffset.UTC
    private var wall = Instant.parse("2026-11-07T10:00:00Z")
    private var wallStepMillis = 0L
    private var monotonic = MonotonicInstant(BootSessionId(7), 100)
    private var permission = true
    private var present = true
    private val spoken = mutableListOf<String>()
    private val authorizedReminders = mutableListOf<UUID>()
    private var ambientRevision: Long? = 1
    private var attributedRequest: VoiceUtteranceRequest? = null
    private var beforeSpeech: (() -> Unit)? = null
    private var speechResult = NotificationPostResult.POSTED
    private val speaker = OrionReminderSpeaker { _, text, permit ->
        check(!db.inTransaction() && !Thread.holdsLock(barrier))
        beforeSpeech?.invoke()
        if (!permit.allows()) NotificationPostResult.NOT_INVOKED else speechResult.also {
            if (it != NotificationPostResult.NOT_INVOKED) spoken += text
        }
    }
    private var invocations = 0
    private var result = NotificationPostResult.POSTED
    private var beforePermit: (() -> Unit)? = null
    private var afterInvocation: (() -> Unit)? = null
    private var duringAvailability: (() -> Unit)? = null
    private val clock = object : OrionClock {
        override fun wallNow() = wall.also { wall = it.plusMillis(wallStepMillis) }
        override fun monotonicNow() = monotonic
    }
    private val keys = object : FieldKeyProvider {
        override fun currentKey() = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32) { it.toByte() }, "AES"))
        override fun keyForVersion(version: Int) = currentKey()
    }
    private val encryption = OrionFieldEncryption(keys)
    private val poster = object : OrionNotificationPoster {
        override fun permissionGranted() = permission
        override fun availability(): NotificationAvailability {
            duringAvailability?.also { duringAvailability = null }?.invoke()
            return if (permission) NotificationAvailability.AVAILABLE else NotificationAvailability.PERMISSION_DENIED
        }
        override fun post(actionId: UUID, notification: ValidatedPostNotification,
            permit: OrionNotificationInvocationPermit): NotificationPostResult {
            assertFalse(db.inTransaction()); assertFalse(Thread.holdsLock(barrier))
            beforePermit?.invoke()
            if (!permit.allows()) return NotificationPostResult.NOT_INVOKED
            if (result != NotificationPostResult.NOT_INVOKED) invocations++
            afterInvocation?.invoke()
            assertEquals("O.R.I.O.N.", notification.title)
            assertEquals("Você tem um lembrete.", notification.body)
            return result
        }
    }
    @Before fun open() {
        db = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
        barrier.releaseAfterRecovery(barrier.beginRecovery(), CoreReadiness.DEGRADED_SAFE)
        pipeline = OrionReminderDeliveryPipeline(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE },
            { true }, OrionProcessRole.MAIN, { present }, poster, speaker = speaker, currentZone = { zone },
            qualifiedAmbientGrant = object : OrionQualifiedAmbientGrant {
                override fun currentRevision() = ambientRevision
                override fun attributedRevision(request: VoiceUtteranceRequest) = ambientRevision.takeIf { request === attributedRequest }
            }, onAuthorized = { authorizedReminders += it })
        channel = pipeline.openUiChannel().apply { onResumed(true); onWindowFocus(true) }
        gateway = pipeline.gateway(channel)
    }
    @After fun close() { channel.close(); db.close(); context.deleteDatabase(name) }
    private fun create(at: Instant = wall.plusSeconds(60)): UUID {
        val id = UUID.randomUUID()
        OrionReminderStore(db, encryption, clock).create(id, byteArrayOf(1), Sensitivity.SENSITIVE,
            at, ZoneOffset.UTC, UUID.randomUUID())
        return id
    }
    private suspend fun enable(id: UUID): ReminderDeliveryPreview {
        val prepared = gateway.prepare(id, checkNotNull(db.reminders().find(id.toString())).version)
            as ReminderDeliveryPreparation.Ready
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirm(prepared.preview))
        return prepared.preview
    }

    private suspend fun reviewSpeech(title: String, time: Instant): ReminderDeliveryPreview {
        val id = UUID.randomUUID()
        val command = network.orion.core.commands.reminders.CreateReminder(id, title, time, ZoneOffset.UTC, id, id)
        val prepared = network.orion.core.commands.reminders.OrionCreateReminderPreparer.prepare(command)
            as network.orion.core.commands.reminders.CreateReminderPreparation.Ready
        OrionReminderStore(db, encryption, clock).create(id, prepared.reminder.canonicalNormalizedArguments.toByteArray(),
            Sensitivity.SENSITIVE, time, ZoneOffset.UTC, id)
        val preview = (gateway.prepareSpoken(id, 0) as ReminderDeliveryPreparation.Ready).preview
        assertTrue(preview.spokenText!!.contains(title))
        assertEquals(ReminderDeliveryOutcome.REJECTED, gateway.confirm(preview.copy(spokenText = "Outro assunto")))
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirm(preview))
        return preview
    }

    @Test fun foregroundWorkdayNoticeSurvivesReopenAndDeliversOnce() = runBlocking {
        val dialogue = OrionReminderDialogue()
        val statement = "Devo ir ao mercado após o trabalho, me avise quinze minutos antes"
        assertTrue(dialogue.interpret(statement, wall, zone) is OrionReminderQuestion)
        val draft = dialogue.interpret("Saio às 18h", wall, zone) as OrionSpokenReminder
        val commitment = checkNotNull(draft.automaticReminder)
        val id = OrionForegroundNotice(commitment.startsAt, zone, 15, commitment.kind).id
        present = false
        assertEquals(OrionForegroundReminder.UNAVAILABLE, pipeline.automaticReminder.submit(commitment))
        assertNull(db.reminders().find(id.toString()))
        present = true
        assertTrue(pipeline.automaticReminder.submit(commitment).contains("17:45"))
        assertTrue(pipeline.automaticReminder.submit(commitment).contains("17:45"))
        assertFalse(pipeline.automaticReminder.submit(commitment.copy(interactiveLeadMinutes = 10)).contains("17:50"))
        val row = checkNotNull(db.reminders().find(id.toString()))
        assertEquals(id.toString(), row.deliveryActionId)
        channel.close()
        barrier.beginRecovery()
        db.close()
        open()
        wall = Instant.ofEpochMilli(row.scheduledAt)
        val scheduler = coordinator()
        assertNotNull(scheduler.acceptAlarm(id, 1))
        assertEquals(ReminderDeliveryOutcome.POSTED, scheduler.deliverAcceptedAlarm(id, 1))
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, 1))
        assertEquals(1, spoken.size)
    }

    @Test fun declaredMeetingCreatesOneDurableNoticeAndDeliversAtElevenTwenty() =
        verifyMeetingDelivery(11, listOf("Cara tenho uma reunião às onze e meia", "Cara tenho uma reunião às onze e meia"))

    @Test fun legacyForegroundTitleRequiresTheBoundNoticeAndExactEncryptedTitle() {
        val draft = OrionReminderDialogue().interpret("Tenho reunião às 14:30", wall, zone) as OrionSpokenReminder
        val meeting = checkNotNull(draft.automaticReminder)
        val notice = OrionForegroundNotice(meeting.startsAt, zone, 10, meeting.kind)
        pipeline.automaticReminder.submit(meeting)
        val owner = OrionReminderAdmissionOwner(OrionProcessRole.MAIN, barrier,
            { OrionPolicyEvidence.SATISFIED }, { OrionPolicyEvidence.SATISFIED })
        val query = OrionReminderKernel(db, encryption, clock, barrier, owner, { CoreReadiness.DEGRADED_SAFE }, { true }).query
        // A fresh row is also readable through the canonical reader with no legacy decoder.
        assertEquals(notice.title, network.orion.data.reminders.OrionReminderQuery(db, encryption, clock).find(notice.id)?.title)
        fun setOldContent(text: String) {
            val content = encryption.encrypt(text.toByteArray(), FieldEncryptionContext("reminder/${notice.id}", "content", 1))
            val envelope = FieldEnvelopeCodec.encode((content as FieldEncryptionResult.Encrypted).envelope)
            db.openHelper.writableDatabase.execSQL("UPDATE orion_reminders SET contentEnvelope=? WHERE reminderId=?",
                arrayOf(envelope, notice.id.toString()))
        }
        setOldContent("Outro texto")
        assertNull(query.find(notice.id)?.title)
        setOldContent(notice.title)
        assertEquals(notice.title, query.find(notice.id)?.title)
        db.openHelper.writableDatabase.execSQL("UPDATE orion_reminders SET deliveryActionId=NULL WHERE reminderId=?",
            arrayOf(notice.id.toString()))
        assertNull(query.find(notice.id)?.title)
    }

    @Test fun halfPastNoonPersistsAndDeliversOnceAcrossVoiceTurns() =
        verifyMeetingDelivery(12, listOf("Tenho uma reunião meio dia e meia", "Orion, tenho uma reunião ao meio-dia e meia."))

    @Test fun colloquialHalfPastTwoPersistsAndDeliversOnceAcrossVoiceTurns() =
        verifyMeetingDelivery(14, listOf("Tenho uma reunião duas e meia", "Tenho reunião às duas e meia.",
            "Tenho reunião 2 e meia da tarde.", "Tenho reunião às 14:30."))

    @Test fun recordedFourThirtyMeetingPersistsInTheFalarSession() {
        val fixture = InstrumentationRegistry.getArguments().getString("orion_voice_fixture")
        assumeTrue(fixture == "four_thirty_meeting")
        var transcript = ""
        withRecordedSpeech(fixture, shortTurn = true) { decode, _, _ ->
            transcript = checkNotNull(decode("quatro-e-meia-meeting").first)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("synthetic_hypothesis", transcript)
            })
        }
        verifyFourThirtyConversation(transcript)
    }

    @Test fun malformedSpokenClockNeedsRepairAndOwnershipBeforeSaving() =
        verifyFourThirtyConversation("Tem uma reunião 4h6.", needsTimeRepair = true)

    @Test fun normalizedSpokenClockConfirmsTheAfternoonMeetingBeforeSaving() =
        verifyFourThirtyConversation("Tem uma reunião 4h30.")

    @Test fun declaredFourThirtyMeetingBypassesConversationAndPersistsInOneVoiceTurn() =
        verifyFourThirtyConversation("Tenho uma reunião quatro e meia.")

    @Test fun completeChatRequestSchedulesWithoutReviewAndReplayKeepsTheOriginalTitle() {
        val draft = parseWrittenDraft("Me lembre de ligar para Ana daqui a dez minutos.", wall, zone) as OrionWrittenDraft.Reminder
        val command = checkNotNull(checkNotNull(draft.requested).requestedCommand(UUID.randomUUID(), wall, zone))
        channel.onWindowFocus(false)
        assertEquals(OrionForegroundReminder.UNAVAILABLE, pipeline.automaticReminder.submitRequested(command))
        assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
        channel.onWindowFocus(true)
        wallStepMillis = 1
        val receipt = pipeline.automaticReminder.submitRequested(command)
        assertTrue(receipt, receipt.contains("programado"))
        assertEquals(receipt, pipeline.automaticReminder.submitRequested(command))
        assertFalse(pipeline.automaticReminder.submitRequested(command.copy(title = "Outro assunto")).contains("programado"))
        val row = db.reminderSchedules().schedulingPage().single()
        assertEquals(command.scheduledAt.toEpochMilli(), row.scheduledAt)
        val action = checkNotNull(db.actions().find(command.reminderId.toString()))
        assertTrue(checkNotNull(action.confirmedAt) > action.createdAt)
        val query = network.orion.data.reminders.OrionReminderQuery(db, encryption, clock)
        assertEquals("ligar para Ana", query.find(command.reminderId)?.title)
    }

    @Test fun spokenAssentCompletesTheExistingRequestAndReplaysWithoutDuplicateDelivery() = runBlocking {
        zone = ZoneId.systemDefault()
        val day = java.time.LocalDate.of(2026, 11, 7)
        wall = day.atTime(10, 0).atZone(zone).toInstant()
        val ui = ForegroundVoiceFixture()
        var cortexCalls = 0
        val ingress = OrionVoiceIngress(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE }, { true },
            { 60 }, { 0 }, { error("Unexpected task") }, conversationScope = this,
            answerQuestion = { _, _, _ -> cortexCalls++; null }, transcriptPreview = ui.preview,
            scheduleDialogueReminder = pipeline.automaticReminder::submitFromVoice)
        try {
            ui.main { ui.controller.begin() }
            fun say(text: String): VoiceUtteranceRequest {
                val turn = ui.voice.turns.last()
                ui.emit(turn, OrionVoiceSessionState.LISTENING)
                val request = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), UUID.fromString(turn.id),
                    text, true, "pt-BR", wall, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
                assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request))
                ingress.drain()
                val reply = checkNotNull(ingress.responses(request.requestId).first().textDelta)
                ui.emit(turn, OrionVoiceSessionState.SUCCEEDED, reply)
                return request
            }
            say("Orion, coloque um embrete para ligar para Enbridge hoje às onze da manhã.")
            assertTrue(checkNotNull(ui.completedReply).endsWith('?'))
            assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
            assertEquals(2, ui.voice.turns.size)

            val accepted = say("Sim, pode criar.")
            assertTrue(checkNotNull(ui.completedReply).contains("programado"))
            assertEquals(2, ui.voice.turns.size)
            assertEquals(0, cortexCalls)
            assertNull(ui.controller.reminder.value)
            assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, ingress.submit(accepted))
            ingress.drain()
            val row = db.reminderSchedules().schedulingPage().single()
            val id = UUID.fromString(row.reminderId)
            assertEquals(day.atTime(11, 0).atZone(zone).toInstant().toEpochMilli(), row.scheduledAt)
            val query = network.orion.data.reminders.OrionReminderQuery(db, encryption, clock)
            assertEquals("ligar para Enbridge", query.find(id)?.title)
            assertFalse(checkNotNull(db.actions().find(row.reminderId)).requiresConfirmation)

            channel.close()
            barrier.beginRecovery()
            db.close()
            open()
            val scheduler = coordinator(register = true)
            assertTrue(scheduler.reconcileOne(id))
            wall = Instant.ofEpochMilli(row.scheduledAt)
            assertEquals(id.toString(), db.reminderSchedules().dueDeliveryPage(now = row.scheduledAt).single().reminderId)
            assertNotNull(scheduler.acceptAlarm(id, 1))
            assertEquals(ReminderDeliveryOutcome.POSTED, scheduler.deliverAcceptedAlarm(id, 1))
            assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, 1))
            assertEquals(1, invocations)
            assertTrue(spoken.isEmpty())
        } finally {
            ui.main { ui.controller.close() }
            ingress.closeConversation()
        }
    }

    @Test fun acceptedVoiceReminderRecoversWhenTheDomainDrainNeverStarted() {
        val session = UUID.randomUUID()
        val preview = OrionVoiceTranscriptPreview().apply { watch(session, MutableStateFlow(null), MutableStateFlow(null)) }
        val id = UUID.randomUUID()
        val request = VoiceUtteranceRequest(IpcSchemaVersion(1), id, session, "Me lembre de ligar daqui a dez minutos.",
            true, "pt-BR", wall, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
        val ingress = OrionVoiceIngress(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE }, { true },
            { 60 }, { 0 }, { error("Unexpected task") }, transcriptPreview = preview, scheduleDialogueReminder = { notice ->
                val handoff = pipeline.automaticReminder.submitFromVoice(notice)
                assertNotNull(handoff.afterCommit)
                OrionVoiceDialogueHandoff(handoff.message)
            })
        assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request))
        assertEquals(1, db.ingress().queued(10).size)
        ingress.drain()
        assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
        assertEquals(DurableIngressStatus.QUEUED, db.ingress().find(id.toString())?.status)
        channel.close()
        barrier.beginRecovery()
        db.close()
        open()
        repeat(2) { pipeline.drainUi(25) }
        val row = db.reminderSchedules().schedulingPage().single()
        assertEquals(id.toString(), row.reminderId)
        assertEquals(wall.plusSeconds(600).toEpochMilli(), row.scheduledAt)
        assertEquals(DurableIngressStatus.CONSUMED, db.ingress().find(id.toString())?.status)
    }

    private fun verifyFourThirtyConversation(transcript: String, needsTimeRepair: Boolean = false) = runBlocking {
        zone = ZoneId.systemDefault()
        val day = java.time.LocalDate.of(2026, 11, 7)
        wall = day.atTime(10, 0).atZone(zone).toInstant()
        val ui = ForegroundVoiceFixture()
        var cortexCalls = 0
        val ingress = OrionVoiceIngress(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE }, { true },
            { 60 }, { 0 }, { error("Unexpected task") }, conversationScope = this,
            answerQuestion = { _, _, _ -> cortexCalls++; "Sim, tem uma reunião quatro e meia." },
            transcriptPreview = ui.preview, scheduleDialogueReminder = pipeline.automaticReminder::submitFromVoice)
        var answeredTurns = 0
        suspend fun say(text: String): String {
            // Falar owns the active session and opens a fresh one only when the user needs to answer.
            assertEquals(answeredTurns + 1, ui.voice.turns.size)
            val turn = ui.voice.turns.last()
            ui.emit(turn, OrionVoiceSessionState.LISTENING)
            val request = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), UUID.fromString(turn.id),
                text, true, "pt-BR", wall, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
            val decoded = checkNotNull(OrionVoiceWire.readRequest(OrionVoiceWire.request(request)))
            assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(decoded))
            ui.preview.publish(decoded)
            ingress.drain()
            yield()
            assertEquals("A meeting turn reached the free-form Cortex reply", 0, cortexCalls)
            assertEquals(text, ui.controller.transcript.value)
            val reply = checkNotNull(ingress.responses(request.requestId).first().textDelta)
            answeredTurns++
            ui.emit(turn, OrionVoiceSessionState.SUCCEEDED, reply)
            return checkNotNull(ui.completedReply)
        }
        try {
            ui.main { ui.controller.begin() }
            var reply = say(transcript)
            if (needsTimeRepair || reply.contains("horário", ignoreCase = true) && !reply.contains("16:30")) {
                assertTrue(reply, reply.endsWith('?') && reply.contains("horário", ignoreCase = true))
                assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
                reply = say("Quatro e meia.")
            }
            if (transcript.startsWith("Tem ", ignoreCase = true)) {
                assertTrue(reply, reply.endsWith('?') && reply.contains("16:30"))
                assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
                reply = say("Sim.")
            }
            assertEquals("Vou te lembrar hoje às 16:20 da reunião das 16:30.", reply)
            val saved = db.reminderSchedules().schedulingPage().single()
            val id = UUID.fromString(saved.reminderId)
            val query = network.orion.data.reminders.OrionReminderQuery(db, encryption, clock)
            assertEquals("Reunião às 16:30", query.find(id)?.title)
            assertEquals(day.atTime(16, 20).atZone(zone).toInstant().toEpochMilli(), saved.scheduledAt)
            assertEquals(id.toString(), saved.deliveryActionId)
            assertEquals(answeredTurns, ui.voice.turns.size)
        } finally {
            ui.main { ui.controller.close() }
            ingress.closeConversation()
        }
    }

    @Test fun impersonalHalfPastTwoNeedsSpokenOwnershipBeforePersistingTheNotice() =
        verifyMeetingDelivery(14, listOf("Sim.", "Tenho uma reunião duas e meia")) { send ->
            for (text in listOf("Não tem uma reunião duas e meia.", "A Ana tem uma reunião duas e meia?")) {
                send(text)
                send("Sim.")
                assertTrue(text, db.reminderSchedules().schedulingPage().isEmpty())
            }
            assertTrue(send("Tem uma reunião duas e meia?").orEmpty().contains("sua reunião"))
            assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
            assertTrue(send("Não.").orEmpty().contains("Descartei"))
            val statement = "Tem uma reunião duas e meia."
            assertTrue(send(statement).orEmpty().contains("14:30"))
            assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
            assertTrue(send("Não.").orEmpty().contains("Descartei"))
            send("Sim.")
            assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
            assertTrue(send(statement).orEmpty().contains("14:30"))
            assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
        }

    private fun verifyMeetingDelivery(hour: Int, statements: List<String>,
        beforeSchedule: ((String) -> String?) -> Unit = {}) = runBlocking {
        zone = ZoneId.systemDefault()
        val morning = java.time.LocalDate.of(2026, 11, 7)
        wall = morning.atTime(10, 0).atZone(zone).toInstant()
        val session = UUID.randomUUID()
        val preview = OrionVoiceTranscriptPreview().apply { watch(session, MutableStateFlow(null), MutableStateFlow(null)) }
        val ingress = OrionVoiceIngress(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE }, { true },
            { 60 }, { 0 }, { error("A meeting is not a task") }, transcriptPreview = preview,
            scheduleDialogueReminder = pipeline.automaticReminder::submitFromVoice)
        fun send(statement: String): String? {
            val request = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), session,
                statement, true, "pt-BR", wall, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
            assertEquals(OrionVoiceAdmission.ACCEPTED, ingress.submit(request))
            ingress.drain()
            return ingress.responses(request.requestId).first().textDelta
        }
        beforeSchedule(::send)
        for (statement in statements) {
            assertEquals("Vou te lembrar hoje às ${hour}:20 da reunião das ${hour}:30.", send(statement))
        }
        val row = db.reminderSchedules().schedulingPage().single()
        val id = UUID.fromString(row.reminderId)
        assertEquals(morning.atTime(hour, 20).atZone(zone).toInstant().toEpochMilli(), row.scheduledAt)
        assertEquals(id.toString(), row.deliveryActionId)
        channel.close()
        barrier.beginRecovery()
        db.close()
        open()
        val scheduler = coordinator(register = true)
        assertTrue(scheduler.reconcileOne(id))
        val scheduled = checkNotNull(db.reminderSchedules().find(id.toString()))
        assertTrue(scheduled.registrationConfirmed)
        assertEquals(1L, scheduled.lastScheduledGeneration)
        wall = Instant.ofEpochMilli(row.scheduledAt)
        assertTrue(db.reminderSchedules().dueDeliveryPage(now = row.scheduledAt).any { it.reminderId == id.toString() })
        assertNotNull(scheduler.acceptAlarm(id, 1))
        assertEquals(ReminderDeliveryOutcome.POSTED, scheduler.deliverAcceptedAlarm(id, 1))
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, 1))
        assertEquals(listOf("Você tem uma reunião às ${hour}:30."), spoken)
    }

    @Test fun confirmedMeetingAndErrandAreSpokenOnceAtTheirTime() = runBlocking {
        zone = ZoneId.of("America/Sao_Paulo")
        val dialogue = OrionReminderDialogue()
        fun say(text: String) = parseWrittenDraft(text, wall, zone, dialogue)
        val meeting = say("Tenho uma reunião com a Ana às 19h") as OrionWrittenDraft.Reminder
        assertTrue(say("Preciso ir ao mercado depois do trabalho") is OrionWrittenDraft.AskTime)
        val grocery = say("Saio às 18h30") as OrionWrittenDraft.Reminder
        val owner = OrionReminderAdmissionOwner(OrionProcessRole.MAIN, barrier,
            { OrionPolicyEvidence.SATISFIED }, { OrionPolicyEvidence.SATISFIED })
        val creationChannel = owner.openUiChannel().apply { onResumed(true); onWindowFocus(true) }
        val kernel = OrionReminderKernel(db, encryption, clock, barrier, owner, { CoreReadiness.DEGRADED_SAFE }, { true })
        val creation = OrionReminderUiGateway(creationChannel, { kernel }, clock)
        val examples = listOf(meeting to "Lembrete das 18h. Reunião com a Ana às 19h",
            grocery to "Lembrete das 18h20. Ir ao mercado")
        val authorized = examples.map { (draft, expectedSpeech) ->
            val due = checkNotNull(draft.civilTime)
            val id = UUID.randomUUID()
            val command = CreateReminder(id, draft.title, due.toInstant(), due.zone, id, UUID.randomUUID())
            assertEquals(CreateReminderResult.QUEUED, creation.create(command))
            val pending = creation.pending().single()
            assertNull(db.reminders().find(id.toString()))
            assertEquals(ReminderOperationOutcome.APPLIED, creation.confirm(pending.actionId, pending.version))
            val row = checkNotNull(db.reminders().find(id.toString()))
            val preview = (gateway.prepareSpoken(id, row.version) as ReminderDeliveryPreparation.Ready).preview
            assertEquals(expectedSpeech, preview.spokenText)
            assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirm(preview))
            assertFalse(pipeline.dueAllowed(preview.actionId))
            preview
        }
        creationChannel.close()
        channel.close()
        barrier.beginRecovery()
        db.close()
        open()
        val coordinator = coordinator()
        for (preview in authorized) {
            wall = preview.scheduledAt
            assertNotNull(coordinator.acceptAlarm(preview.reminderId, preview.generation))
            assertEquals(ReminderDeliveryOutcome.POSTED, coordinator.deliverAcceptedAlarm(preview.reminderId, preview.generation))
            assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(preview.reminderId, preview.generation))
            val fired = checkNotNull(db.reminders().find(preview.reminderId.toString()))
            assertEquals(ReminderStatus.FIRED, fired.status)
            assertEquals(1, spoken.count { it == preview.spokenText })
        }
        assertEquals(listOf(Instant.parse("2026-11-07T21:00:00Z"), Instant.parse("2026-11-07T21:20:00Z")),
            authorized.map { it.scheduledAt })
        assertEquals(0, invocations)
    }

    private fun coordinator(core: Mutex = Mutex(), register: Boolean = false): OrionSchedulingCoordinator {
        val cursors = object : OrionReconciliationCursors {
            override suspend fun read(name: String): String? = null
            override suspend fun write(name: String, cursor: String?) = Unit
        }
        val alarms = object : OrionReminderAlarmPort {
            override fun schedule(token: OrionAlarmToken, triggerAt: Instant, requirements: AlarmRequirements) =
                if (register) AlarmRegistrationResult.Registered(OrionAlarmStrategy(ExactAlarmCapability {
                    ExactAlarmAvailability.UNAVAILABLE
                }).select(requirements)) else AlarmRegistrationResult.Unavailable
            override fun cancel(token: OrionAlarmToken) = true
        }
        return OrionSchedulingCoordinator(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE },
            { true }, cursors, pipeline, alarms, core = core)
    }

    @Test fun secondAlarmCanCompleteWhileMaintenanceAwaitsSpeech() = runBlocking {
        val first = reviewSpeech("Consulta", wall.plusSeconds(60))
        val next = enable(create(wall.plusSeconds(120)))
        val core = Mutex()
        val coordinator = coordinator(core)
        val maintenance = OrionMaintenancePasses(core)
        val speaking = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        beforeSpeech = {
            speaking.complete(Unit)
            check(release.await(15, TimeUnit.SECONDS))
        }
        wall = first.scheduledAt
        val pass = async(Dispatchers.IO) {
            maintenance.run({ coordinator }, { it.deliverDue() }) { _, result -> result.healthy }
        }
        try {
            withTimeout(5_000) {
                speaking.await()
                wall = next.scheduledAt
                core.withLock {
                    assertEquals(ActionStatus.RUNNING, db.actions().find(first.actionId.toString())?.status)
                    assertNotNull(coordinator.acceptAlarm(next.reminderId, next.generation))
                }
                assertEquals(ReminderDeliveryOutcome.POSTED, coordinator.deliverAcceptedAlarm(next.reminderId, next.generation))
                assertEquals(ReminderStatus.FIRED, db.reminders().find(next.reminderId.toString())?.status)
                assertFalse(pass.isCompleted)
            }
        } finally {
            release.countDown()
        }
        assertTrue(pass.await())
        assertEquals(ActionStatus.SUCCEEDED, db.actions().find(first.actionId.toString())?.status)
        assertEquals(listOf(first.spokenText), spoken)
        assertEquals(1, invocations)
    }

    @Test fun unavailableAudioQuietHoursAndLateArrivalFallBackToText() = runBlocking {
        for ((offset, late) in listOf(60L to 0L, 120L to 1800L, 43200L to 0L)) {
            val preview = reviewSpeech("Ir ao mercado", wall.plusSeconds(offset))
            speechResult = if (offset == 60L) NotificationPostResult.NOT_INVOKED else NotificationPostResult.POSTED
            wall = preview.scheduledAt.plusSeconds(late)
            assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(preview.reminderId, preview.generation))
        }
        assertTrue(spoken.isEmpty())
        assertEquals(3, invocations)
        val since = wall.minusSeconds(86_400).toEpochMilli()
        assertEquals(3, db.events().reminderSpeechFallbacks(since, wall.toEpochMilli()))
        assertEquals(OrionEventDao.REMINDER_SPEECH_FALLBACK, db.events().latestReminderAudioOutcome(since, wall.toEpochMilli()))
        val next = reviewSpeech("Consulta", wall.plusSeconds(43_200))
        wall = next.scheduledAt
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(next.reminderId, next.generation))
        assertEquals(OrionEventDao.REMINDER_SPOKEN, db.events().latestReminderAudioOutcome(since, wall.toEpochMilli()))
    }

    private fun ambientObservation(text: String = "Tenho uma reunião amanhã às 19h.", at: Instant = wall) =
        VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), UUID.randomUUID(), text, true, "pt-BR", at,
            OrionVoiceSource.AMBIENT_QUALIFICATION, 0, UUID.randomUUID())

    private fun attributedMeeting(): Pair<UUID, OrionAmbientCommitment> {
        val request = ambientObservation()
        val meeting = checkNotNull(OrionAmbientCommitment.parse(request.text, wall, zone))
        attributedRequest = request
        assertEquals(OrionVoiceAdmission.ACCEPTED, pipeline.submitAmbientObservation(request, zone))
        assertEquals(OrionVoiceAdmission.DUPLICATE_REQUEST, pipeline.submitAmbientObservation(request, zone))
        val id = UUID.fromString(db.reminderSchedules().schedulingPage().single().reminderId)
        assertEquals(listOf(id), authorizedReminders)
        val query = OrionReminderQuery(db, encryption, clock)
        assertEquals("Reunião às 19h · Compromisso inferido", query.find(id)?.title)
        return id to meeting
    }

    @Test fun attributedMeetingSpeaksAtSixExactlyOnceWhileGrantIsCurrent() {
        val (id, meeting) = attributedMeeting()
        // A second, independently attributed capture of the same event keeps the existing alarm generation.
        val repeat = ambientObservation()
        attributedRequest = repeat
        assertEquals(OrionVoiceAdmission.ACCEPTED, pipeline.submitAmbientObservation(repeat, zone))
        assertEquals(listOf(id), authorizedReminders)
        assertEquals(id.toString(), db.reminderSchedules().schedulingPage().single().reminderId)
        db.close()
        open()
        val scheduler = coordinator(register = true)
        assertTrue(scheduler.reconcileOne(id))
        wall = meeting.noticeAt
        assertEquals(18, wall.atZone(ZoneOffset.UTC).hour)
        assertTrue(pipeline.dueAllowed(id))
        repeat(2) { assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, 1)) }
        assertEquals(listOf("Senhor, não se esqueça da reunião às 19h."), spoken)
        assertEquals(0, invocations)
    }

    @Test fun rawTranscriptAndAttributedNegationCannotCreateAnAmbientReminder() {
        assertNull(pipeline.submitAmbientObservation(ambientObservation(), zone))
        val negation = ambientObservation("Não tenho uma reunião amanhã às 19h.")
        attributedRequest = negation
        assertNull(pipeline.submitAmbientObservation(negation, zone))
        val stale = ambientObservation(at = wall.minusSeconds(46))
        attributedRequest = stale
        assertEquals(OrionVoiceAdmission.REJECTED_INVALID, pipeline.submitAmbientObservation(stale, zone))
        assertEquals(0, db.ingress().count())
        assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
        assertTrue(authorizedReminders.isEmpty())
    }

    @Test fun changedAmbientGrantRejectsPendingObservationDuringRecovery() {
        val request = ambientObservation()
        attributedRequest = request
        barrier.beginRecovery()
        assertEquals(OrionVoiceAdmission.QUEUED_DURING_RECOVERY, pipeline.submitAmbientObservation(request, zone))
        assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
        ambientRevision = 2
        db.close()
        open()
        assertEquals(1, pipeline.drainUi(25))
        assertEquals(DurableIngressStatus.REJECTED, db.ingress().find(request.requestId.toString())?.status)
        assertTrue(db.reminderSchedules().schedulingPage().isEmpty())
        assertTrue(authorizedReminders.isEmpty())
    }

    @Test fun productionDefaultWithoutQualifiedProviderCannotSpeakAttributedFixture() {
        val (id, meeting) = attributedMeeting()
        wall = meeting.noticeAt
        val closed = OrionReminderDeliveryPipeline(db, encryption, clock, barrier, { CoreReadiness.DEGRADED_SAFE },
            { true }, OrionProcessRole.MAIN, { present }, poster, speaker = speaker)
        assertFalse(closed.dueAllowed(id))
        assertEquals(ReminderDeliveryOutcome.REJECTED, closed.executeDue(id, 1))
        assertEquals(ActionStatus.CONFIRMED, db.actions().find(id.toString())?.status)
        assertTrue(spoken.isEmpty())
        assertEquals(0, invocations)
    }

    @Test fun fullOutboxLeavesSpokenActionUnclaimedUntilBothEventsCanCommit() = runBlocking {
        val preview = reviewSpeech("Reunião", wall.plusSeconds(60))
        val fill = 9_999 - db.events().count()
        db.openHelper.writableDatabase.execSQL("""WITH RECURSIVE counter(n) AS (
            SELECT 1 UNION ALL SELECT n+1 FROM counter WHERE n < ?)
            INSERT INTO orion_domain_event_outbox(eventId,aggregateId,aggregateVersion,eventType,schemaVersion,
                payloadSensitivity,occurredAt,correlationId,status,attemptCount,nextAttemptAt,deliveredAt,version)
            SELECT printf('00000000-0000-0000-0000-%012x',n),?,n,'TASK_CREATED',1,'SENSITIVE',
                0,?,'DELIVERED',1,0,0,2 FROM counter""", arrayOf<Any>(fill, preview.reminderId.toString(), preview.actionId.toString()))
        wall = preview.scheduledAt
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(preview.reminderId, preview.generation))
        assertEquals(ActionStatus.CONFIRMED, db.actions().find(preview.actionId.toString())?.status)
        assertTrue(spoken.isEmpty())
        assertEquals(0, invocations)
        db.openHelper.writableDatabase.execSQL("DELETE FROM orion_domain_event_outbox WHERE eventId='00000000-0000-0000-0000-000000000001'")
        speechResult = NotificationPostResult.NOT_INVOKED
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(preview.reminderId, preview.generation))
        assertEquals(10_000, db.events().count())
        assertEquals(1, invocations)
    }

    @Test fun revocationAfterClaimBlocksBothAmbientSpeechAndFallback() {
        val (id, meeting) = attributedMeeting()
        wall = meeting.noticeAt
        beforeSpeech = { ambientRevision = 2 }
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, 1))
        assertTrue(spoken.isEmpty())
        assertEquals(0, invocations)
    }

    @Test fun ambiguousSpeechNeverPostsFallbackOrInvokesAgain() = runBlocking {
        val preview = reviewSpeech("Reunião", wall.plusSeconds(60))
        speechResult = NotificationPostResult.UNKNOWN
        wall = preview.scheduledAt
        repeat(2) { assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(preview.reminderId, preview.generation)) }
        assertEquals(listOf(preview.spokenText), spoken)
        assertEquals(0, invocations)
    }

    @Test fun oldReminderCreationAloneNeverAuthorizesNotification() {
        val id = create()
        wall = wall.plusSeconds(61)
        assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, 0))
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(0, invocations)
    }

    @Test fun explicitConfirmedOneShotFiresOnceWithoutUserPresenceAndCommitsFactAtomically() = runBlocking {
        val id = create()
        val preview = enable(id)
        assertFalse(pipeline.dueAllowed(preview.actionId))
        assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, preview.generation))
        wall = preview.scheduledAt
        present = false
        channel.onResumed(false); channel.onWindowFocus(false)
        assertTrue(pipeline.dueAllowed(preview.actionId))
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, preview.generation))
        val row = checkNotNull(db.reminders().find(id.toString()))
        assertEquals(ReminderStatus.FIRED, row.status)
        assertEquals(wall.toEpochMilli(), row.lastFiredAt)
        assertEquals(ActionStatus.SUCCEEDED, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(1, db.reminders().historicalEvents(id.toString(), row.version, "REMINDER_FIRED").size)
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, preview.generation))
        assertEquals(1, invocations)
    }

    @Test fun committedDeliveryRemainsVisibleAfterActualActionRetentionAndDatabaseReopen() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, preview.generation))
        val before = checkNotNull(db.reminders().find(id.toString()))
        wall = wall.plus(java.time.Duration.ofDays(91))
        val pruned = network.orion.data.repository.OrionRetentionMaintenance(db.retention(), clock).runBatch()
        assertEquals(1, pruned.actions)
        assertNull(db.actions().find(preview.actionId.toString()))
        fun assertHistory() {
            val summary = checkNotNull(network.orion.data.reminders.OrionReminderQuery(db, encryption, clock).find(id))
            assertEquals(network.orion.core.queries.reminders.ReminderAlertState.DELIVERED, summary.alertState)
            assertEquals(network.orion.core.queries.reminders.ReminderState.FIRED, summary.state)
            val retained = checkNotNull(db.reminders().find(id.toString()))
            assertEquals(before.version, retained.version)
            assertEquals(before.lastFiredAt, retained.lastFiredAt)
            assertArrayEquals(before.contentEnvelope, retained.contentEnvelope)
            assertEquals(1, invocations)
        }
        assertHistory()
        db.close()
        db = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
        assertHistory()
    }

    @Test fun retentionKeepsUncertainDeliveryAndNeverCreatesSuccessfulHistoryOrReplay() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        result = NotificationPostResult.UNKNOWN
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        wall = wall.plus(java.time.Duration.ofDays(91))
        assertEquals(0, network.orion.data.repository.OrionRetentionMaintenance(db.retention(), clock).runBatch().actions)
        assertEquals(ActionStatus.UNKNOWN, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(network.orion.core.queries.reminders.ReminderAlertState.UNCERTAIN,
            network.orion.data.reminders.OrionReminderQuery(db, encryption, clock).find(id)?.alertState)
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(1, invocations)
    }

    @Test fun revokedPermissionAndStartupBarrierNeverMarkReminderDelivered() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        permission = false
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, preview.generation))
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(ActionStatus.CONFIRMED, db.actions().find(preview.actionId.toString())?.status)
        permission = true; barrier.beginRecovery()
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, preview.generation))
        assertEquals(0, invocations)
    }

    @Test fun uncertainInvocationNeverRepeatsAndDoesNotBecomeFired() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        result = NotificationPostResult.UNKNOWN
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(ActionStatus.UNKNOWN, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(1, invocations)
    }

    @Test fun adapterProvenNotInvokedFailsWithoutFiringOrAutomaticRetry() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        result = NotificationPostResult.NOT_INVOKED
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, preview.generation))
        assertEquals(ActionStatus.FAILED, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, preview.generation))
        assertEquals(1, db.actions().find(preview.actionId.toString())?.attemptCount)
        assertEquals(0, invocations)
    }

    @Test fun unexpectedAdapterOwnershipResultIsUncertainAndNeverResent() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        result = NotificationPostResult.NOT_OWNED
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(ActionStatus.UNKNOWN, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(1, invocations)
    }

    @Test fun alteredPreviewAndExpiredConsentCannotExecute() = runBlocking {
        val id = create()
        val prepared = (gateway.prepare(id, 0) as ReminderDeliveryPreparation.Ready).preview
        assertEquals(ReminderDeliveryOutcome.REJECTED, gateway.confirm(prepared.copy(generation = prepared.generation + 1)))
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirm(prepared))
        wall = OrionReminderDeliveryPolicy.expiresAt(prepared.scheduledAt)
        assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, prepared.generation))
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(0, invocations)
    }

    @Test fun structuralFactAcknowledgementSurvivesClockAndPermissionChangesWithoutGrantingInvocation() = runBlocking {
        val id = create(); val preview = enable(id)
        wall = wall.minusSeconds(120)
        permission = false
        assertTrue(pipeline.dueReferenceAllowed(preview.actionId))
        assertFalse(pipeline.dueAllowed(preview.actionId))
        assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, preview.generation))
        wall = OrionReminderDeliveryPolicy.expiresAt(preview.scheduledAt)
        assertTrue(pipeline.dueReferenceAllowed(preview.actionId))
        assertFalse(pipeline.dueAllowed(preview.actionId))
        assertEquals(0, invocations)
        db.openHelper.writableDatabase.execSQL("UPDATE orion_action_requests SET confirmedPayloadHash = ? WHERE actionId = ?",
            arrayOf("0".repeat(64), preview.actionId.toString()))
        assertFalse(pipeline.dueReferenceAllowed(preview.actionId))
    }

    @Test fun changedGenerationInsideSlowPlatformPreparationInvalidatesPermit() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        beforePermit = {
            val row = checkNotNull(db.reminders().find(id.toString()))
            db.openHelper.writableDatabase.execSQL("UPDATE orion_reminders SET fireGeneration = fireGeneration + 1 WHERE reminderId = ?",
                arrayOf(row.reminderId))
        }
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, preview.generation))
        assertEquals(0, invocations)
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
    }

    @Test fun generationRevokedDuringCapabilitySamplingCannotReachNotificationInvocation() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        beforePermit = {
            // The adapter has begun its final permit. Initial policy sees the old
            // binding; its following capability read races a committed revocation.
            duringAvailability = {
                db.openHelper.writableDatabase.execSQL("UPDATE orion_reminders SET fireGeneration=fireGeneration+1 WHERE reminderId=?",
                    arrayOf(id.toString()))
            }
        }
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, preview.generation))
        assertEquals(0, invocations)
        assertEquals(ActionStatus.FAILED, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
    }

    @Test fun eventInsertFailureAfterPlatformProofRollsBackSuccessAndBecomesUnknown() = runBlocking {
        val id = create(); val preview = enable(id); wall = preview.scheduledAt
        db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER orion_test_reject_fired BEFORE INSERT ON orion_domain_event_outbox
            WHEN NEW.eventType = 'REMINDER_FIRED' BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END""")
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
        assertEquals(ActionStatus.UNKNOWN, db.actions().find(preview.actionId.toString())?.status)
        assertEquals(1, invocations)
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.generation))
        assertEquals(1, invocations)
    }

    private fun dailyRule(id: UUID) = OrionReminderRecurrenceRule(OrionReminderRecurrenceFrequency.DAILY, 1, 3,
        Instant.ofEpochMilli(checkNotNull(db.reminders().find(id.toString())).scheduledAt).atOffset(ZoneOffset.UTC).toLocalDateTime(),
        ZoneOffset.UTC)

    @Test fun finiteBatchRecordsIndependentOriginalReceiptsAndAdvancesOnlyAfterEachProvenDelivery() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirmSeries(preview))
        val originalTimes = preview.occurrences.map {
            val stored = checkNotNull(db.actions().find(it.delivery.actionId.toString()))
            assertEquals(ActionStatus.CONFIRMED, stored.status)
            assertEquals(it.delivery.confirmationFingerprint, stored.confirmationFingerprint)
            checkNotNull(stored.confirmedAt)
        }
        assertEquals(1, originalTimes.distinct().size)
        channel.onResumed(false); channel.onWindowFocus(false); present = false
        preview.occurrences.forEachIndexed { index, occurrence ->
            wall = occurrence.delivery.scheduledAt
            assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, occurrence.delivery.generation))
            val row = checkNotNull(db.reminders().find(id.toString()))
            assertEquals(if (index == preview.occurrences.lastIndex) ReminderStatus.FIRED else ReminderStatus.PENDING, row.status)
            assertEquals(ActionStatus.SUCCEEDED, db.actions().find(occurrence.delivery.actionId.toString())?.status)
            if (index < preview.occurrences.lastIndex)
                assertEquals(preview.occurrences[index + 1].delivery.actionId.toString(), row.deliveryActionId)
        }
        assertEquals(3, invocations)
        assertEquals(ReminderSeriesState.COMPLETED, db.reminderSeries().series(id.toString())?.state)
    }

    @Test fun unconfirmedFiniteManifestNeverEnablesAnyOccurrence() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        wall = preview.occurrences.last().delivery.scheduledAt
        preview.occurrences.forEach {
            assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(it.delivery.actionId.toString())?.status)
            assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, it.delivery.generation))
        }
        assertNull(db.reminderSeries().series(id.toString()))
        assertNull(db.reminders().find(id.toString())?.deliveryActionId)
        assertEquals(0, invocations)
    }

    @Test fun changingOneDisclosedOccurrenceInvalidatesTheEntireBatchConfirmation() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        val changed = preview.occurrences.toMutableList()
        changed[1] = changed[1].copy(delivery = changed[1].delivery.copy(scheduledAt = changed[1].delivery.scheduledAt.plusSeconds(1)))
        assertEquals(ReminderDeliveryOutcome.REJECTED, gateway.confirmSeries(preview.copy(occurrences = changed)))
        assertNull(db.reminderSeries().series(id.toString()))
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirmSeries(preview))
    }

    @Test fun unknownOccurrencePausesSeriesAndCancellationPreservesUnknownWhileRevokingFutureChildren() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirmSeries(preview))
        wall = preview.occurrences.first().delivery.scheduledAt; result = NotificationPostResult.UNKNOWN
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(id, preview.occurrences.first().delivery.generation))
        wall = preview.occurrences.last().delivery.scheduledAt
        assertEquals(ReminderDeliveryOutcome.REJECTED, pipeline.executeDue(id, preview.occurrences.last().delivery.generation))
        val row = checkNotNull(db.reminders().find(id.toString()))
        assertEquals(ActionMutation.APPLIED, OrionReminderStore(db, encryption, clock).cancel(id, row.version, UUID.randomUUID()))
        assertEquals(ActionStatus.UNKNOWN, db.actions().find(preview.occurrences.first().delivery.actionId.toString())?.status)
        preview.occurrences.drop(1).forEach { assertEquals(ActionStatus.CANCELLED, db.actions().find(it.delivery.actionId.toString())?.status) }
        assertEquals(1, invocations)
    }

    @Test fun interruptedBatchConfirmationRollsBackAllChildrenThenReplaysOriginalReceiptsAtomically() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        val second = preview.occurrences[1].delivery.actionId.toString()
        db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER orion_test_reject_second_confirmation BEFORE UPDATE ON orion_action_requests
            WHEN NEW.actionId = '$second' AND NEW.status = 'CONFIRMED' BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END""")
        try {
            gateway.confirmSeries(preview)
            fail("Injected second-child failure must abort the confirmation transaction")
        } catch (_: android.database.sqlite.SQLiteException) { }
        assertNull(db.reminderSeries().series(id.toString()))
        assertNull(db.reminders().find(id.toString())?.deliveryActionId)
        preview.occurrences.forEach { assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(it.delivery.actionId.toString())?.status) }
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER orion_test_reject_second_confirmation")
        assertTrue(pipeline.drainUi(100) > 0)
        assertNotNull(db.reminderSeries().series(id.toString()))
        preview.occurrences.forEach { assertEquals(ActionStatus.CONFIRMED, db.actions().find(it.delivery.actionId.toString())?.status) }
        assertEquals(0, invocations)
    }

    @Test fun seriesRevokedDuringPlatformPreparationCannotInvokeAlreadyClaimedChild() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirmSeries(preview))
        val first = preview.occurrences.first().delivery; wall = first.scheduledAt
        beforePermit = { assertEquals(ActionMutation.APPLIED, db.reminderSeries().cancelSeries(id.toString(), wall.toEpochMilli())) }
        assertEquals(ReminderDeliveryOutcome.UNAVAILABLE, pipeline.executeDue(id, first.generation))
        assertEquals(0, invocations)
        assertEquals(ReminderStatus.PENDING, db.reminders().find(id.toString())?.status)
    }

    @Test fun clockJumpAfterProvenInvocationRevokesExpiredFutureChildrenWithoutLosingCurrentSuccess() = runBlocking {
        val id = create()
        val preview = (gateway.prepareSeries(id, 0, dailyRule(id)) as ReminderSeriesPreparation.Ready).preview
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirmSeries(preview))
        val first = preview.occurrences.first().delivery; wall = first.scheduledAt
        afterInvocation = { wall = OrionReminderDeliveryPolicy.expiresAt(preview.occurrences.last().delivery.scheduledAt) }
        assertEquals(ReminderDeliveryOutcome.POSTED, pipeline.executeDue(id, first.generation))
        assertEquals(ActionStatus.SUCCEEDED, db.actions().find(first.actionId.toString())?.status)
        assertEquals(ReminderStatus.FIRED, db.reminders().find(id.toString())?.status)
        assertEquals(ReminderSeriesState.CANCELLED, db.reminderSeries().series(id.toString())?.state)
        preview.occurrences.drop(1).forEach { assertEquals(ActionStatus.CANCELLED, db.actions().find(it.delivery.actionId.toString())?.status) }
        assertEquals(1, invocations)
    }

    @Test fun replacingDailyWithWeeklyThenDailyCancelsOnlyOldDraftsAndStillAllowsFreshExactApproval() = runBlocking {
        val id = create(); val rule = dailyRule(id)
        val first = (gateway.prepareSeries(id, 0, rule) as ReminderSeriesPreparation.Ready).preview
        val weekly = (gateway.prepareSeries(id, 0, rule.copy(frequency = OrionReminderRecurrenceFrequency.WEEKLY))
            as ReminderSeriesPreparation.Ready).preview
        first.occurrences.forEach { assertEquals(ActionStatus.CANCELLED, db.actions().find(it.delivery.actionId.toString())?.status) }
        val again = (gateway.prepareSeries(id, 0, rule) as ReminderSeriesPreparation.Ready).preview
        assertNotEquals(first.seriesId, again.seriesId)
        weekly.occurrences.forEach { assertEquals(ActionStatus.CANCELLED, db.actions().find(it.delivery.actionId.toString())?.status) }
        assertEquals(ReminderDeliveryOutcome.REJECTED, gateway.confirmSeries(first))
        assertEquals(ReminderDeliveryOutcome.ENABLED, gateway.confirmSeries(again))
        db.openHelper.readableDatabase.query("SELECT count(*) FROM orion_action_requests WHERE skill='reminder.deliver' AND status IN ('PENDING','NEEDS_CONFIRMATION')").use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
        assertEquals(0, invocations)
    }

    @Test fun boundedExpiryCancelsAbandonedDraftsAndOverdueConfirmedActionsButPreservesUnknownAndFutureConsent() = runBlocking {
        val oldDraft = create()
        val draft = (gateway.prepare(oldDraft, 0) as ReminderDeliveryPreparation.Ready).preview
        val expiredId = create(); val expired = enable(expiredId)
        val uncertainId = create(); val uncertain = enable(uncertainId)
        val futureId = create()
        // A separate explicitly consented future alert remains outside the expiry selection.
        val futureRow = checkNotNull(db.reminders().find(futureId.toString()))
        db.openHelper.writableDatabase.execSQL("UPDATE orion_reminders SET scheduledAt=? WHERE reminderId=?",
            arrayOf<Any>(wall.plusSeconds(3 * 86400).toEpochMilli(), futureRow.reminderId))
        val future = enable(futureId)
        wall = uncertain.scheduledAt; result = NotificationPostResult.UNKNOWN
        assertEquals(ReminderDeliveryOutcome.UNKNOWN, pipeline.executeDue(uncertainId, uncertain.generation))
        val unknownBefore = checkNotNull(db.actions().find(uncertain.actionId.toString()))
        val unknownAudit = db.actions().auditFor(unknownBefore.actionId)
        wall = OrionReminderDeliveryPolicy.expiresAt(expired.scheduledAt)
        val cleanup = OrionReminderDeliveryRetention(db, pipeline.actions, clock)
        assertEquals(1, cleanup.expireBatch(1))
        cleanup.expireBatch(100)
        assertEquals(ActionStatus.CANCELLED, db.actions().find(draft.actionId.toString())?.status)
        assertEquals(ActionStatus.CANCELLED, db.actions().find(expired.actionId.toString())?.status)
        assertEquals(ActionStatus.CONFIRMED, db.actions().find(future.actionId.toString())?.status)
        val after = checkNotNull(db.actions().find(uncertain.actionId.toString()))
        assertEquals(unknownBefore.version, after.version)
        assertArrayEquals(unknownBefore.argumentsEnvelope, after.argumentsEnvelope)
        assertEquals(unknownAudit, db.actions().auditFor(unknownBefore.actionId))
        assertEquals(1, invocations)
    }

    @Test fun identicalPersistedProposalReplayKeepsNonceAndDeduplicatesWithoutNewChildren() = runBlocking {
        val id = create(); val rule = dailyRule(id)
        val preview = (gateway.prepareSeries(id, 0, rule) as ReminderSeriesPreparation.Ready).preview
        val initial = OrionReminderSeriesPlan.prepare(id, 0, 0, preview.occurrences.first().delivery.scheduledAt,
            rule, clock.wallNow(), preview.seriesId)
        val bytes = OrionReminderSeriesWire(false, initial).encode()
        val replay = network.orion.data.repository.OrionDurableIngressStore(db, encryption, clock, barrier,
            network.orion.data.repository.LocalIngressConsumer { error("Enqueue replay must not consume") },
            consumerScope = OrionReminderSeriesWire.SCOPE)
        val outcome = try {
            replay.enqueue(network.orion.core.ingress.DurableIngressRequest(UUID.randomUUID(), OrionReminderSeriesWire.SCOPE,
                preview.seriesId, OrionReminderSeriesWire.SOURCE, OrionReminderSeriesWire.TYPE, 1, Sensitivity.SENSITIVE,
                false, null, bytes, java.time.Duration.ofDays(1).toMillis(), java.time.Duration.ofDays(455).toMillis(),
                correlationId = preview.seriesId))
        } finally { bytes.fill(0) }
        assertEquals(network.orion.core.ingress.DurableIngressOutcome.DEDUP, outcome)
        preview.occurrences.forEach { assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(it.delivery.actionId.toString())?.status) }
        db.openHelper.readableDatabase.query("SELECT count(*) FROM orion_action_requests WHERE skill='reminder.deliver'").use {
            assertTrue(it.moveToFirst()); assertEquals(3, it.getInt(0))
        }
    }

    @Test fun thousandDraftQuotaRejectsNewProposalWithoutGrantingAuthorityOrAffectingOtherDrafts() = runBlocking {
        val id = create()
        val policy = IdempotencyKeyPolicy("MAIN_UI", "reminder.deliver", java.time.Duration.ofDays(90), 1,
            network.orion.data.actions.OrionActionStore.IDEMPOTENCY_UNIQUE_CONSTRAINT)
        db.runInTransaction {
            repeat(OrionReminderDeliveryRetention.MAX_DRAFTS) {
                val other = UUID.randomUUID()
                val action = UUID.randomUUID()
                val preview = ReminderDeliveryPreview(other, 0, 1, wall.plusSeconds(60), action, 0, "",
                    network.orion.core.skills.metadata.reminders.OrionDeliverReminderDescriptor.POLICY_VERSION)
                assertEquals(network.orion.data.actions.ActionStoreOutcome.REGISTERED,
                    pipeline.actions.register(OrionReminderDeliveryPolicy.normalized(preview), policy, action.toString(),
                        other, Sensitivity.SENSITIVE, true).outcome)
            }
        }
        val prepared = gateway.prepare(id, 0) as ReminderDeliveryPreparation.Blocked
        assertEquals(ReminderDeliveryOutcome.REJECTED, prepared.outcome)
        db.openHelper.readableDatabase.query("SELECT count(*) FROM orion_action_requests WHERE skill='reminder.deliver' AND status='PENDING'").use {
            assertTrue(it.moveToFirst()); assertEquals(1000, it.getInt(0))
        }
        assertNull(db.reminders().find(id.toString())?.deliveryActionId)
        assertEquals(0, invocations)
    }
}
