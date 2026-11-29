package network.orion.app.reminderdelivery

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import network.orion.core.actions.NormalizedActionRequest
import network.orion.core.orchestrator.reminders.ReminderDeliveryPreview
import network.orion.core.sentinel.OrionQuietHours
import network.orion.core.skills.metadata.reminders.OrionDeliverReminderDescriptor
import network.orion.core.skills.metadata.reminders.OrionSpokenReminderDescriptor

/** One-shot consent covers the selected delivery and a bounded window after the due time. */
internal object OrionReminderDeliveryPolicy {
    val MAX_FUTURE: Duration = Duration.ofDays(365)
    val MAX_LATENESS: Duration = Duration.ofDays(1)
    const val TITLE = "O.R.I.O.N."
    const val BODY = "Você tem um lembrete."
    const val CHANNEL = "orion_reminders"
    fun expiresAt(scheduledAt: Instant): Instant = scheduledAt.plus(MAX_LATENESS)
    fun canonical(id: UUID, generation: Long, at: Instant): String =
        "{\"reminderId\":\"$id\",\"generation\":$generation,\"scheduledAt\":${at.toEpochMilli()}}"
    private val quietHours = OrionQuietHours(LocalTime.of(22, 0), LocalTime.of(8, 0))
    private val speechWindow = Duration.ofMinutes(15)

    fun maySpeak(due: Instant, now: Instant, localZone: ZoneId) =
        now >= due && now < due.plus(speechWindow) && !quietHours.contains(now.atZone(localZone).toLocalTime())

    fun spokenText(title: String, due: Instant, zone: ZoneId): String {
        val time = due.atZone(zone)
        val hour = if (time.minute == 0) "${time.hour}h" else "${time.hour}h${time.minute.toString().padStart(2, '0')}"
        return "Lembrete das $hour. $title"
    }

    fun boundSpokenText(id: UUID, generation: Long, due: Instant, arguments: String): String? {
        val prefix = canonical(id, generation, due) + "|"
        if (!arguments.startsWith(prefix)) return null
        return arguments.substring(prefix.length).takeIf {
            it.isNotBlank() && it.length <= network.orion.voice.ipc.OrionReminderSpeechProtocol.MAX_TEXT &&
                it.none(Char::isISOControl)
        }
    }

    fun normalized(preview: ReminderDeliveryPreview): NormalizedActionRequest {
        val spoken = preview.policyVersion == OrionSpokenReminderDescriptor.POLICY_VERSION
        val descriptor = if (spoken) OrionSpokenReminderDescriptor.value else OrionDeliverReminderDescriptor.value
        val target = canonical(preview.reminderId, preview.generation, preview.scheduledAt)
        val arguments = if (spoken) "$target|${requireNotNull(preview.spokenText)}" else target
        return NormalizedActionRequest(preview.actionId, descriptor.name,
            arguments, "reminder/${preview.reminderId}",
            descriptor.authorizationLevel, descriptor.argumentSchemaVersion, descriptor.sideEffectClass,
            descriptor.recoveryStrategy, descriptor.idempotencyMode, preview.policyVersion)
    }
}
