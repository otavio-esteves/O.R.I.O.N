package network.orion.app.reminderdelivery

import java.time.Duration
import java.time.Instant
import java.util.UUID
import network.orion.core.actions.ActionConfirmationBinding
import network.orion.core.actions.ConfirmationBindingResult
import network.orion.core.orchestrator.reminders.ReminderDeliveryPreview
import network.orion.core.skills.metadata.reminders.OrionDeliverReminderDescriptor
import network.orion.core.time.WallClock
import org.junit.Assert.*
import org.junit.Test

class OrionReminderDeliveryPolicyTest {
    @Test fun spokenNoticeIsBoundToExactWordsAndCannotReuseNotificationConsent() {
        val at = Instant.parse("2026-11-29T22:00:00Z")
        val clock = WallClock { at.minusSeconds(30) }
        val zone = java.time.ZoneId.of("America/Sao_Paulo")
        val text = OrionReminderDeliveryPolicy.spokenText("Reunião", at, zone)
        assertEquals("Lembrete das 19h. Reunião", text)
        val preview = ReminderDeliveryPreview(UUID.randomUUID(), 0, 1, at, UUID.randomUUID(), 0, "",
            network.orion.core.skills.metadata.reminders.OrionSpokenReminderDescriptor.POLICY_VERSION, text)
        val binding = ActionConfirmationBinding(clock)
        val request = OrionReminderDeliveryPolicy.normalized(preview)
        assertEquals(text, OrionReminderDeliveryPolicy.boundSpokenText(preview.reminderId, 1, at, request.canonicalNormalizedArguments))
        assertNull(OrionReminderDeliveryPolicy.boundSpokenText(preview.reminderId, 2, at, request.canonicalNormalizedArguments))
        val receipt = binding.recordConfirmation(request, at.plusSeconds(60))
        for (changed in listOf(preview.copy(spokenText = "Ir ao mercado"),
            preview.copy(policyVersion = OrionDeliverReminderDescriptor.POLICY_VERSION, spokenText = null))) {
            assertNotEquals(ConfirmationBindingResult.VALID_BINDING, binding.validate(OrionReminderDeliveryPolicy.normalized(changed), receipt))
        }
    }

    @Test fun speechRespectsCurrentLocalQuietHoursAndFifteenMinuteWindow() {
        val zone = java.time.ZoneId.of("America/Sao_Paulo")
        val due = Instant.parse("2026-11-29T22:00:00Z")
        assertFalse(OrionReminderDeliveryPolicy.maySpeak(due, due.minusMillis(1), zone))
        assertTrue(OrionReminderDeliveryPolicy.maySpeak(due, due, zone))
        assertTrue(OrionReminderDeliveryPolicy.maySpeak(due, due.plusSeconds(899), zone))
        assertFalse(OrionReminderDeliveryPolicy.maySpeak(due, due.plusSeconds(900), zone))
        for ((hour, permitted) in listOf(7 to false, 8 to true, 21 to true, 22 to false)) {
            val local = due.atZone(zone).withHour(hour).toInstant()
            assertEquals(permitted, OrionReminderDeliveryPolicy.maySpeak(local, local, zone))
        }
    }

    @Test fun futureConsentExpiresAtExactBoundAndEveryMaterialReferenceChangesBinding() {
        val id = UUID.randomUUID()
        val due = Instant.parse("2026-11-08T10:00:00Z")
        var now = due.minusSeconds(60)
        val clock = WallClock { now }
        val binding = ActionConfirmationBinding(clock)
        val preview = ReminderDeliveryPreview(id, 0, 1, due, UUID.randomUUID(), 1, "",
            OrionDeliverReminderDescriptor.POLICY_VERSION)
        val normalized = OrionReminderDeliveryPolicy.normalized(preview)
        val expiry = OrionReminderDeliveryPolicy.expiresAt(due)
        assertEquals(Duration.ofHours(24), Duration.between(due, expiry))
        val receipt = binding.recordConfirmation(normalized, expiry)
        now = due
        assertEquals(ConfirmationBindingResult.VALID_BINDING, binding.validate(normalized, receipt))
        for (changed in listOf(preview.copy(reminderId = UUID.randomUUID()), preview.copy(generation = 2),
            preview.copy(scheduledAt = due.plusSeconds(1)), preview.copy(actionId = UUID.randomUUID()))) {
            assertEquals(ConfirmationBindingResult.CONFIRMATION_MISMATCH,
                binding.validate(OrionReminderDeliveryPolicy.normalized(changed), receipt))
        }
        now = expiry
        assertEquals(ConfirmationBindingResult.CONFIRMATION_EXPIRED, binding.validate(normalized, receipt))
    }
}
