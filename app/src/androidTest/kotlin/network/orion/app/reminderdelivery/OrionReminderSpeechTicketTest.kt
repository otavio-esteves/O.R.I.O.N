package network.orion.app.reminderdelivery

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import network.orion.voice.ipc.OrionReminderSpeechProtocol
import network.orion.skills.notifications.NotificationPostResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionReminderSpeechTicketTest {
    private val id = UUID.randomUUID()
    private val major = OrionReminderSpeechProtocol.MAJOR
    private val minor = OrionReminderSpeechProtocol.MINOR

    @Test fun expiredOrRevokedPermitCannotReleaseTextEvenToALateService() {
        var allowed = false
        val ticket = OrionReminderSpeechTicket(id, "Reunião às 19h") { allowed }
        assertNull(ticket.takeText(major, minor, id.toString()))
        assertEquals(NotificationPostResult.NOT_INVOKED, ticket.awaitResult(0))
        allowed = true
        assertNull(ticket.takeText(major, minor, id.toString()))
    }

    @Test fun ambiguousInvocationRemainsUnknownAndCannotBeClaimedTwice() {
        val ticket = OrionReminderSpeechTicket(id, "Ir ao mercado") { true }
        assertNull(ticket.takeText(major + 1, minor, id.toString()))
        assertNull(ticket.takeText(major, -1, id.toString()))
        assertNull(ticket.takeText(major, minor, UUID.randomUUID().toString()))
        assertEquals("Ir ao mercado", ticket.takeText(major, minor + 1, id.toString()))
        assertNull(ticket.takeText(major, minor, id.toString()))
        assertEquals(NotificationPostResult.UNKNOWN, ticket.awaitResult(0))
        ticket.finish(major, minor, id.toString(), OrionReminderSpeechProtocol.SPOKEN)
        assertEquals(NotificationPostResult.UNKNOWN, ticket.awaitResult(0))
    }

    @Test fun requiresCompletedPlaybackToReportSuccess() {
        val ticket = OrionReminderSpeechTicket(id, "Ir ao mercado") { true }
        ticket.finish(major, minor, id.toString(), OrionReminderSpeechProtocol.SPOKEN)
        assertEquals("Ir ao mercado", ticket.takeText(major, minor, id.toString()))
        ticket.finish(major, minor, id.toString(), OrionReminderSpeechProtocol.SPOKEN)
        assertEquals(NotificationPostResult.POSTED, ticket.awaitResult(0))
    }
}
