package network.orion.app.voice

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.DurableIngressCoordinator
import network.orion.core.ingress.DurableIngressOutcome
import network.orion.core.ingress.DurableIngressRequest
import network.orion.core.ingress.IngressAdmission
import network.orion.core.ingress.IngressClass
import network.orion.core.ingress.StartupBarrier
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.model.Sensitivity
import network.orion.core.security.FieldDecryptionResult
import network.orion.core.security.FieldEncryptionContext
import network.orion.core.security.FieldEncryptionResult
import network.orion.core.security.FieldEnvelopeCodec
import network.orion.core.security.FieldEnvelopeDecodingResult
import network.orion.core.time.WallClock
import network.orion.data.database.DurableIngressStatus
import network.orion.data.database.ORION_TRANSCRIPT_HISTORY_SCOPE
import network.orion.data.database.OrionArchivedTranscript
import network.orion.data.database.OrionDatabase
import network.orion.data.database.OrionTranscriptHistoryControl
import network.orion.data.repository.LocalIngressConsumer
import network.orion.data.repository.LocalIngressDisposition
import network.orion.data.repository.LocalIngressPayload
import network.orion.data.repository.OrionDurableIngressStore
import network.orion.core.security.OrionFieldEncryption
import network.orion.voice.ipc.OrionTranscriptArchiveResult

internal data class OrionTranscriptCursor(val capturedAt: Long, val id: String)

internal class OrionTranscriptEntry(
    val id: String,
    val capturedAt: Instant,
    val source: OrionVoiceSource?,
    val text: String?,
) {
    override fun toString() = "OrionTranscriptEntry(<redacted>)"
}

internal class OrionTranscriptPage(
    val enabledSince: Instant?,
    val entries: List<OrionTranscriptEntry>,
    val nextCursor: OrionTranscriptCursor?,
) {
    override fun toString() = "OrionTranscriptPage(<redacted>)"
}

/** MAIN custody of transcript text. The durable ingress queue carries references to staged, encrypted rows. */
internal class OrionTranscriptHistory(
    private val database: OrionDatabase,
    private val encryption: OrionFieldEncryption,
    private val clock: WallClock,
    private val barrier: StartupBarrier,
    readiness: () -> CoreReadiness,
    private val availableBytes: () -> Long,
    private val byteQuota: Long = 64 * MIB,
    private val coreReserve: Long = 128 * MIB,
) {
    private val dao = database.transcriptHistory()
    private val store = OrionDurableIngressStore(database, encryption, clock, barrier, LocalIngressConsumer(::consume), SCOPE)
    private val ingress = DurableIngressCoordinator(store, barrier, readiness, { true })
    private val mutableUpdates = MutableStateFlow(0L)
    val updates = mutableUpdates.asStateFlow()
    private val mutableIssue = MutableStateFlow<OrionTranscriptArchiveResult?>(null)
    val issue = mutableIssue.asStateFlow()

    fun revision(): Long = try {
        val control = control()
        if (control.enabledSince == null) 0 else control.revision
    } catch (_: SQLiteException) {
        report(OrionTranscriptArchiveResult.UNAVAILABLE)
        -1
    }

    fun archive(request: VoiceUtteranceRequest, revision: Long): OrionTranscriptArchiveResult {
        val now = clock.wallNow()
        if (!request.isFinalTranscript || revision <= 0 ||
            request.capturedAt < now.minusSeconds(60) || request.capturedAt > now.plusSeconds(5)) {
            return OrionTranscriptArchiveResult.INVALID
        }
        val text = request.text.toByteArray(Charsets.UTF_8)
        val result = try {
            database.runInTransaction(Callable { stage(request, revision, text, now.toEpochMilli()) })
        } catch (_: SQLiteFullException) {
            OrionTranscriptArchiveResult.LOW_STORAGE
        } catch (_: SQLiteException) {
            OrionTranscriptArchiveResult.UNAVAILABLE
        } finally { text.fill(0) }
        report(result)
        return result
    }

    private fun stage(request: VoiceUtteranceRequest, revision: Long, text: ByteArray, now: Long): OrionTranscriptArchiveResult {
        val control = control()
        if (control.enabledSince == null || control.revision != revision) return OrionTranscriptArchiveResult.DISABLED
        val id = request.requestId.toString()
        val capturedAt = request.capturedAt.toEpochMilli()
        val source = request.source.name
        dao.find(id)?.let { previous ->
            if (previous.capturedAt != capturedAt || previous.source != source) return OrionTranscriptArchiveResult.INVALID
            val existing = decrypt(previous) ?: return OrionTranscriptArchiveResult.KEY_UNAVAILABLE
            return try {
                if (existing.contentEquals(text)) OrionTranscriptArchiveResult.DUPLICATE else OrionTranscriptArchiveResult.INVALID
            } finally { existing.fill(0) }
        }
        if (database.ingress().findByKey(SCOPE, id) != null) return OrionTranscriptArchiveResult.DUPLICATE
        dao.pruneReceipts(now, BATCH)
        if (dao.receiptCount() >= MAX_ARCHIVE_RECEIPTS) return OrionTranscriptArchiveResult.CAPACITY_REACHED
        val encrypted = encryption.encrypt(text, context(id, source, capturedAt)) as? FieldEncryptionResult.Encrypted
            ?: return OrionTranscriptArchiveResult.KEY_UNAVAILABLE
        val envelope = FieldEnvelopeCodec.encode(encrypted.envelope)
        val charge = envelope.size.toLong() + ROW_MARGIN
        if (charge > byteQuota - control.allocatedBytes) return OrionTranscriptArchiveResult.CAPACITY_REACHED
        if (availableBytes() - coreReserve < charge) return OrionTranscriptArchiveResult.LOW_STORAGE
        val admitted = ingress.submit(reference(UUID.randomUUID(), request.requestId, request.requestId,
            request.correlationId, ARCHIVE, Sensitivity.SENSITIVE, 0))
        if (admitted != DurableIngressOutcome.QUEUED) return archiveResult(admitted)
        dao.insert(OrionArchivedTranscript(id, capturedAt, source, envelope, charge, pending = true, consentRevision = revision))
        dao.saveControl(control.copy(allocatedBytes = control.allocatedBytes + charge))
        return OrionTranscriptArchiveResult.QUEUED
    }

    fun page(cursor: OrionTranscriptCursor?): OrionTranscriptPage? {
        if (ingress.admit(IngressClass.READ_ONLY_SAFE) != IngressAdmission.READ_ALLOWED) return null
        return try {
            database.runInTransaction(Callable {
                val rows = dao.page(cursor?.capturedAt, cursor?.id, PAGE_SIZE + 1)
                val next = if (rows.size > PAGE_SIZE) rows[PAGE_SIZE - 1].let {
                    OrionTranscriptCursor(it.capturedAt, it.transcriptId)
                } else null
                val entries = rows.take(PAGE_SIZE).map { row ->
                    val decoded = decrypt(row)
                    val text = try { decoded?.decodeToString(throwOnInvalidSequence = true) }
                    catch (_: java.nio.charset.CharacterCodingException) { null }
                    finally { decoded?.fill(0) }
                    OrionTranscriptEntry(row.transcriptId, Instant.ofEpochMilli(row.capturedAt),
                        OrionVoiceSource.entries.find { it.name == row.source }, text)
                }
                OrionTranscriptPage(control().enabledSince?.let(Instant::ofEpochMilli), entries, next)
            })
        } catch (_: SQLiteException) {
            report(OrionTranscriptArchiveResult.UNAVAILABLE)
            null
        }
    }

    fun setEnabled(enabled: Boolean): Boolean = command(if (enabled) ENABLE else DISABLE)
    fun delete(id: UUID): Boolean = command(DELETE, id)
    fun deleteAll(): Boolean = command(DELETE_ALL)

    private fun command(type: String, target: UUID? = null): Boolean {
        return try {
            barrier.whileOpen {
                val id = UUID.randomUUID()
                val admitted = ingress.submit(reference(id, id, target ?: id, id, type, Sensitivity.PERSONAL, 100))
                if (admitted != DurableIngressOutcome.QUEUED) {
                    report(archiveResult(admitted))
                    return@whileOpen false
                }
                drain()
                val applied = database.ingress().find(id.toString())?.status == DurableIngressStatus.CONSUMED
                if (applied) mutableIssue.value = null
                applied
            } ?: false
        } catch (_: SQLiteFullException) {
            report(OrionTranscriptArchiveResult.LOW_STORAGE)
            false
        } catch (_: SQLiteException) {
            report(OrionTranscriptArchiveResult.UNAVAILABLE)
            false
        }
    }

    fun drain() {
        try {
            val processed = ingress.drain(BATCH)
            barrier.whileOpen {
                database.runInTransaction {
                    val now = clock.wallNow().toEpochMilli()
                    dao.abandoned(now, BATCH).forEach(::remove)
                    dao.pruneReceipts(now, BATCH)
                }
            }
            if (processed > 0) mutableUpdates.update { it + 1 }
        } catch (_: SQLiteFullException) {
            report(OrionTranscriptArchiveResult.LOW_STORAGE)
        } catch (_: SQLiteException) {
            report(OrionTranscriptArchiveResult.UNAVAILABLE)
        }
    }

    private fun consume(payload: LocalIngressPayload): LocalIngressDisposition {
        val target = payload.referenceId?.toString() ?: return LocalIngressDisposition.REJECTED
        if (payload.schemaVersion != 1 || payload.scope != SCOPE) return LocalIngressDisposition.REJECTED
        val control = control()
        when (payload.commandType) {
            ARCHIVE -> {
                if (payload.source != VOICE || payload.sensitivity != Sensitivity.SENSITIVE ||
                    payload.idempotencyKey != payload.referenceId) return LocalIngressDisposition.REJECTED
                val row = dao.find(target) ?: return LocalIngressDisposition.REJECTED
                if (!row.pending || control.enabledSince == null || row.consentRevision != control.revision) {
                    if (row.pending) remove(target)
                    return LocalIngressDisposition.REJECTED
                }
                check(dao.publish(target) == 1)
            }
            ENABLE, DISABLE, DELETE, DELETE_ALL -> {
                if (payload.source != UI || payload.sensitivity != Sensitivity.PERSONAL) return LocalIngressDisposition.REJECTED
                when (payload.commandType) {
                    ENABLE -> if (control.enabledSince == null) dao.saveControl(control.copy(
                        enabledSince = clock.wallNow().toEpochMilli(), revision = control.revision + 1))
                    DISABLE -> if (control.enabledSince != null) {
                        val staged = dao.pendingCharge()
                        dao.deletePending()
                        dao.saveControl(control.copy(enabledSince = null, revision = control.revision + 1,
                            allocatedBytes = control.allocatedBytes - staged))
                    }
                    DELETE -> remove(target)
                    DELETE_ALL -> {
                        dao.deleteAll()
                        dao.saveControl(control.copy(allocatedBytes = 0, revision = control.revision + 1))
                    }
                }
            }
            else -> return LocalIngressDisposition.REJECTED
        }
        return LocalIngressDisposition.CONSUMED
    }

    private fun remove(id: String) {
        val row = dao.find(id) ?: return
        check(dao.delete(id) == 1)
        val control = control()
        dao.saveControl(control.copy(allocatedBytes = control.allocatedBytes - row.chargeBytes))
    }

    private fun decrypt(row: OrionArchivedTranscript): ByteArray? {
        val parsed = FieldEnvelopeCodec.decode(row.contentEnvelope) as? FieldEnvelopeDecodingResult.Decoded ?: return null
        val decrypted = encryption.decrypt(parsed.envelope, context(row.transcriptId, row.source, row.capturedAt))
        return (decrypted as? FieldDecryptionResult.Plaintext)?.copyBytes()
    }

    private fun context(id: String, source: String, at: Long) =
        FieldEncryptionContext("transcript/$id", "content/$source/$at", 1)

    private fun control() = dao.control() ?: OrionTranscriptHistoryControl()

    private fun reference(ingressId: UUID, key: UUID, target: UUID, correlation: UUID,
        type: String, sensitivity: Sensitivity, priority: Int) =
        DurableIngressRequest(ingressId, SCOPE, key, if (type == ARCHIVE) VOICE else UI, type, 1, sensitivity,
            true, target, null, 90_000L, 300_000L, priority, correlation)

    private fun report(result: OrionTranscriptArchiveResult) {
        when (result) {
            OrionTranscriptArchiveResult.QUEUED -> mutableIssue.value = null
            OrionTranscriptArchiveResult.CAPACITY_REACHED, OrionTranscriptArchiveResult.LOW_STORAGE,
            OrionTranscriptArchiveResult.KEY_UNAVAILABLE, OrionTranscriptArchiveResult.UNAVAILABLE -> mutableIssue.value = result
            else -> Unit
        }
    }

    private fun archiveResult(result: DurableIngressOutcome) = when (result) {
        DurableIngressOutcome.QUEUED -> OrionTranscriptArchiveResult.QUEUED
        DurableIngressOutcome.DEDUP -> OrionTranscriptArchiveResult.DUPLICATE
        DurableIngressOutcome.IDEMPOTENCY_CONFLICT, DurableIngressOutcome.INGRESS_ID_CONFLICT ->
            OrionTranscriptArchiveResult.INVALID
        DurableIngressOutcome.CAPACITY_EXCEEDED -> OrionTranscriptArchiveResult.CAPACITY_REACHED
        DurableIngressOutcome.KEY_UNAVAILABLE, DurableIngressOutcome.KEY_INVALIDATED -> OrionTranscriptArchiveResult.KEY_UNAVAILABLE
        else -> OrionTranscriptArchiveResult.UNAVAILABLE
    }

    private companion object {
        const val SCOPE = ORION_TRANSCRIPT_HISTORY_SCOPE
        const val VOICE = "orion_transcript_voice"
        const val UI = "orion_transcript_ui"
        const val ARCHIVE = "ARCHIVE"
        const val ENABLE = "ENABLE"
        const val DISABLE = "DISABLE"
        const val DELETE = "DELETE"
        const val DELETE_ALL = "DELETE_ALL"
        const val PAGE_SIZE = 30
        const val BATCH = 25
        const val MAX_ARCHIVE_RECEIPTS = 256
        const val MIB = 1024L * 1024L
        const val ROW_MARGIN = 512L
    }
}
