package network.orion.app.voice

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import network.orion.core.commands.reminders.CreateReminder
import network.orion.core.time.WallClock

/** One transient draft from ambient speech. Saving still requires the Activity's reminder flow. */
internal class OrionAmbientReminderReview(private val clock: WallClock) {
    private val mutableDraft = MutableStateFlow<CreateReminder?>(null)
    val draft = mutableDraft.asStateFlow()
    private var lastCapture: Instant? = null
    private var lastCommitment: OrionAmbientCommitment? = null

    @Synchronized fun offer(commitment: OrionAmbientCommitment, capturedAt: Instant, id: UUID, trace: UUID): Boolean {
        if (commitment.interactiveReminderAt(capturedAt) <= clock.wallNow()) return false
        if (lastCapture?.let { capturedAt <= it } == true) return false
        lastCapture = capturedAt
        if (commitment != lastCommitment) {
            lastCommitment = commitment
            mutableDraft.value = commitment.prepareReview(id, trace, capturedAt)
        }
        return true
    }

    fun isCurrent(value: CreateReminder): Boolean = mutableDraft.value == value && value.scheduledAt > clock.wallNow()

    fun dismiss(value: CreateReminder) {
        mutableDraft.compareAndSet(value, null)
    }

    @Synchronized fun reset() {
        lastCapture = null
        lastCommitment = null
        mutableDraft.value = null
    }
}
