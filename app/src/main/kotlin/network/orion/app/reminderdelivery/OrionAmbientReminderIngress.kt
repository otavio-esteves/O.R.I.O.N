package network.orion.app.reminderdelivery

import java.nio.charset.CharacterCodingException
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CancellationException
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.OrionAmbientReminderPreparation
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.DurableIngressCoordinator
import network.orion.core.ingress.DurableIngressOutcome
import network.orion.core.ingress.DurableIngressQueue
import network.orion.core.ingress.DurableIngressRequest
import network.orion.core.ingress.StartupBarrier
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.model.Sensitivity
import network.orion.core.security.OrionFieldEncryption
import network.orion.core.skills.metadata.reminders.OrionAmbientReminderDescriptor
import network.orion.core.time.OrionClock
import network.orion.data.database.DurableIngressStatus
import network.orion.data.database.OrionDatabase
import network.orion.data.repository.LocalIngressConsumer
import network.orion.data.repository.LocalIngressDisposition
import network.orion.data.repository.OrionDurableIngressStore
import network.orion.voice.ipc.OrionVoiceAdmission

/** MAIN's durable admission for a commitment already attributed by a qualified speaker gate. */
internal class OrionAmbientReminderIngress(
    private val db: OrionDatabase,
    encryption: OrionFieldEncryption,
    private val clock: OrionClock,
    private val barrier: StartupBarrier,
    readiness: () -> CoreReadiness,
    storageAvailable: () -> Boolean,
    private val grant: OrionQualifiedAmbientGrant,
    private val deliveryAvailable: () -> Boolean,
    private val handoffs: OrionReminderAuthorizationHandoffs,
) {
    private class Observation(val revision: Long, val capturedAt: Instant, val commitment: OrionAmbientCommitment) {
        fun encode() = "$revision|${capturedAt.toEpochMilli()}|${commitment.kind.name}|${commitment.startsAt.toEpochMilli()}|${commitment.zone.id}"

        companion object {
            fun read(bytes: ByteArray): Observation? = try {
                val encoded = bytes.decodeToString(throwOnInvalidSequence = true)
                val fields = encoded.split('|')
                if (fields.size != 5) null else {
                    val kind = OrionAmbientCommitment.Kind.valueOf(fields[2])
                    val commitment = OrionAmbientCommitment(kind, Instant.ofEpochMilli(fields[3].toLong()), ZoneId.of(fields[4]))
                    Observation(fields[0].toLong(), Instant.ofEpochMilli(fields[1].toLong()), commitment)
                        .takeIf { it.encode() == encoded }
                }
            } catch (_: CharacterCodingException) { null }
            catch (_: IllegalArgumentException) { null }
            catch (_: DateTimeException) { null }
        }
    }

    private class HandoffUnavailable : RuntimeException("Ambient reminder handoff unavailable.")
    private val preparation = OrionAmbientReminderPreparation(db, encryption, clock, barrier)
    private val store = OrionDurableIngressStore(db, encryption, clock, barrier, LocalIngressConsumer { payload ->
        if (payload.source != SOURCE || payload.commandType != TYPE || payload.schemaVersion != 1 ||
            payload.sensitivity != Sensitivity.SENSITIVE || payload.referenceId != null || payload.idempotencyKey != payload.ingressId)
            return@LocalIngressConsumer LocalIngressDisposition.REJECTED
        val bytes = payload.copyContent() ?: return@LocalIngressConsumer LocalIngressDisposition.REJECTED
        val observation = try { Observation.read(bytes) } finally { bytes.fill(0) }
        if (observation == null || !recent(observation.capturedAt) || !current(observation.revision) || !deliveryAvailable())
            return@LocalIngressConsumer LocalIngressDisposition.REJECTED
        val key = OrionAmbientReminderPreparation.commitmentKey(observation.commitment)
        val known = db.actions().findByKey(OrionAmbientReminderDescriptor.NAME, key.toString()) != null
        val id = preparation.prepare(observation.commitment, observation.revision, payload.ingressId)
            ?: return@LocalIngressConsumer LocalIngressDisposition.REJECTED
        if (!current(observation.revision) || !deliveryAvailable() ||
            (!known && !handoffs.remember(payload.ingressId, id, id))) throw HandoffUnavailable()
        LocalIngressDisposition.CONSUMED
    }, SCOPE)
    private val ingress = DurableIngressCoordinator(object : DurableIngressQueue {
        override fun enqueue(request: DurableIngressRequest) = store.enqueue(request)
        override fun consumeNext() = try { store.consumeNext() } catch (_: HandoffUnavailable) { false }
    }, barrier, readiness, storageAvailable)

    /** A null result leaves the observation eligible for the separate suggestion flow. */
    fun submit(request: VoiceUtteranceRequest, zone: ZoneId): OrionVoiceAdmission? {
        if (request.source != OrionVoiceSource.AMBIENT_QUALIFICATION || !request.isFinalTranscript ||
            request.locale != "pt-BR" || !recent(request.capturedAt)) return OrionVoiceAdmission.REJECTED_INVALID
        val revision = readGrant { grant.attributedRevision(request) } ?: return null
        if (!current(revision)) return OrionVoiceAdmission.REJECTED_INVALID
        val commitment = OrionAmbientCommitment.parse(request.text, request.capturedAt, zone) ?: return null
        val bytes = Observation(revision, request.capturedAt, commitment).encode().toByteArray()
        val outcome = try {
            ingress.submit(DurableIngressRequest(request.requestId, SCOPE, request.requestId, SOURCE, TYPE, 1,
                Sensitivity.SENSITIVE, false, null, bytes, TTL.toMillis(), Duration.ofDays(90).toMillis(),
                correlationId = request.correlationId))
        } finally { bytes.fill(0) }
        when (outcome) {
            DurableIngressOutcome.QUEUED, DurableIngressOutcome.DEDUP -> Unit
            DurableIngressOutcome.INGRESS_ID_CONFLICT, DurableIngressOutcome.IDEMPOTENCY_CONFLICT ->
                return OrionVoiceAdmission.REJECTED_INVALID
            else -> return OrionVoiceAdmission.CORE_UNAVAILABLE
        }
        try { drain(25) } finally { handoffs.flush() }
        return when (db.ingress().find(request.requestId.toString())?.status) {
            DurableIngressStatus.CONSUMED -> if (outcome == DurableIngressOutcome.DEDUP) OrionVoiceAdmission.DUPLICATE_REQUEST
                else OrionVoiceAdmission.ACCEPTED
            DurableIngressStatus.QUEUED -> if (barrier.isOpen()) OrionVoiceAdmission.ACCEPTED
                else OrionVoiceAdmission.QUEUED_DURING_RECOVERY
            else -> OrionVoiceAdmission.REJECTED_INVALID
        }
    }

    fun drain(limit: Int): Int = ingress.drain(limit)

    private fun recent(capturedAt: Instant): Boolean {
        val now = clock.wallNow()
        return capturedAt >= now.minus(TTL) && capturedAt <= now.plusSeconds(5)
    }

    private fun current(revision: Long) = revision > 0 && readGrant(grant::currentRevision) == revision

    private fun readGrant(read: () -> Long?): Long? = try { read() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: RuntimeException) { null }

    private companion object {
        const val SCOPE = "orion_ambient_reminder_v1"
        const val SOURCE = "MAIN_ATTRIBUTED_AMBIENT"
        const val TYPE = "ScheduleAmbientReminder"
        val TTL: Duration = Duration.ofSeconds(45)
    }
}
