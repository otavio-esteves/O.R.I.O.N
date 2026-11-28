package network.orion.voice.service

import android.app.Service
import android.content.*
import android.os.Binder
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import network.orion.voice.ipc.*
import network.orion.core.ipc.OrionIpcProtocol

internal fun requireVoiceAppCaller() {
    if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Invalid voice caller.")
}

enum class OrionVoiceSessionState(val terminal: Boolean = false) {
    CONNECTING, LISTENING, TRANSCRIBING, WAITING_FOR_CORE, SPEAKING,
    SUCCEEDED(true), CANCELLED(true), NO_SPEECH(true), MODEL_UNAVAILABLE(true), RESOURCE_BUSY(true),
    MICROPHONE_UNAVAILABLE(true), CORE_UNAVAILABLE(true), FAILED(true),
}

/** Only forwards the user's bounded foreground session to the heavyweight process. */
class OrionVoiceControlService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var active: Forwarding? = null

    private inner class Forwarding(val id: String, val owner: IOrionPushToTalkCallback) : ServiceConnection {
        var remote: IOrionPushToTalk? = null
        var bound = false
        var finishRequested = false
        private val intensityGate = OrionVoiceIntensityGate(id)
        private var observer: IOrionVoiceIntensity? = null
        private var levelRelay: IOrionVoiceIntensity? = null
        private fun newRelay() = object : IOrionVoiceIntensity.Stub() {
            override fun onIntensity(extensionVersion: Int, sessionId: String, level: Int) {
                requireVoiceAppCaller()
                handler.post {
                    if (active !== this@Forwarding || levelRelay !== this || finishRequested || !intensityGate.accepts(extensionVersion, sessionId, level)) return@post
                    try { observer?.onIntensity(extensionVersion, id, level) }
                    catch (_: RemoteException) { observer = null }
                    catch (_: RuntimeException) { observer = null }
                }
            }
        }

        fun observeIntensity(caller: IOrionPushToTalkCallback, next: IOrionVoiceIntensity?) {
            if (caller.asBinder() != owner.asBinder() || finishRequested) return
            if (next?.asBinder() == observer?.asBinder()) return
            observer = next
            levelRelay = if (next == null) null else newRelay()
            remote?.let { OrionVoiceIntensity.setObserver(it, id, relay, levelRelay) }
        }

        private val relay = object : IOrionPushToTalkCallback.Stub() {
            override fun onState(sessionId: String, state: String, text: String?, requiresConfirmation: Boolean) {
                handler.post {
                    if (active !== this@Forwarding || sessionId != id) return@post
                    val decoded = OrionVoiceSessionState.entries.firstOrNull { it.name == state } ?: return@post
                    intensityGate.listening(decoded == OrionVoiceSessionState.LISTENING && !finishRequested)
                    if (decoded.terminal) release()
                    report(decoded, text, requiresConfirmation)
                }
            }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (active !== this) return
            val connected = IOrionPushToTalk.Stub.asInterface(service)
            remote = connected
            try {
                connected.begin(OrionIpcProtocol.CURRENT.protocolMajor, id, relay)
                if (observer != null && !finishRequested) OrionVoiceIntensity.setObserver(connected, id, relay, levelRelay)
                if (finishRequested) connected.finishCapture(OrionIpcProtocol.CURRENT.protocolMajor, id)
            } catch (_: RemoteException) { fail() }
        }

        override fun onServiceDisconnected(name: ComponentName) = fail()
        override fun onBindingDied(name: ComponentName) = fail()
        override fun onNullBinding(name: ComponentName) = fail()

        fun report(state: OrionVoiceSessionState, text: String? = null, confirmation: Boolean = false) {
            try { owner.onState(id, state.name, text, confirmation) } catch (_: RemoteException) { release() }
        }

        fun fail() {
            if (active !== this) return
            report(OrionVoiceSessionState.FAILED)
            release()
        }

        fun release() {
            if (active !== this) return
            active = null
            intensityGate.listening(false)
            observer = null
            levelRelay = null
            try { remote?.cancel(OrionIpcProtocol.CURRENT.protocolMajor, id) } catch (_: RemoteException) { }
            if (bound) unbindService(this)
        }
    }

    private val endpoint = object : IOrionPushToTalk.Stub() {
        override fun begin(protocolMajor: Int, sessionId: String, callback: IOrionPushToTalkCallback) {
            requireVoiceAppCaller()
            if (protocolMajor != OrionIpcProtocol.CURRENT.protocolMajor) return
            if (OrionVoiceWire.requestId(sessionId) == null) return
            handler.post {
                active?.release()
                val session = Forwarding(sessionId, callback)
                active = session
                session.report(OrionVoiceSessionState.CONNECTING)
                if (active !== session) return@post
                session.bound = try {
                    bindService(Intent(this@OrionVoiceControlService, OrionVoiceSessionService::class.java), session, BIND_AUTO_CREATE)
                } catch (_: SecurityException) { false }
                if (!session.bound) session.fail()
                else handler.postDelayed({ if (active === session && session.remote == null) session.fail() }, 3_000)
            }
        }

        override fun observeIntensity(protocolMajor: Int, extensionVersion: Int, sessionId: String,
            owner: IOrionPushToTalkCallback, observer: IOrionVoiceIntensity?): Boolean {
            requireVoiceAppCaller()
            if (!OrionVoiceIntensity.supports(protocolMajor, extensionVersion, sessionId)) return false
            handler.post { active?.takeIf { it.id == sessionId }?.observeIntensity(owner, observer) }
            return true
        }

        override fun finishCapture(protocolMajor: Int, sessionId: String) {
            requireVoiceAppCaller()
            if (protocolMajor != OrionIpcProtocol.CURRENT.protocolMajor) return
            handler.post {
                val session = active?.takeIf { it.id == sessionId } ?: return@post
                session.finishRequested = true
                try { session.remote?.finishCapture(protocolMajor, sessionId) } catch (_: RemoteException) { session.fail() }
            }
        }

        override fun cancel(protocolMajor: Int, sessionId: String) {
            requireVoiceAppCaller()
            if (protocolMajor != OrionIpcProtocol.CURRENT.protocolMajor) return
            handler.post { active?.takeIf { it.id == sessionId }?.release() }
        }
    }

    override fun onBind(intent: Intent) = endpoint
    override fun onUnbind(intent: Intent): Boolean {
        active?.release()
        return false
    }
    override fun onDestroy() {
        active?.release()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
