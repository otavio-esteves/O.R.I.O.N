package network.orion.voice.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import java.util.UUID
import android.os.IBinder
import android.os.Bundle
import android.os.RemoteException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import network.orion.core.ipc.IpcProtocolNegotiation
import network.orion.core.ipc.ProtocolInfo
import network.orion.core.ipc.VoiceUtteranceRequest

class OrionBoundVoiceCoreClient(context: Context) : VoiceCoreClient {
    private val app = context.applicationContext
    private val operations = Mutex()
    @Volatile private var binding: ServiceConnection? = null
    @Volatile private var remote: IOrionVoiceCoreGateway? = null

    private var negotiatedMinor = 0
    override val protocolInfo = OrionVoiceCoreProtocol.CURRENT
    override val state get() = if (remote?.asBinder()?.isBinderAlive == true) {
        VoiceCoreConnectionState.CONNECTED
    } else VoiceCoreConnectionState.UNAVAILABLE

    override suspend fun connect(): VoiceCoreConnectionState = withContext(Dispatchers.IO) {
        operations.withLock {
            if (state == VoiceCoreConnectionState.CONNECTED) return@withLock state
            releaseBinding()
            val connected = CompletableDeferred<IBinder?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    connected.complete(service)
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    if (binding === this) remote = null
                    connected.complete(null)
                }

                override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
                override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
            }
            val intent = Intent().setClassName(app, CORE_GATEWAY_CLASS)
            try {
                if (app.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                    binding = connection
                    val candidate = withTimeoutOrNull(3_000) { connected.await() }
                        ?.let(IOrionVoiceCoreGateway.Stub::asInterface)
                    if (candidate != null) {
                        negotiatedMinor(candidate.protocolVersion)?.let { minor ->
                            negotiatedMinor = minor
                            remote = candidate
                        }
                    }
                }
            } catch (_: RemoteException) {
                remote = null
            } catch (_: SecurityException) {
                remote = null
            } finally {
                if (state != VoiceCoreConnectionState.CONNECTED) releaseBinding()
            }
            state
        }
    }

    override suspend fun getCoreReadiness(): String? = withContext(Dispatchers.IO) {
        operations.withLock {
            try {
                remote?.getCoreReadiness(protocolInfo.protocolMajor, protocolInfo.protocolMinor)
            } catch (_: RemoteException) {
                releaseBinding()
                null
            } catch (_: SecurityException) {
                releaseBinding()
                null
            }
        }
    }

    override suspend fun submitUtterance(request: VoiceUtteranceRequest): OrionVoiceAdmission =
        invoke { OrionVoiceAdmission.valueOf(it.submitUtterance(protocolInfo.protocolMajor, OrionVoiceWire.request(request))) }
            ?: OrionVoiceAdmission.CORE_UNAVAILABLE

    suspend fun archiveTranscript(request: VoiceUtteranceRequest): OrionTranscriptArchiveResult = invoke { endpoint ->
        val minor = negotiatedMinor
        if (minor < OrionVoiceCoreProtocol.TRANSCRIPT_HISTORY_MINOR) return@invoke OrionTranscriptArchiveResult.UNAVAILABLE
        val major = protocolInfo.protocolMajor
        val revision = endpoint.getTranscriptHistoryRevision(major, minor)
        if (revision == 0L) return@invoke OrionTranscriptArchiveResult.DISABLED
        if (revision < 0) return@invoke OrionTranscriptArchiveResult.UNAVAILABLE
        val result = endpoint.archiveTranscript(major, minor, revision, OrionVoiceWire.request(request))
        OrionTranscriptArchiveResult.entries.firstOrNull { it.name == result }
    } ?: OrionTranscriptArchiveResult.UNAVAILABLE

    override suspend fun status(requestId: UUID, afterSequence: Long) = invoke {
        it.getVoiceRequestStatus(protocolInfo.protocolMajor, requestId.toString(), afterSequence)?.let(OrionVoiceWire::readResponse)
            ?.takeIf { response -> response.requestId == requestId }
    }

    override suspend fun cancel(requestId: UUID): Boolean =
        invoke { it.cancelVoiceRequest(protocolInfo.protocolMajor, requestId.toString()) } == true

    override fun responses(requestId: UUID) = callbackFlow {
        val endpoint = remote
        if (endpoint == null || !endpoint.asBinder().isBinderAlive) {
            close()
            return@callbackFlow
        }
        val callback = object : IOrionVoiceCallback.Stub() {
            private var sequence = -1L
            private var terminal = false

            @Synchronized override fun onResponse(response: Bundle) {
                val decoded = OrionVoiceWire.readResponse(response) ?: return
                if (terminal || decoded.requestId != requestId || decoded.sequence <= sequence) return
                sequence = decoded.sequence
                terminal = decoded.terminalState != null
                trySend(decoded)
                if (terminal) close()
            }
        }
        val death = IBinder.DeathRecipient { close() }
        val deadline = launch {
            delay(ORION_VOICE_CALLBACK_TIMEOUT_MILLIS)
            close(TimeoutException("Core voice response timed out."))
        }
        try {
            endpoint.asBinder().linkToDeath(death, 0)
            if (!endpoint.registerVoiceCallback(protocolInfo.protocolMajor, requestId.toString(), callback)) close()
        } catch (_: RemoteException) { close() }
          catch (_: SecurityException) { close() }
        awaitClose {
            deadline.cancel()
            try { endpoint.unregisterVoiceCallback(callback) } catch (_: RemoteException) { }
            try { endpoint.asBinder().unlinkToDeath(death, 0) } catch (_: NoSuchElementException) { }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun healthCheck(): Boolean = invoke { it.healthCheck(protocolInfo.protocolMajor) } == true

    private suspend fun <T> invoke(call: (IOrionVoiceCoreGateway) -> T): T? = withContext(Dispatchers.IO) {
        operations.withLock {
            try { remote?.let(call) }
            catch (_: RemoteException) { releaseBinding(); null }
            catch (_: SecurityException) { releaseBinding(); null }
        }
    }

    override suspend fun disconnect() {
        operations.withLock { releaseBinding() }
    }

    private fun negotiatedMinor(version: IntArray?): Int? {
        if (version == null || version.size != 2 || version[0] <= 0 || version[1] < 0) return null
        val negotiated = protocolInfo.negotiateWith(ProtocolInfo(version[0], version[1]))
        return (negotiated as? IpcProtocolNegotiation.Compatible)?.protocolMinor
    }

    private fun releaseBinding() {
        remote = null
        negotiatedMinor = 0
        val previous = binding
        binding = null
        if (previous != null) app.unbindService(previous)
    }

    companion object {
        private const val CORE_GATEWAY_CLASS = "network.orion.app.voice.OrionCoreGatewayService"
    }
}
