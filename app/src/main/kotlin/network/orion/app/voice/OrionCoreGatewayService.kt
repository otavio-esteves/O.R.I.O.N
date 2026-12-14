package network.orion.app.voice

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.RemoteCallbackList
import android.os.RemoteException
import android.util.Log
import java.time.ZoneId
import java.util.UUID
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import network.orion.app.OrionApplication
import network.orion.app.BuildConfig
import network.orion.core.ipc.OrionIpcProtocol
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceCoreResponse
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.time.AndroidOrionClock
import network.orion.voice.ipc.*
import network.orion.voice.service.OrionAmbientListening

/** Private versioned transport. The MAIN runtime owns the durable, encrypted admission. */
class OrionCoreGatewayService : Service() {
    private val core get() = (application as OrionApplication).mainRuntime
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val callbacks = RemoteCallbackList<IOrionVoiceCallback>()
    internal class Subscriber(val id: UUID, timeSource: TimeSource = TimeSource.Monotonic) {
        var lastSequence = -1L
        private val registeredAt = timeSource.markNow()

        fun expired() = registeredAt.elapsedNow().inWholeMilliseconds >= ORION_VOICE_CALLBACK_TIMEOUT_MILLIS
    }
    private val pump = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for (signal in pump) {
                do {
                    val ingress = core?.voiceIngress
                    try {
                        ingress?.drain()
                        core?.reminderDelivery?.flushAuthorized()
                        publishCallbacks(ingress)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        core?.refreshVoiceHealth(failure = true)
                    }
                    if (callbacks.registeredCallbackCount == 0) break
                    delay(150)
                } while (isActive)
            }
        }
    }

    private val endpoint = object : IOrionVoiceCoreGateway.Stub() {
        override fun getProtocolVersion(): IntArray {
            enforceAppCaller()
            val local = OrionVoiceCoreProtocol.CURRENT
            return intArrayOf(local.protocolMajor, local.protocolMinor)
        }

        override fun getCoreReadiness(protocolMajor: Int, protocolMinor: Int): String? {
            enforceAppCaller()
            if (!compatible(protocolMajor) || protocolMinor < 0) return null
            return core?.health?.value?.core?.readiness?.name
        }

        override fun submitUtterance(protocolMajor: Int, request: Bundle): String {
            enforceAppCaller()
            if (!compatible(protocolMajor)) return OrionVoiceAdmission.PROTOCOL_MISMATCH.name
            val decoded = OrionVoiceWire.readRequest(request) ?: return OrionVoiceAdmission.REJECTED_INVALID.name
            if (decoded.source == OrionVoiceSource.AMBIENT_QUALIFICATION) return qualifyObservation(decoded).name
            val runtime = core
            val result = runtime?.voiceIngress?.submit(decoded) ?: OrionVoiceAdmission.CORE_UNAVAILABLE
            when (result) {
                OrionVoiceAdmission.ACCEPTED, OrionVoiceAdmission.QUEUED_DURING_RECOVERY,
                OrionVoiceAdmission.DUPLICATE_REQUEST -> {
                    runtime?.voiceTranscriptPreview?.publish(decoded)
                    pump.trySend(Unit)
                }
                // A successful transcription is still useful in the open turn when the Core cannot answer.
                OrionVoiceAdmission.CORE_UNAVAILABLE -> runtime?.voiceTranscriptPreview?.publish(decoded)
                else -> Unit
            }
            return result.name
        }

        override fun getVoiceRequestStatus(protocolMajor: Int, requestId: String, afterSequence: Long): Bundle? {
            enforceAppCaller()
            if (!compatible(protocolMajor) || afterSequence !in -1..2) return null
            val id = OrionVoiceWire.requestId(requestId) ?: return null
            return core?.voiceIngress?.responses(id)?.firstOrNull { it.sequence > afterSequence }?.let(OrionVoiceWire::response)
        }

        override fun cancelVoiceRequest(protocolMajor: Int, requestId: String): Boolean {
            enforceAppCaller()
            if (!compatible(protocolMajor)) return false
            val id = OrionVoiceWire.requestId(requestId) ?: return false
            val cancelled = core?.voiceIngress?.cancel(id) == true
            if (cancelled) pump.trySend(Unit)
            return cancelled
        }

        override fun registerVoiceCallback(protocolMajor: Int, requestId: String, callback: IOrionVoiceCallback): Boolean {
            enforceAppCaller()
            if (!compatible(protocolMajor)) return false
            val id = OrionVoiceWire.requestId(requestId) ?: return false
            val registered = synchronized(callbacks) {
                callbacks.registeredCallbackCount < 8 && callbacks.register(callback, Subscriber(id))
            }
            if (registered) pump.trySend(Unit)
            return registered
        }

        override fun unregisterVoiceCallback(callback: IOrionVoiceCallback) {
            enforceAppCaller()
            callbacks.unregister(callback)
        }

        override fun healthCheck(protocolMajor: Int): Boolean {
            enforceAppCaller()
            return compatible(protocolMajor) && core?.health?.value?.core?.readiness?.isStartupBarrierOpen == true
        }

        override fun getTranscriptHistoryRevision(protocolMajor: Int, protocolMinor: Int): Long {
            enforceAppCaller()
            if (!supportsTranscriptHistory(protocolMajor, protocolMinor)) return -1L
            return core?.transcriptHistory?.value?.revision() ?: -1L
        }

        override fun archiveTranscript(protocolMajor: Int, protocolMinor: Int, consentRevision: Long, request: Bundle): String {
            enforceAppCaller()
            if (!supportsTranscriptHistory(protocolMajor, protocolMinor)) return OrionTranscriptArchiveResult.UNAVAILABLE.name
            val decoded = OrionVoiceWire.readRequest(request) ?: return OrionTranscriptArchiveResult.INVALID.name
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED ||
                (decoded.source == OrionVoiceSource.AMBIENT_QUALIFICATION && !OrionAmbientListening.eligible(this@OrionCoreGatewayService))) {
                return OrionTranscriptArchiveResult.DISABLED.name
            }
            val history = core?.transcriptHistory?.value ?: return OrionTranscriptArchiveResult.UNAVAILABLE.name
            val result = history.archive(decoded, consentRevision)
            if (result == OrionTranscriptArchiveResult.QUEUED) history.drain()
            return result.name
        }
    }

    private fun qualifyObservation(request: VoiceUtteranceRequest): OrionVoiceAdmission {
        if (!BuildConfig.ORION_AMBIENT_QUALIFICATION || !request.isFinalTranscript || request.locale != "pt-BR" ||
            !OrionAmbientListening.eligible(this))
            return OrionVoiceAdmission.REJECTED_INVALID
        val now = AndroidOrionClock(contentResolver).wallNow()
        if (request.capturedAt < now.minusSeconds(45) || request.capturedAt > now.plusSeconds(5))
            return OrionVoiceAdmission.REJECTED_INVALID
        val runtime = core ?: return OrionVoiceAdmission.CORE_UNAVAILABLE
        val zone = ZoneId.systemDefault()
        runtime.reminderDelivery?.submitAmbientObservation(request, zone)?.let { return it }
        val commitment = OrionAmbientCommitment.parseForReview(request.text, request.capturedAt, zone)
            ?: return OrionVoiceAdmission.REJECTED_INVALID
        val result = runtime.offerAmbientReminderReview(commitment, request)
        if (result == OrionVoiceAdmission.ACCEPTED) Log.i("orion_ambient_probe", "COMMITMENT_REVIEW_OFFERED")
        return result
    }

    private fun publishCallbacks(ingress: OrionVoiceIngress?) {
        val finished = mutableSetOf<IOrionVoiceCallback>()
        val count = callbacks.beginBroadcast()
        try {
            repeat(count) { index ->
                val callback = callbacks.getBroadcastItem(index)
                val owner = callbacks.getBroadcastCookie(index) as Subscriber
                val responses: List<VoiceCoreResponse> = ingress?.responses(owner.id).orEmpty()
                for (response in responses.filter { it.sequence > owner.lastSequence }) {
                    try {
                        callback.onResponse(OrionVoiceWire.response(response))
                    } catch (_: RemoteException) {
                        finished += callback
                        break
                    }
                    owner.lastSequence = response.sequence
                    if (response.terminalState != null) finished += callback
                }
                if (owner.expired()) finished += callback
            }
        } finally { callbacks.finishBroadcast() }
        finished.forEach(callbacks::unregister)
    }

    override fun onBind(intent: Intent) = endpoint

    override fun onDestroy() {
        scope.cancel()
        callbacks.kill()
        super.onDestroy()
    }

    private fun compatible(major: Int) = major == OrionIpcProtocol.CURRENT.protocolMajor

    private fun supportsTranscriptHistory(major: Int, minor: Int) =
        compatible(major) && minor >= OrionVoiceCoreProtocol.TRANSCRIPT_HISTORY_MINOR

    private fun enforceAppCaller() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Invalid voice gateway caller.")
    }
}
