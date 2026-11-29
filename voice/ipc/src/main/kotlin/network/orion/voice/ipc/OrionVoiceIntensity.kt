package network.orion.voice.ipc

import android.os.RemoteException
import kotlin.time.TimeSource
import network.orion.core.ipc.OrionIpcProtocol

/** An optional versioned capability of the private push-to-talk endpoint, independent of Core IPC. */
object OrionVoiceIntensity {
    const val VERSION = 1
    const val MAX_LEVEL = 15
    const val MIN_INTERVAL_MS = 67L

    fun supports(major: Int, extension: Int, sessionId: String) =
        major == OrionIpcProtocol.CURRENT.protocolMajor && extension == VERSION &&
            sessionId.length == 36 && OrionVoiceWire.requestId(sessionId) != null

    fun setObserver(remote: IOrionPushToTalk, id: String, owner: IOrionPushToTalkCallback, observer: IOrionVoiceIntensity?): Boolean =
        try {
            remote.observeIntensity(OrionIpcProtocol.CURRENT.protocolMajor, VERSION, id, owner, observer)
        } catch (_: RemoteException) { false }
        catch (_: RuntimeException) { false } // An older endpoint can return an empty transaction reply.
}

/** Owned by one session on one dispatcher. Replayed, late and burst updates are discarded. */
class OrionVoiceIntensityGate(private val id: String) {
    private val clock = TimeSource.Monotonic.markNow()
    private var listening = false
    private var last = -OrionVoiceIntensity.MIN_INTERVAL_MS

    fun listening(value: Boolean) { listening = value }

    fun accepts(version: Int, sessionId: String, level: Int, nowMs: Long = clock.elapsedNow().inWholeMilliseconds): Boolean {
        if (!listening || version != OrionVoiceIntensity.VERSION || sessionId != id ||
            level !in 0..OrionVoiceIntensity.MAX_LEVEL || nowMs - last < OrionVoiceIntensity.MIN_INTERVAL_MS) return false
        last = nowMs
        return true
    }
}
