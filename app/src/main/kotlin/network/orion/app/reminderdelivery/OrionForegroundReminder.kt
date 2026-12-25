package network.orion.app.reminderdelivery

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.OrionVoiceDialogueHandoff
import network.orion.core.actions.ActionConfirmationBinding
import network.orion.core.actions.ActionStatus
import network.orion.core.actions.IdempotencyKeyPolicy
import network.orion.core.actions.NormalizedActionRequest
import network.orion.core.commands.reminders.CreateReminder
import network.orion.core.commands.reminders.CreateReminderPreparation
import network.orion.core.commands.reminders.OrionCreateReminderPreparer
import network.orion.core.commands.reminders.ValidatedCreateReminder
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.*
import network.orion.core.model.Sensitivity
import network.orion.core.security.OrionFieldEncryption
import network.orion.core.skills.metadata.SkillDescriptor
import network.orion.core.skills.metadata.reminders.OrionMeetingReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionRequestedReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionWorkdayReminderDescriptor
import network.orion.core.time.OrionClock
import network.orion.data.actions.*
import network.orion.data.database.*
import network.orion.data.reminders.OrionReminderStore
import network.orion.data.reminders.ReminderWriteResult
import network.orion.data.repository.*
import org.json.JSONException
import org.json.JSONObject

internal sealed interface OrionDialogueNotice {
    val id: UUID
    val title: String
    val due: Instant
    val zone: ZoneId
    val expiresAt: Instant
    val descriptor: SkillDescriptor
    val commandType: String
    val fields: String
    val speech: String?
    fun eligible(now: Instant): Boolean
    fun normalized(): NormalizedActionRequest
    fun message(now: Instant): String
}

/** Canonical one-shot authorizations from an active personal dialogue. */
internal class OrionForegroundNotice(val eventAt: Instant, override val zone: ZoneId, val minutes: Int,
    val kind: OrionAmbientCommitment.Kind) : OrionDialogueNotice {
    val meeting = kind == OrionAmbientCommitment.Kind.MEETING
    override val descriptor get() = if (meeting) OrionMeetingReminderDescriptor.value else OrionWorkdayReminderDescriptor.value
    override val expiresAt: Instant get() = if (minutes == 0) eventAt.plusSeconds(300) else eventAt
    override val commandType get() = if (meeting) "SchedulePersonalMeeting" else "ScheduleWorkdayErrand"
    init {
        require(meeting || kind in OrionAmbientCommitment.workdayKinds)
        require(minutes in 10..15 || meeting && minutes == 0)
        require(eventAt.nano == 0 && eventAt.atZone(zone).second == 0)
    }
    override val due: Instant get() = eventAt.minusSeconds(60L * minutes)
    override val id: UUID get() = UUID.nameUUIDFromBytes("orion_workday_${kind.name}|$eventAt|${zone.id}".toByteArray())
    override val fields: String get() = "${eventAt.toEpochMilli()}|${zone.id}|$minutes|${kind.name}"
    private val eventTime get() = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(eventAt)
    override val title get() = if (meeting) "Reunião às $eventTime" else kind.label
    override fun eligible(now: Instant) = due > now && eventAt <= now.plus(Duration.ofDays(8))

    override fun message(now: Instant): String {
        val date = due.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        val day = when (date) {
            today -> "hoje"
            today.plusDays(1) -> "amanhã"
            else -> "no dia " + DateTimeFormatter.ofPattern("dd/MM").format(date)
        }
        val hour = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(due)
        return if (meeting) "Vou te lembrar $day às $hour da reunião das $eventTime."
            else "Vou te lembrar $day às $hour ${kind.spokenArticle}."
    }
    override val speech: String get() = if (meeting) "Você tem uma reunião às $eventTime."
        else "Está quase na hora de sair do trabalho. Lembre ${kind.spokenArticle}."
    override fun normalized(): NormalizedActionRequest {
        return NormalizedActionRequest(id, descriptor.name, fields, "reminder/$id", descriptor.authorizationLevel,
            descriptor.argumentSchemaVersion, descriptor.sideEffectClass, descriptor.recoveryStrategy, descriptor.idempotencyMode,
            if (meeting) OrionMeetingReminderDescriptor.POLICY_VERSION else OrionWorkdayReminderDescriptor.POLICY_VERSION)
    }

    companion object {
        /** Old foreground notices encrypted just the title. Rebuild the expected label from the bound action. */
        fun legacyTitle(row: ReminderEntity, actions: OrionActionStore): String? {
            if (row.deliveryActionId != row.reminderId || row.sensitivity != Sensitivity.SENSITIVE) return null
            val id = UUID.fromString(row.reminderId)
            val action = (actions.read(id) as? ActionReadResult.Ready)?.action ?: return null
            if (action.requiresConfirmation || action.confirmation == null ||
                action.request.skill !in setOf(OrionMeetingReminderDescriptor.NAME, OrionWorkdayReminderDescriptor.NAME)) return null
            val notice = read(action.request.canonicalNormalizedArguments) ?: return null
            return notice.title.takeIf { notice.id == id && notice.due.toEpochMilli() == row.scheduledAt &&
                notice.zone.id == row.zoneId && action.request == notice.normalized() }
        }

        fun prepare(commitment: OrionAmbientCommitment, at: Instant): OrionForegroundNotice? {
            val minutes = commitment.interactiveLeadMinutes ?: return null
            val meeting = commitment.kind == OrionAmbientCommitment.Kind.MEETING && commitment.title == commitment.kind.label
            if ((!commitment.workdayErrand && !meeting) || minutes !in 10..15) return null
            val lead = if (meeting && commitment.startsAt.minusSeconds(minutes * 60L) <= at) 0 else minutes
            return OrionForegroundNotice(commitment.startsAt, commitment.zone, lead, commitment.kind)
        }

        fun read(value: String): OrionForegroundNotice? = try {
            val fields = value.split('|')
            if (fields.size == 4) OrionForegroundNotice(Instant.ofEpochMilli(fields[0].toLong()), ZoneId.of(fields[1]),
                fields[2].toInt(), OrionAmbientCommitment.Kind.valueOf(fields[3])).takeIf { it.fields == value } else null
        } catch (_: IllegalArgumentException) { null } catch (_: java.time.DateTimeException) { null }
    }
}

internal class OrionRequestedReminderNotice private constructor(private val reminder: ValidatedCreateReminder) : OrionDialogueNotice {
    override val id get() = reminder.reminderId
    override val title get() = reminder.title
    override val due get() = reminder.scheduledAt
    override val zone get() = reminder.zoneId
    override val expiresAt get() = OrionReminderDeliveryPolicy.expiresAt(due)
    override val descriptor get() = OrionRequestedReminderDescriptor.value
    override val commandType get() = TYPE
    override val fields get() = reminder.canonicalNormalizedArguments
    override val speech: String? get() = null

    override fun eligible(now: Instant) = due > now && due <= now.plus(OrionReminderDeliveryPolicy.MAX_FUTURE)
    override fun normalized() = NormalizedActionRequest(id, descriptor.name, fields, "reminder/$id",
        descriptor.authorizationLevel, descriptor.argumentSchemaVersion, descriptor.sideEffectClass,
        descriptor.recoveryStrategy, descriptor.idempotencyMode, OrionRequestedReminderDescriptor.POLICY_VERSION)

    override fun message(now: Instant): String = "Lembrete “$title” programado para ${display.format(due.atZone(zone))}."

    companion object {
        const val TYPE = "ScheduleRequestedReminder"
        private val display = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")

        fun prepare(command: CreateReminder): OrionRequestedReminderNotice? =
            (OrionCreateReminderPreparer.prepare(command) as? CreateReminderPreparation.Ready)?.reminder?.let(::OrionRequestedReminderNotice)

        fun read(value: String): OrionRequestedReminderNotice? = try {
            val fields = JSONObject(value)
            val id = UUID.fromString(fields.getString("reminderId"))
            prepare(CreateReminder(id, fields.getString("title"), Instant.ofEpochMilli(fields.getLong("scheduledAtEpochMillis")),
                ZoneId.of(fields.getString("zoneId")), id, id))?.takeIf { it.fields == value }
        } catch (_: JSONException) { null } catch (_: IllegalArgumentException) { null } catch (_: java.time.DateTimeException) { null }
    }
}

internal class OrionForegroundReminder(
    private val db: OrionDatabase, encryption: OrionFieldEncryption, private val clock: OrionClock,
    barrier: StartupBarrier, readiness: () -> CoreReadiness, storageAvailable: () -> Boolean,
    private val admissionAllowed: () -> Boolean, private val deliveryAvailable: () -> Boolean,
    private val handoffs: OrionReminderAuthorizationHandoffs,
) {
    private val actions = OrionActionStore(db, encryption, clock)
    private val reminders = OrionReminderStore(db, encryption, clock)
    private val binding = ActionConfirmationBinding(clock)
    private fun keys(notice: OrionDialogueNotice): IdempotencyKeyPolicy {
        val retention = if (notice is OrionRequestedReminderNotice)
            OrionReminderDeliveryPolicy.MAX_FUTURE.plus(OrionReminderDeliveryPolicy.MAX_LATENESS) else Duration.ofDays(90)
        return IdempotencyKeyPolicy("MAIN_DIALOGUE", notice.descriptor.name, retention, 1, OrionActionStore.IDEMPOTENCY_UNIQUE_CONSTRAINT)
    }
    private val store = OrionDurableIngressStore(db, encryption, clock, barrier, LocalIngressConsumer { payload ->
        val bytes = payload.copyContent() ?: return@LocalIngressConsumer LocalIngressDisposition.REJECTED
        val notice = try {
            val fields = bytes.decodeToString(throwOnInvalidSequence = true)
            if (payload.commandType == OrionRequestedReminderNotice.TYPE) OrionRequestedReminderNotice.read(fields)
            else OrionForegroundNotice.read(fields)
        } catch (_: java.nio.charset.CharacterCodingException) { null } finally { bytes.fill(0) }
        if (notice == null || payload.source != SOURCE || payload.commandType != notice.commandType || payload.schemaVersion != 1 ||
            payload.sensitivity != Sensitivity.SENSITIVE || payload.referenceId != null ||
            notice.id != payload.ingressId || notice.id != payload.idempotencyKey || !deliveryAvailable() ||
            !notice.eligible(clock.wallNow()) || db.events().count() >= 9998) return@LocalIngressConsumer LocalIngressDisposition.REJECTED
        val id = notice.id
        val request = notice.normalized()
        val registered = actions.register(request, keys(notice), id.toString(), id, Sensitivity.SENSITIVE, requiresConfirmation = false)
        check(registered.outcome == ActionStoreOutcome.REGISTERED && registered.actionId == id)
        // Registration samples the wall clock. A receipt taken earlier can predate the stored action.
        val receipt = binding.recordConfirmation(request, notice.expiresAt)
        // Roll back the registration if the deadline passed during the write.
        check(receipt.confirmedAt.isBefore(notice.due))
        check(actions.confirm(id, 0, receipt, request.policyVersion).outcome == ActionStoreOutcome.APPLIED)
        val create = OrionCreateReminderPreparer.prepare(CreateReminder(id, notice.title, notice.due, notice.zone, id, id))
        check(create is CreateReminderPreparation.Ready)
        val content = create.reminder.canonicalNormalizedArguments.toByteArray(Charsets.UTF_8)
        try {
            check(reminders.create(id, content, Sensitivity.SENSITIVE, notice.due, notice.zone, id) is ReminderWriteResult.Stored)
        } finally { content.fill(0) }
        check(db.reminderSchedules().bindForegroundDelivery(id.toString(), clock.wallNow().toEpochMilli()) == ActionMutation.APPLIED)
        check(handoffs.remember(id, id, id))
        LocalIngressDisposition.CONSUMED
    }, SCOPE)
    val ingress = DurableIngressCoordinator(store, barrier, readiness, storageAvailable)

    fun submit(commitment: OrionAmbientCommitment): String =
        OrionForegroundNotice.prepare(commitment, clock.wallNow())?.let(::submit) ?: UNAVAILABLE

    fun submitRequested(command: CreateReminder): String =
        OrionRequestedReminderNotice.prepare(command)?.let(::submit) ?: UNAVAILABLE

    private fun submit(notice: OrionDialogueNotice): String =
        enqueue(notice) ?: finish(notice)

    fun submitFromVoice(notice: OrionDialogueNotice): OrionVoiceDialogueHandoff {
        check(db.inTransaction())
        val failure = enqueue(notice)
        return if (failure != null) OrionVoiceDialogueHandoff(failure)
            else OrionVoiceDialogueHandoff(QUEUED) { finish(notice) }
    }

    private fun enqueue(notice: OrionDialogueNotice): String? {
        if (!admissionAllowed() || !notice.eligible(clock.wallNow())) return UNAVAILABLE
        val bytes = notice.fields.toByteArray()
        val outcome = try {
            ingress.submit(DurableIngressRequest(notice.id, SCOPE, notice.id, SOURCE, notice.commandType, 1, Sensitivity.SENSITIVE,
                false, null, bytes, 90_000L, keys(notice).retention.toMillis(), correlationId = notice.id))
        } finally { bytes.fill(0) }
        when (outcome) {
            DurableIngressOutcome.IDEMPOTENCY_CONFLICT, DurableIngressOutcome.INGRESS_ID_CONFLICT ->
                return if (notice is OrionRequestedReminderNotice) "Já recebi esse pedido com outros dados. Confira em Lembretes."
                else "Já existe um aviso para esse horário. Confira o horário em Lembretes."
            DurableIngressOutcome.QUEUED, DurableIngressOutcome.DEDUP -> return null
            else -> return UNAVAILABLE
        }
    }

    private fun finish(notice: OrionDialogueNotice): String {
        check(!db.inTransaction())
        ingress.drain(25)
        handoffs.flush()
        val id = notice.id.toString()
        val row = db.reminders().find(id)
        if (row?.status == ReminderStatus.PENDING && row.deliveryActionId == id && row.scheduledAt == notice.due.toEpochMilli() &&
            db.actions().find(id)?.status == ActionStatus.CONFIRMED) return notice.message(clock.wallNow())
        return if (db.ingress().find(id)?.status == DurableIngressStatus.QUEUED) QUEUED
            else UNAVAILABLE
    }

    companion object {
        const val UNAVAILABLE = "Não consegui programar o aviso. Confira a disponibilidade dos alertas em Lembretes."
        private const val QUEUED = "Pedido recebido. O lembrete aguarda processamento."
        private const val SCOPE = "orion_workday_reminder_v1"
        private const val SOURCE = "FOREGROUND_DIALOGUE"
    }
}
