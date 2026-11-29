package network.orion.app.resources

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import network.orion.core.resources.OrionInteractivePower
import network.orion.core.resources.OrionPowerChoice

internal class OrionPowerQuestion(val id: UUID, val conditions: OrionInteractivePower, val fromVoice: Boolean)

/** MAIN only. A pending choice and its voice-turn handoff live for exactly one visible interaction. */
internal class OrionForegroundPower(private val sample: () -> OrionInteractivePower) {
    private val current = MutableStateFlow<OrionPowerQuestion?>(null)
    val question = current.asStateFlow()
    private var presented = false
    private var reply: CompletableDeferred<Boolean>? = null
    private var voiceTurn: Pair<UUID, OrionPowerChoice>? = null

    /** An Android assistant overlay can be visible while MAIN has no window for this question. */
    suspend fun conditionsOutsideMainWindow(): OrionInteractivePower? {
        if (synchronized(this) { presented }) return null
        return withContext(Dispatchers.IO) { sample().takeIf { it.needsConsent } }
    }

    @Synchronized fun visible(value: Boolean, microphonePermissionDialog: UUID? = null) {
        presented = value
        if (!value) {
            voiceTurn = null
            if (microphonePermissionDialog != null && current.value?.id == microphonePermissionDialog) return
            current.value = null
            reply?.complete(false)
        }
    }

    @Synchronized fun decide(id: UUID, accept: Boolean) {
        if (presented && current.value?.id == id) reply?.complete(accept)
    }

    @Synchronized fun releaseVoice(id: UUID) {
        if (voiceTurn?.first == id) voiceTurn = null
        if (current.value?.id == id) decide(id, false)
    }

    suspend fun forVoice(id: UUID): Boolean {
        val accepted = approve(id, true, null) ?: return false
        return synchronized(this) {
            if (presented) voiceTurn = id to accepted
            presented
        }
    }

    suspend fun forInference(id: UUID, voiceSession: UUID?): OrionPowerChoice? {
        val previously = synchronized(this) {
            if (voiceSession != null && voiceTurn?.first == voiceSession) voiceTurn?.second.also { voiceTurn = null } else null
        }
        return approve(id, voiceSession != null, previously)
    }

    private suspend fun approve(id: UUID, voice: Boolean, previous: OrionPowerChoice?): OrionPowerChoice? {
        if (previous == OrionPowerChoice.USER_CONFIRMED) return previous
        val conditions = withContext(Dispatchers.IO) { sample() }
        if (!conditions.needsConsent) return OrionPowerChoice.NO_WARNING
        val deferred = CompletableDeferred<Boolean>()
        synchronized(this) {
            if (!presented || reply != null) return null
            reply = deferred
            current.value = OrionPowerQuestion(id, conditions, voice)
        }
        return try {
            if (withTimeoutOrNull(60_000) { deferred.await() } != true) return null
            OrionPowerChoice.USER_CONFIRMED
        } finally {
            synchronized(this) {
                if (reply === deferred) { current.value = null; reply = null }
            }
        }
    }
}
