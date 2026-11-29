package network.orion.app.reminderdelivery

import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Process
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource
import network.orion.app.notifications.OrionNotificationInvocationPermit
import network.orion.skills.notifications.NotificationPostResult
import network.orion.voice.ipc.IOrionReminderSpeechTicket
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech
import network.orion.voice.service.OrionReminderSpeechService

/** Called off the UI thread after the Core has committed the execution lease. */
internal class AndroidOrionReminderSpeaker(private val context: Context) : OrionReminderSpeaker {
    override fun speak(actionId: UUID, text: String, permit: OrionNotificationInvocationPermit): NotificationPostResult {
        if (text.isBlank() || text.length > Speech.MAX_TEXT || !permit.allows()) return NotificationPostResult.NOT_INVOKED
        val ticket = OrionReminderSpeechTicket(actionId, text, permit)
        val args = Bundle().apply {
            putInt(Speech.MAJOR_KEY, Speech.MAJOR)
            putInt(Speech.MINOR_KEY, Speech.MINOR)
            putString(Speech.ID_KEY, actionId.toString())
            putBinder(Speech.TICKET_KEY, ticket)
        }
        try {
            context.startForegroundService(Intent(context, OrionReminderSpeechService::class.java).putExtras(args))
                ?: return ticket.awaitResult(0)
        } catch (_: RuntimeException) {
            return ticket.awaitResult(0)
        }
        return ticket.awaitResult(6_500)
    }
}

/** After a timeout the transport can never acquire text. A lost acknowledgement after release is uncertain. */
internal class OrionReminderSpeechTicket(
    private val id: UUID,
    text: String,
    private val permit: OrionNotificationInvocationPermit,
) : IOrionReminderSpeechTicket.Stub() {
    private val terminal = CountDownLatch(1)
    private val issuedAt = TimeSource.Monotonic.markNow()
    private var pending: String? = text
    private var issued = false
    private var outcome: NotificationPostResult? = null

    private fun matches(major: Int, minor: Int, actionId: String?) =
        Binder.getCallingUid() == Process.myUid() && Speech.compatible(major, minor) && actionId == id.toString()

    override fun takeText(major: Int, minor: Int, actionId: String?): String? {
        if (!matches(major, minor, actionId) || !permit.allows()) return null
        return synchronized(this) {
            if (outcome != null || issuedAt.elapsedNow().inWholeMilliseconds >= 6_500) return@synchronized null
            pending?.also { pending = null; issued = true }
        }
    }

    @Synchronized override fun finish(major: Int, minor: Int, actionId: String?, result: Int) {
        if (!matches(major, minor, actionId) || outcome != null) return
        outcome = when (result) {
            Speech.SPOKEN -> if (issued) NotificationPostResult.POSTED else return
            Speech.NOT_INVOKED -> NotificationPostResult.NOT_INVOKED
            else -> if (issued) NotificationPostResult.UNKNOWN else NotificationPostResult.NOT_INVOKED
        }
        pending = null
        terminal.countDown()
    }

    fun awaitResult(timeoutMillis: Long): NotificationPostResult {
        try { terminal.await(timeoutMillis, TimeUnit.MILLISECONDS) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        return synchronized(this) {
            val result = outcome ?: if (issued) NotificationPostResult.UNKNOWN else NotificationPostResult.NOT_INVOKED
            outcome = result
            pending = null
            result
        }
    }
}
