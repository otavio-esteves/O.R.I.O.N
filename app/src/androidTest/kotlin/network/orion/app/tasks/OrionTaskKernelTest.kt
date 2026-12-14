package network.orion.app.tasks

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import network.orion.core.actions.*
import network.orion.core.commands.tasks.*
import network.orion.core.common.process.OrionProcessRole
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.*
import network.orion.core.model.Sensitivity
import network.orion.core.orchestrator.tasks.*
import network.orion.core.policy.tasks.OrionPolicyEvidence
import network.orion.core.queries.tasks.*
import network.orion.core.security.*
import network.orion.core.time.*
import network.orion.data.database.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.TimeoutCancellationException
import network.orion.app.scheduling.awaitOriginalSoakAction
import network.orion.app.drainIngressMaintenance

@RunWith(AndroidJUnit4::class)
class OrionTaskKernelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "orion_kernel_${UUID.randomUUID()}.db"
    private lateinit var db: OrionDatabase
    private lateinit var kernel: OrionTaskKernel
    private var wall = Instant.parse("2026-11-05T04:00:00Z")
    private var capable = true
    private val clock = object : OrionClock {
        override fun wallNow() = wall
        override fun monotonicNow() = MonotonicInstant(BootSessionId(7), 100)
    }
    private val crypto = OrionFieldEncryption(object : FieldKeyProvider {
        override fun currentKey() = FieldKeyResult.Available(1, SecretKeySpec(ByteArray(32) { 31 }, "AES"))
        override fun keyForVersion(version: Int) = currentKey()
    })
    private val barrier = StartupBarrier()
    private val owner = OrionTaskAdmissionOwner(OrionProcessRole.MAIN, barrier,
        { if (capable) OrionPolicyEvidence.SATISFIED else OrionPolicyEvidence.NOT_SATISFIED }, { OrionPolicyEvidence.SATISFIED })
    private var channel = owner.openUiChannel().apply { onResumed(true); onWindowFocus(true) }
    private val command = CreateTask(UUID.randomUUID(), "Preparar viagem", UUID.randomUUID(), UUID.randomUUID())
    private fun wire() = OrionTaskIngressWire("CREATE", command.taskId, command.idempotencyKey, command.correlationId, command.title)
    @Before fun open() { bind(); release() }
    private fun bind() {
        db = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
        kernel = OrionTaskKernel(db, crypto, clock, barrier, owner, { CoreReadiness.DEGRADED_SAFE }, { true })
    }
    private fun release() { barrier.releaseAfterRecovery(barrier.beginRecovery(), CoreReadiness.DEGRADED_SAFE) }
    @After fun close() { channel.close(); db.close(); context.deleteDatabase(name) }
    private fun prepared(): OrionTaskPending {
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(wire(), command.idempotencyKey))
        return kernel.pending().single()
    }
    private fun consent(pending: OrionTaskPending): OrionTaskIngressWire {
        val stored = (kernel.actions.read(pending.display.actionId) as network.orion.data.actions.ActionReadResult.Ready).action
        return pending.wire(ActionConfirmationBinding(clock).recordConfirmation(stored.request, wall.plusSeconds(60)))
    }
    private fun count(table: String) = db.openHelper.readableDatabase.query("SELECT count(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }

    @Test fun dialogueCreatesOnceWithBoundPolicyAndSurvivesReopen() {
        channel.onWindowFocus(false)
        assertEquals(TaskOperationOutcome.UNAVAILABLE, kernel.submitFromDialogue(command))
        assertEquals(0, count("orion_action_requests"))
        channel.onWindowFocus(true)
        assertEquals(TaskOperationOutcome.APPLIED, kernel.submitFromDialogue(command))
        val row = checkNotNull(db.actions().findByKey("task.create", command.idempotencyKey.toString()))
        assertEquals(ActionStatus.SUCCEEDED, row.status)
        assertFalse(row.requiresConfirmation)
        assertTrue(kernel.pending().isEmpty())
        db.close()
        bind()
        release()
        assertEquals(TaskOperationOutcome.APPLIED, kernel.submitFromDialogue(command))
        assertEquals(TaskOperationOutcome.REJECTED, kernel.submitFromDialogue(command.copy(title = "Outra tarefa")))
        assertEquals(command.title, kernel.query.find(command.taskId)?.title)
        assertEquals(1, count("orion_tasks"))
        assertEquals(1, db.events().count())
    }

    @Test fun ingressDiagnosticsDistinguishRetainedReceiptsFromQueuedWorkAtCapacity() {
        val capacity = OrionIngressDao.MAX_STORED_ROWS
        val now = wall.toEpochMilli()
        db.openHelper.writableDatabase.execSQL(
            """WITH RECURSIVE slots(n) AS (
                SELECT 1 UNION ALL SELECT n + 1 FROM slots WHERE n < ?
            )
            INSERT INTO orion_ingress_envelopes(
                ingressId, idempotencyScope, idempotencyKey, canonicalPayloadHash, schemaVersion, commandType,
                source, priority, correlationId, payloadSensitivity, payloadEnvelope, receivedAt, expiresAt,
                idempotencyRetainUntil, status, version, updatedAt, attemptCount, lastErrorCode
            )
            SELECT n, 'fixture.retained', n, 'fixture', 1, 'Fixture', 'test', 0, n, 'SENSITIVE',
                X'00', ?, ?, ?, 'CONSUMED', 2, ?, 1, NULL FROM slots""",
            arrayOf<Any>(capacity, now - 2_000, now - 1_000, now + 60_000, now - 1_500),
        )
        val request = DurableIngressRequest(UUID.randomUUID(), OrionTaskIngressWire.SCOPE, command.idempotencyKey,
            OrionTaskIngressWire.SOURCE, OrionTaskIngressWire.TYPE, 1, Sensitivity.SENSITIVE, false, null,
            wire().encode(), 1_000, 2_000, correlationId = command.correlationId)
        assertEquals(DurableIngressOutcome.CAPACITY_EXCEEDED, kernel.ingress.submit(request))
        val snapshot = kernel.diagnostics()
        assertEquals(0, snapshot.queuedIngress)
        val occupancy = checkNotNull(snapshot.ingressCapacity)
        assertEquals(capacity, occupancy.stored)
        assertEquals(capacity, occupancy.limit)
        assertTrue(occupancy.saturated)
        assertEquals(capacity, db.ingress().count())
    }

    @Test fun gatedQueuePersistsAndOnlyPreparesAfterRelease() {
        barrier.beginRecovery()
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(wire(), command.idempotencyKey))
        assertEquals(0, count("orion_action_requests")); assertEquals(0, count("orion_tasks"))
        release(); assertEquals(1, kernel.ingress.drain(25)); assertEquals(1, kernel.pending().size)
        assertEquals(0, count("orion_tasks"))
    }
    @Test fun persistedBacklogBeyondRecoveryBatchContinuesThroughMaintenance() {
        barrier.beginRecovery()
        repeat(80) {
            val id = UUID.randomUUID()
            val bytes = OrionTaskIngressWire("CREATE", id, id, id, "Maintenance $id").encode()
            try {
                assertEquals(DurableIngressOutcome.QUEUED, kernel.ingress.submit(DurableIngressRequest(
                    UUID.randomUUID(), OrionTaskIngressWire.SCOPE, id, OrionTaskIngressWire.SOURCE,
                    OrionTaskIngressWire.TYPE, 1, Sensitivity.SENSITIVE, false, null, bytes,
                    86_400_000, 86_400_000, correlationId = id)))
            } finally { bytes.fill(0) }
        }
        db.close()
        bind() // The queue survives storage/kernel recreation; authority still comes from the existing owner.
        assertFalse(drainIngressMaintenance(listOf(kernel.ingress::drain)))
        assertEquals(80, db.ingress().queued(100).size)
        release()
        assertEquals(25, kernel.ingress.drain(25))
        assertTrue(drainIngressMaintenance(listOf(kernel.ingress::drain)))
        assertTrue(drainIngressMaintenance(listOf(kernel.ingress::drain)))
        assertFalse(drainIngressMaintenance(listOf(kernel.ingress::drain)))
        assertTrue(db.ingress().queued(100).isEmpty())
        assertEquals(80, count("orion_action_requests"))
        assertEquals(0, count("orion_tasks")) // Preparation never substitutes for human confirmation.
    }
    @Test fun actualIngressCommitsConfirmationTaskEventSuccessAndReplayTogether() {
        val pending = prepared(); val receipt = consent(pending); val key = UUID.randomUUID()
        val replayTrace = OrionTaskIngressWire("CREATE", command.taskId, command.idempotencyKey, UUID.randomUUID(), command.title)
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(replayTrace, command.idempotencyKey))
        assertEquals(1, count("orion_action_requests"))
        assertEquals(TaskOperationOutcome.APPLIED, kernel.submit(receipt, key))
        assertEquals(TaskOperationOutcome.APPLIED, kernel.submit(receipt, key))
        assertEquals(1, count("orion_tasks")); assertEquals(1, count("orion_domain_event_outbox"))
        assertEquals(ActionStatus.SUCCEEDED, db.actions().find(pending.display.actionId.toString())!!.status)
        assertTrue(kernel.pending().isEmpty())
        val queuedBefore = db.ingress().count(); val eventsBefore = count("orion_domain_event_outbox")
        assertEquals(command.title, kernel.query.get(GetTasks()).items.single().title)
        assertEquals(queuedBefore, db.ingress().count()); assertEquals(eventsBefore, count("orion_domain_event_outbox"))
    }
    @Test fun expiredQueuedConsentIsRejectedWithoutRenewingOrConfirming() {
        val pending = prepared(); val receipt = consent(pending)
        wall = wall.plusSeconds(61)
        assertEquals(TaskOperationOutcome.REJECTED, kernel.submit(receipt, UUID.randomUUID()))
        assertEquals(0, count("orion_tasks"))
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(pending.display.actionId.toString())!!.status)
        assertNull(db.actions().find(pending.display.actionId.toString())!!.confirmedAt)
    }

    @Test fun boundedBacklogQueuesOriginalConfirmationAndPreparationDrainsItWithoutReconfirming() = runBlocking {
        val gateway = OrionTaskUiGateway(channel, { kernel }, clock)
        assertEquals(CreateTaskResult.QUEUED, gateway.create(command))
        val preview = gateway.pending().single()
        val original = checkNotNull(db.actions().find(preview.actionId.toString()))
        // The normal submit drains at most 25 rows. These valid, higher-priority
        // proposals consume the entire first batch without authorizing any effect.
        repeat(25) {
            val id = UUID.randomUUID()
            val queued = OrionTaskIngressWire("CREATE", id, id, id, "Backlog $id").encode()
            try {
                assertEquals(DurableIngressOutcome.QUEUED, kernel.ingress.submit(DurableIngressRequest(
                    UUID.randomUUID(), OrionTaskIngressWire.SCOPE, id, OrionTaskIngressWire.SOURCE,
                    OrionTaskIngressWire.TYPE, 1, Sensitivity.SENSITIVE, false, null, queued,
                    86_400_000, 86_400_000, priority = 1, correlationId = id)))
            } finally { queued.fill(0) }
        }
        var confirmationCalls = 0
        confirmationCalls++
        assertEquals(TaskOperationOutcome.QUEUED, gateway.confirm(preview.actionId, preview.version))
        assertNull(db.tasks().find(command.taskId.toString()))
        assertTrue(barrier.isOpen())
        awaitOriginalSoakAction(db, preview.actionId, { gateway.processPending() })
        val committed = checkNotNull(db.actions().find(preview.actionId.toString()))
        assertEquals(1, confirmationCalls)
        assertEquals(ActionStatus.SUCCEEDED, committed.status)
        assertEquals(1, committed.attemptCount)
        assertEquals(wall.toEpochMilli(), committed.confirmedAt)
        assertEquals(original.normalizedPayloadHash, committed.normalizedPayloadHash)
        assertEquals(original.confirmationFingerprint, committed.confirmationFingerprint)
        assertNotNull(db.tasks().find(command.taskId.toString()))
        assertEquals(1, count("orion_tasks"))
    }

    @Test fun soakAwaitCannotRenewExpiredOriginalConsent() = runBlocking {
        val gateway = OrionTaskUiGateway(channel, { kernel }, clock)
        assertEquals(CreateTaskResult.QUEUED, gateway.create(command))
        val preview = gateway.pending().single()
        barrier.beginRecovery()
        assertEquals(TaskOperationOutcome.QUEUED, gateway.confirm(preview.actionId, preview.version))
        wall = wall.plusSeconds(61)
        release()
        try {
            awaitOriginalSoakAction(db, preview.actionId, { gateway.processPending() }, timeoutMillis = 50)
            fail("Expired consent must never become a committed preparation")
        } catch (_: TimeoutCancellationException) { /* Missing commit remains a failed checkpoint. */ }
        assertNull(db.tasks().find(command.taskId.toString()))
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(preview.actionId.toString())?.status)
        assertNull(db.actions().find(preview.actionId.toString())?.confirmedAt)
    }
    @Test fun capabilityLossRollsBackProcessingAndPreservesOriginalReceipt() {
        val pending = prepared(); val receipt = consent(pending); val at = wall
        capable = false
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(receipt, UUID.randomUUID()))
        assertEquals(0, count("orion_tasks")); assertEquals(1, db.ingress().queued(100).size)
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(pending.display.actionId.toString())!!.status)
        capable = true; wall = wall.plusSeconds(5)
        assertEquals(1, kernel.ingress.drain(25))
        assertEquals(at.toEpochMilli(), db.actions().find(pending.display.actionId.toString())!!.confirmedAt)
    }
    @Test fun durableOriginSurvivesReopenButFreshFocusedPresenceIsStillRequired() {
        val pending = prepared(); val receipt = consent(pending)
        channel.close()
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(receipt, UUID.randomUUID()))
        db.close(); bind(); kernel.recoverActions(); release()
        assertEquals(0, kernel.ingress.drain(25))
        channel = owner.openUiChannel().apply { onResumed(true); onWindowFocus(true) }
        assertEquals(1, kernel.ingress.drain(25)); assertEquals(1, count("orion_tasks"))
    }
    @Test fun wrongProducerCannotManufactureUserOrigin() {
        val bytes = wire().encode()
        try { kernel.ingress.submit(DurableIngressRequest(UUID.randomUUID(), OrionTaskIngressWire.SCOPE, UUID.randomUUID(),
            "UNTRUSTED", OrionTaskIngressWire.TYPE, 1, Sensitivity.SENSITIVE, false, null, bytes, 1000, 1000,
            correlationId = UUID.randomUUID())) } finally { bytes.fill(0) }
        assertEquals(1, kernel.ingress.drain(25)); assertEquals(0, count("orion_action_requests"))
        assertEquals(0, count("orion_tasks"))
    }
    @Test fun unreadablePendingRequestCanOnlyBeDiscardedWithFreshPresence() {
        val pending = prepared()
        db.openHelper.writableDatabase.execSQL("UPDATE orion_action_requests SET argumentsEnvelope = X'010203' WHERE actionId = ?",
            arrayOf(pending.display.actionId.toString()))
        val unreadable = kernel.pending().single()
        assertNull(unreadable.display.title)
        channel.onWindowFocus(false)
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(unreadable.wire(dismiss = true), UUID.randomUUID()))
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(pending.display.actionId.toString())!!.status)
        channel.onWindowFocus(true)
        assertEquals(1, kernel.ingress.drain(25))
        assertEquals(ActionStatus.CANCELLED, db.actions().find(pending.display.actionId.toString())!!.status)
        assertEquals(0, count("orion_tasks"))
    }
    @Test fun alteredFingerprintAndOverlongReceiptCannotAuthorizeEffect() {
        val pending = prepared(); val good = consent(pending)
        val altered = OrionTaskIngressWire(good.operation, good.taskId, good.key, good.trace,
            actionId = good.actionId, actionVersion = good.actionVersion, fingerprint = "altered",
            policyVersion = good.policyVersion, receipt = good.receipt)
        assertEquals(TaskOperationOutcome.REJECTED, kernel.submit(altered, UUID.randomUUID()))
        val overlong = pending.wire(checkNotNull(good.receipt).copy(confirmationExpiresAt = wall.plusSeconds(61)))
        assertEquals(TaskOperationOutcome.REJECTED, kernel.submit(overlong, UUID.randomUUID()))
        assertEquals(0, count("orion_tasks"))
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(pending.display.actionId.toString())!!.status)
    }

    @Test fun databaseFailureRollsBackEnclosingIngressAndAllowsExplicitSafeReplay() {
        val pending = prepared(); val receipt = consent(pending)
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER orion_fail_event BEFORE INSERT ON orion_domain_event_outbox BEGIN SELECT RAISE(ABORT, 'orion_injected_failure'); END")
        assertThrows(android.database.sqlite.SQLiteException::class.java) { kernel.submit(receipt, UUID.randomUUID()) }
        assertEquals(0, count("orion_tasks")); assertEquals(0, count("orion_domain_event_outbox"))
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, db.actions().find(pending.display.actionId.toString())!!.status)
        assertEquals(1, db.ingress().queued(100).size)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER orion_fail_event")
        assertEquals(1, kernel.ingress.drain(25)); assertEquals(1, count("orion_tasks"))
    }
    @Test fun completionAndCancellationFlowThroughSameDurablePipeline() {
        val pending = prepared(); kernel.submit(consent(pending), UUID.randomUUID())
        val key = UUID.randomUUID()
        assertEquals(TaskOperationOutcome.QUEUED, kernel.submit(OrionTaskIngressWire("COMPLETE", command.taskId, key,
            UUID.randomUUID(), expectedVersion = 0), key))
        val complete = kernel.pending().single()
        assertEquals(command.title, complete.display.title)
        assertEquals(TaskOperationOutcome.APPLIED, kernel.submit(consent(complete), UUID.randomUUID()))
        assertEquals(TaskStatus.COMPLETED, db.tasks().find(command.taskId.toString())!!.status)
        assertEquals(2, count("orion_domain_event_outbox"))
        val cancelKey = UUID.randomUUID()
        assertEquals(TaskOperationOutcome.REJECTED, kernel.submit(OrionTaskIngressWire("CANCEL", command.taskId,
            cancelKey, UUID.randomUUID(), expectedVersion = 0), cancelKey))
        assertEquals(TaskStatus.COMPLETED, db.tasks().find(command.taskId.toString())!!.status)
        assertEquals(2, count("orion_action_requests"))
        val other = UUID.randomUUID(); val createKey = UUID.randomUUID()
        kernel.submit(OrionTaskIngressWire("CREATE", other, createKey, UUID.randomUUID(), "Outra tarefa"), createKey)
        kernel.submit(consent(kernel.pending().single()), UUID.randomUUID())
        val statusKey = UUID.randomUUID()
        kernel.submit(OrionTaskIngressWire("CANCEL", other, statusKey, UUID.randomUUID()), statusKey)
        assertEquals(TaskOperationOutcome.APPLIED, kernel.submit(consent(kernel.pending().single()), UUID.randomUUID()))
        assertEquals(TaskStatus.CANCELLED, db.tasks().find(other.toString())!!.status)
        assertEquals(4, count("orion_domain_event_outbox"))
    }
}
