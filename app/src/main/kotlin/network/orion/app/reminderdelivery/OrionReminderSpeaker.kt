package network.orion.app.reminderdelivery

import java.util.UUID
import network.orion.app.notifications.OrionNotificationInvocationPermit
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.skills.notifications.NotificationPostResult

/** NOT_INVOKED proves no audio was submitted. Once submission is uncertain the caller must never retry. */
internal fun interface OrionReminderSpeaker {
    fun speak(actionId: UUID, text: String, permit: OrionNotificationInvocationPermit): NotificationPostResult
}

/** MAIN's reader for a physically qualified, still authorized speaker profile. Absent on standard builds. */
internal fun interface OrionQualifiedAmbientGrant {
    /** Positive revision for the current grant. A renewed grant uses a new revision. */
    fun currentRevision(): Long?

    /** Only return a revision for independent evidence bound to this exact final utterance and session. */
    fun attributedRevision(request: VoiceUtteranceRequest): Long? = null
}
