package network.orion.app.reminderdelivery

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CancellationException
import network.orion.app.notifications.OrionNotificationInvocationPermit
import network.orion.app.notifications.OrionNotificationPoster
import network.orion.core.actions.*
import network.orion.core.commands.notifications.OrionPostNotificationPreparer
import network.orion.core.commands.notifications.PostNotification
import network.orion.core.commands.notifications.PostNotificationPreparation
import network.orion.core.ingress.StartupBarrier
import network.orion.core.model.Capability
import network.orion.core.model.OrionIntent
import network.orion.core.orchestrator.notifications.NotificationAvailability
import network.orion.core.orchestrator.reminders.*
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.OrionAmbientReminderPreparation
import network.orion.core.skills.metadata.SkillDescriptor
import network.orion.core.skills.metadata.reminders.OrionMeetingReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionRequestedReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionWorkdayReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionAmbientReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionSpokenReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionDeliverReminderDescriptor
import network.orion.core.time.OrionClock
import network.orion.data.actions.*
import network.orion.data.database.*
import network.orion.skills.notifications.NotificationPostResult
import network.orion.skills.api.SkillContext
import network.orion.skills.reminders.*

/** Committed claim precedes platform work, which never runs inside Room or the admission monitor. */
internal class OrionReminderDeliveryRunner(
    private val db: OrionDatabase,
    private val actions: OrionActionStore,
    private val clock: OrionClock,
    private val barrier: StartupBarrier,
    private val poster: OrionNotificationPoster,
    private val speaker: OrionReminderSpeaker?,
    private val currentZone: () -> ZoneId,
    private val qualifiedAmbientGrant: OrionQualifiedAmbientGrant?,
) {
    private class Plan(val request: NormalizedActionRequest, val descriptor: SkillDescriptor,
        val text: String?, val expiresAt: Instant, val revision: Long? = null)

    /** Structural validation lets a callback fact survive a clock jump without granting an effect. */
    private fun confirmedPlan(row: ReminderEntity, stored: StoredAction): Plan? {
        val id = stored.request.actionId
        if (stored.status != ActionStatus.CONFIRMED) return null
        val metadata = db.actions().find(id.toString()) ?: return null
        if (metadata.idempotencyScope != stored.request.skill) return null
        val due = Instant.ofEpochMilli(row.scheduledAt)
        val reminderId = UUID.fromString(row.reminderId)
        val plan = if (stored.request.skill == OrionAmbientReminderDescriptor.NAME) {
            if (stored.requiresConfirmation || reminderId != id || row.fireGeneration != 1L) return null
            val fields = stored.request.canonicalNormalizedArguments.split('|')
            if (fields.size != 5) return null
            val kind = OrionAmbientCommitment.Kind.entries.find { it.name == fields[2] } ?: return null
            val startsAt = fields[3].toLongOrNull()?.let(Instant::ofEpochMilli) ?: return null
            val revision = stored.request.normalizedTarget.removePrefix("orion_ambient_reminder/").toLongOrNull() ?: return null
            val zone = try { ZoneId.of(row.zoneId) } catch (_: java.time.DateTimeException) { return null }
            val commitment = OrionAmbientCommitment(kind, startsAt, zone)
            if (revision <= 0 || commitment.noticeAt != due || startsAt <= due ||
                metadata.idempotencyKey != OrionAmbientReminderPreparation.commitmentKey(commitment).toString()) return null
            Plan(OrionAmbientReminderPreparation.normalized(id, commitment, revision), OrionAmbientReminderDescriptor.value,
                commitment.spokenNotice, startsAt, revision)
        } else if (stored.request.skill in setOf(OrionWorkdayReminderDescriptor.NAME, OrionMeetingReminderDescriptor.NAME,
                OrionRequestedReminderDescriptor.NAME)) {
            val fields = stored.request.canonicalNormalizedArguments
            val notice = (if (stored.request.skill == OrionRequestedReminderDescriptor.NAME) OrionRequestedReminderNotice.read(fields)
                else OrionForegroundNotice.read(fields)) ?: return null
            if (stored.requiresConfirmation || reminderId != notice.id || id != notice.id || row.fireGeneration != 1L ||
                row.zoneId != notice.zone.id || due != notice.due || metadata.idempotencyKey != id.toString()) return null
            Plan(notice.normalized(), notice.descriptor, notice.speech, notice.expiresAt)
        } else {
            if (!stored.requiresConfirmation || metadata.idempotencyKey != id.toString()) return null
            val descriptor = when (stored.request.policyVersion) {
                OrionSpokenReminderDescriptor.POLICY_VERSION -> OrionSpokenReminderDescriptor.value
                OrionDeliverReminderDescriptor.POLICY_VERSION -> OrionDeliverReminderDescriptor.value
                else -> return null
            }
            // All edits/snoozes revoke the alarm generation. Read the words from the encrypted, confirmed
            // action instead of decrypting the reminder again for each reconciliation or callback.
            val text = if (descriptor == OrionSpokenReminderDescriptor.value) {
                OrionReminderDeliveryPolicy.boundSpokenText(reminderId, row.fireGeneration, due,
                    stored.request.canonicalNormalizedArguments) ?: return null
            } else null
            val preview = ReminderDeliveryPreview(reminderId, row.version, row.fireGeneration, due,
                id, 0, "", stored.request.policyVersion, text)
            Plan(OrionReminderDeliveryPolicy.normalized(preview), descriptor, text, OrionReminderDeliveryPolicy.expiresAt(due))
        }
        val receipt = stored.confirmation ?: return null
        val binding = ActionConfirmationBinding(clock).prepare(plan.request)
        return plan.takeIf { stored.request == plan.request && receipt.actionId == id &&
            receipt.policyVersionAtConfirmation == plan.request.policyVersion &&
            receipt.normalizedPayloadHash == binding.normalizedPayloadHash &&
            receipt.confirmedPayloadHash == binding.normalizedPayloadHash &&
            receipt.confirmationFingerprint == binding.confirmationFingerprint &&
            receipt.payloadLockedAt == receipt.confirmedAt && receipt.confirmedAt.isBefore(due) &&
            receipt.confirmationExpiresAt == plan.expiresAt }
    }

    private fun grantActive(plan: Plan): Boolean {
        val revision = plan.revision ?: return true
        return try { qualifiedAmbientGrant?.currentRevision() == revision }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: RuntimeException) { false }
    }

    private fun ready(plan: Plan, stored: StoredAction, row: ReminderEntity) =
        grantActive(plan) && clock.wallNow() >= Instant.ofEpochMilli(row.scheduledAt) &&
            stored.confirmation?.let { ActionConfirmationBinding(clock).validate(plan.request, it) } ==
            ConfirmationBindingResult.VALID_BINDING

    fun dueReferenceAllowed(reminderId: UUID, generation: Long, actionId: UUID): Boolean {
        val row = matchingRow(reminderId, generation, actionId) ?: return false
        val stored = (actions.read(actionId) as? ActionReadResult.Ready)?.action ?: return false
        return confirmedPlan(row, stored) != null
    }

    fun dueAllowed(reminderId: UUID, generation: Long, actionId: UUID): Boolean {
        val row = matchingRow(reminderId, generation, actionId) ?: return false
        val stored = (actions.read(actionId) as? ActionReadResult.Ready)?.action ?: return false
        val plan = confirmedPlan(row, stored) ?: return false
        return ready(plan, stored, row)
    }

    fun executeDue(reminderId: UUID, generation: Long): ReminderDeliveryOutcome {
        check(!db.inTransaction() && !Thread.holdsLock(barrier)) { "External delivery must follow committed ingress." }
        if (!barrier.isOpen()) return ReminderDeliveryOutcome.UNAVAILABLE
        val row = db.reminders().find(reminderId.toString()) ?: return ReminderDeliveryOutcome.REJECTED
        if (row.fireGeneration != generation) return ReminderDeliveryOutcome.REJECTED
        val actionId = row.deliveryActionId?.let(UUID::fromString) ?: return ReminderDeliveryOutcome.REJECTED
        val stored = (actions.read(actionId) as? ActionReadResult.Ready)?.action ?: return ReminderDeliveryOutcome.UNAVAILABLE
        when (stored.status) {
            ActionStatus.SUCCEEDED -> return if (row.status == ReminderStatus.FIRED) ReminderDeliveryOutcome.POSTED else ReminderDeliveryOutcome.UNKNOWN
            ActionStatus.UNKNOWN, ActionStatus.MANUAL_REVIEW, ActionStatus.RUNNING -> return ReminderDeliveryOutcome.UNKNOWN
            ActionStatus.CONFIRMED -> Unit
            else -> return ReminderDeliveryOutcome.REJECTED
        }
        val plan = confirmedPlan(row, stored) ?: return ReminderDeliveryOutcome.REJECTED
        if (!ready(plan, stored, row) || matchingRow(reminderId, generation, actionId) == null) return ReminderDeliveryOutcome.REJECTED
        val requiredEvents = if (plan.text == null) 1 else 2
        if (db.events().count() > 10_000 - requiredEvents) return ReminderDeliveryOutcome.UNAVAILABLE
        val descriptor = plan.descriptor
        val expected = plan.request
        val text = plan.text
        val originalReceipt = stored.confirmation ?: return ReminderDeliveryOutcome.REJECTED
        val authority = object : ActionExecutionAuthority {
            override fun startupBarrierOpen() = barrier.isOpen()
            override fun descriptorFor(skill: String) = descriptor.takeIf { it.name == skill }
            override fun currentPolicyVersion() = expected.policyVersion
            override fun policyAllows(request: NormalizedActionRequest) = request == expected && grantActive(plan) &&
                matchingRow(reminderId, generation, actionId) != null &&
                !clock.wallNow().isBefore(Instant.ofEpochMilli(row.scheduledAt))
            override fun capabilityAvailable(capability: Capability) = when (capability) {
                OrionAmbientReminderDescriptor.CAPABILITY -> grantActive(plan) && (speaker != null || available())
                OrionDeliverReminderDescriptor.DELIVERY_CAPABILITY -> available()
                else -> false
            }
            override fun permissionGranted(permission: String) = when (permission) {
                OrionAmbientReminderDescriptor.RECORD_PERMISSION -> plan.revision != null && grantActive(plan)
                OrionDeliverReminderDescriptor.POST_PERMISSION -> poster.permissionGranted()
                else -> false
            }
            override fun userPresent() = false // This descriptor explicitly authorizes a future one-shot background alert.
        }
        val execution = OrionActionExecutionStore(db, actions, clock, authority)
        val claim = barrier.whileOpen {
            val lease = if (plan.text == null) Duration.ofSeconds(30) else Duration.ofMinutes(2)
            execution.claim(actionId, stored.version, "orion_reminder_delivery_main", lease)
        } as? ActionClaimResult.Claimed ?: return ReminderDeliveryOutcome.UNAVAILABLE
        check(!db.inTransaction() && !Thread.holdsLock(barrier))
        val notification = (OrionPostNotificationPreparer.prepare(PostNotification(actionId,
            OrionReminderDeliveryPolicy.TITLE, OrionReminderDeliveryPolicy.BODY, actionId, reminderId)) as PostNotificationPreparation.Ready).notification
        fun permitted(): Boolean {
            if (db.inTransaction() || Thread.holdsLock(barrier) || !barrier.isOpen()) return false
            val current = db.actions().find(actionId.toString()) ?: return false
            if (current.status != ActionStatus.RUNNING || current.version != claim.version ||
                current.executionId != claim.lease.executionId.toString() || current.claimedBy != claim.lease.claimedBy ||
                current.leaseBootSessionId != claim.lease.bootSessionId.bootCount ||
                current.leaseStartedElapsedRealtime != claim.lease.startedElapsedRealtime ||
                current.leaseExpiresElapsedRealtime != claim.lease.expiresElapsedRealtime) return false
            val bound = (actions.read(actionId) as? ActionReadResult.Ready)?.action ?: return false
            if (bound.request != expected || bound.confirmation != originalReceipt ||
                ActionExecutionValidation.denyReason(bound.request, bound.requiresConfirmation, authority) != null) return false
            // Resample clocks after potentially slow platform/database capability work.
            if (!barrier.isOpen() || !grantActive(plan) || (plan.revision == null && (!available() || !poster.permissionGranted()))) return false
            // Capability reads can cross Binder. Cancellation/snooze or series revocation
            // during that work must invalidate the exact binding before invocation.
            val latestOwner = db.actions().find(actionId.toString()) ?: return false
            if (latestOwner.status != ActionStatus.RUNNING || latestOwner.version != claim.version ||
                latestOwner.executionId != claim.lease.executionId.toString() || latestOwner.claimedBy != claim.lease.claimedBy ||
                latestOwner.leaseBootSessionId != claim.lease.bootSessionId.bootCount ||
                latestOwner.leaseStartedElapsedRealtime != claim.lease.startedElapsedRealtime ||
                latestOwner.leaseExpiresElapsedRealtime != claim.lease.expiresElapsedRealtime ||
                matchingRow(reminderId, generation, actionId) == null) return false
            if (ActionConfirmationBinding(clock).validate(expected, originalReceipt) != ConfirmationBindingResult.VALID_BINDING) return false
            if (claim.lease.statusAt(clock.monotonicNow()) != ActionLeaseStatus.ACTIVE) return false
            return grantActive(plan) && barrier.isOpen() && !db.inTransaction() && !Thread.holdsLock(barrier)
        }
        var speechEvent: String? = null
        val skill = OrionDeliverReminderSkill(descriptor, OrionOwnedReminderDelivery { input, context ->
            if (input.reminderId != reminderId || input.generation != generation || input.scheduledAt.toEpochMilli() != row.scheduledAt ||
                context.actionId != actionId || context.executionId != claim.lease.executionId || context.actionVersion != claim.version)
                return@OrionOwnedReminderDelivery ReminderDeliveryEffectResult.NOT_OWNED
            if (!permitted()) return@OrionOwnedReminderDelivery ReminderDeliveryEffectResult.NOT_INVOKED
            fun maySpeak() = OrionReminderDeliveryPolicy.maySpeak(input.scheduledAt, clock.wallNow(), currentZone())
            val timely = text != null && maySpeak()
            val result = if (timely && speaker != null) {
                speaker.speak(actionId, text, OrionNotificationInvocationPermit { permitted() && maySpeak() })
            } else NotificationPostResult.NOT_INVOKED
            if (text != null) speechEvent = when {
                result == NotificationPostResult.POSTED -> OrionEventDao.REMINDER_SPOKEN
                !timely || !maySpeak() -> OrionEventDao.REMINDER_SPEECH_SUPPRESSED
                else -> OrionEventDao.REMINDER_SPEECH_FALLBACK
            }
            // An uncertain utterance must never produce a second external effect.
            val delivered = if (result == NotificationPostResult.NOT_INVOKED) {
                poster.post(actionId, notification, OrionNotificationInvocationPermit { permitted() })
            } else result
            when (delivered) {
                NotificationPostResult.POSTED -> ReminderDeliveryEffectResult.POSTED
                NotificationPostResult.NOT_INVOKED -> ReminderDeliveryEffectResult.NOT_INVOKED
                NotificationPostResult.NOT_OWNED -> ReminderDeliveryEffectResult.NOT_OWNED
                NotificationPostResult.UNKNOWN -> ReminderDeliveryEffectResult.UNKNOWN
            }
        })
        val intent = OrionIntent(descriptor.name, 1.0,
            OrionReminderDeliveryPreparer.prepare(reminderId, generation, Instant.ofEpochMilli(row.scheduledAt)),
            "SCHEDULER", false, actionId)
        val result = try {
            when (skill.executeOwned(intent, SkillContext(actionId, claim.lease.executionId, claim.version))) {
                ReminderDeliveryEffectResult.POSTED -> NotificationPostResult.POSTED
                ReminderDeliveryEffectResult.NOT_INVOKED -> NotificationPostResult.NOT_INVOKED
                ReminderDeliveryEffectResult.NOT_OWNED -> NotificationPostResult.NOT_OWNED
                ReminderDeliveryEffectResult.UNKNOWN -> NotificationPostResult.UNKNOWN
            }
        } catch (cancelled: CancellationException) {
            markUnknown(execution, actionId, claim); throw cancelled
        } catch (interrupted: InterruptedException) {
            markUnknown(execution, actionId, claim); Thread.currentThread().interrupt(); throw interrupted
        } catch (_: Exception) { NotificationPostResult.UNKNOWN }
        return when (result) {
            NotificationPostResult.POSTED -> try {
                db.runInTransaction {
                    check(execution.finish(actionId, claim.version, claim.lease.executionId, ActionStatus.SUCCEEDED) == ActionMutation.APPLIED)
                    val current = matchingRow(reminderId, generation, actionId) ?: error("Reminder changed during delivery.")
                    val at = clock.wallNow().toEpochMilli()
                    val event = DomainEventOutboxEntity(UUID.randomUUID().toString(), current.reminderId, current.version + 1,
                        "REMINDER_FIRED", 1, current.sensitivity, at, actionId.toString())
                    check(db.reminderSchedules().completeDeliveryWithEvent(current.reminderId, current.version, generation,
                        actionId.toString(), at, event) == ActionMutation.APPLIED)
                    speechEvent?.let { db.events().append(event.copy(eventId = UUID.randomUUID().toString(), eventType = it)) }
                    OrionReminderSeriesAdvancer(db).advance(current.reminderId, generation, actionId.toString(), at)
                }
                ReminderDeliveryOutcome.POSTED
            } catch (_: Exception) {
                markUnknown(execution, actionId, claim); ReminderDeliveryOutcome.UNKNOWN
            }
            NotificationPostResult.UNKNOWN -> {
                markUnknown(execution, actionId, claim); ReminderDeliveryOutcome.UNKNOWN
            }
            NotificationPostResult.NOT_INVOKED -> {
                execution.finish(actionId, claim.version, claim.lease.executionId, ActionStatus.FAILED)
                ReminderDeliveryOutcome.UNAVAILABLE
            }
            NotificationPostResult.NOT_OWNED -> {
                // An adapter without matching ownership cannot assert absence of an invocation.
                markUnknown(execution, actionId, claim); ReminderDeliveryOutcome.UNKNOWN
            }
        }
    }
    private fun matchingRow(id: UUID, generation: Long, actionId: UUID): ReminderEntity? = db.reminders().find(id.toString())?.takeIf {
        it.status == ReminderStatus.PENDING && it.fireGeneration == generation && it.deliveryActionId == actionId.toString() &&
            OrionReminderSeriesAdvancer(db).referenceAllowed(it.reminderId, generation, actionId.toString(), it.scheduledAt)
    }
    private fun available() = poster.permissionGranted() && poster.availability() == NotificationAvailability.AVAILABLE
    private fun markUnknown(execution: OrionActionExecutionStore, id: UUID, claim: ActionClaimResult.Claimed) {
        execution.finish(id, claim.version, claim.lease.executionId, ActionStatus.UNKNOWN)
    }
}
