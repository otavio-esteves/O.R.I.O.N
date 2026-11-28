package network.orion.voice.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.RemoteException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import network.orion.core.ipc.OrionIpcProtocol
import network.orion.voice.ipc.IOrionPushToTalk
import network.orion.voice.ipc.IOrionPushToTalkCallback
import network.orion.voice.ipc.IOrionVoiceIntensity
import network.orion.voice.ipc.OrionVoiceIntensity
import network.orion.voice.ipc.OrionVoiceWire

/** App-owned Binder adapter for the foreground capture in :voice_session. */
class OrionVoiceSessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var active: Session? = null
    private val endpoint = object : IOrionPushToTalk.Stub() {
        override fun begin(protocolMajor: Int, sessionId: String, callback: IOrionPushToTalkCallback) {
            requireVoiceAppCaller()
            if (protocolMajor != OrionIpcProtocol.CURRENT.protocolMajor) return
            val id = OrionVoiceWire.requestId(sessionId) ?: return
            scope.launch {
                if (active != null) {
                    try { callback.onState(sessionId, OrionVoiceSessionState.FAILED.name, null, false) }
                    catch (_: RemoteException) { }
                    return@launch
                }
                val session = Session(id, callback)
                try { callback.asBinder().linkToDeath(session, 0) }
                catch (_: RemoteException) { return@launch }
                active = session
                session.capture.start(session::complete)
            }
        }

        override fun observeIntensity(protocolMajor: Int, extensionVersion: Int, sessionId: String,
            owner: IOrionPushToTalkCallback, observer: IOrionVoiceIntensity?): Boolean {
            requireVoiceAppCaller()
            if (!OrionVoiceIntensity.supports(protocolMajor, extensionVersion, sessionId)) return false
            scope.launch { active?.takeIf { it.id.toString() == sessionId }?.observeIntensity(owner, observer) }
            return true
        }

        override fun finishCapture(protocolMajor: Int, sessionId: String) {
            requireVoiceAppCaller()
            if (protocolMajor != OrionIpcProtocol.CURRENT.protocolMajor) return
            scope.launch { active?.takeIf { it.id.toString() == sessionId }?.finishCapture() }
        }

        override fun cancel(protocolMajor: Int, sessionId: String) {
            requireVoiceAppCaller()
            if (protocolMajor != OrionIpcProtocol.CURRENT.protocolMajor) return
            scope.launch { active?.takeIf { it.id.toString() == sessionId }?.cancel() }
        }
    }

    private class Terminal(val state: OrionVoiceSessionState, val text: String?, val confirmation: Boolean)

    private inner class Session(val id: UUID, private val callback: IOrionPushToTalkCallback) : IBinder.DeathRecipient {
        private var terminal: Terminal? = null
        @Volatile private var meter: OrionVisualVoiceMeter? = null
        private var updates: Job? = null
        private var visualClosed = false
        private var listening = false
        val capture = OrionVoiceCapture(this@OrionVoiceSessionService, scope, id, { true }, { meter }, ::report)

        fun observeIntensity(owner: IOrionPushToTalkCallback, observer: IOrionVoiceIntensity?) {
            if (visualClosed || callback.asBinder() != owner.asBinder()) return
            if (observer == null) { detachObserver(); return }
            if (updates != null) return
            val levels = Channel<Int>(Channel.CONFLATED)
            val subscribedMeter = OrionVisualVoiceMeter { levels.trySend(it) }
            meter = subscribedMeter
            updates = scope.launch {
                try {
                    for (level in levels) {
                        if (active === this@Session && listening) {
                            observer.onIntensity(OrionVoiceIntensity.VERSION, id.toString(), level)
                            delay(OrionVoiceIntensity.MIN_INTERVAL_MS)
                        }
                    }
                } catch (_: RemoteException) { /* Presentation can disappear while capture continues. */ }
                catch (_: RuntimeException) { /* A failed observer has no authority over capture. */ }
                finally {
                    if (meter === subscribedMeter) meter = null
                    levels.cancel()
                }
            }
        }

        private fun detachObserver() {
            meter = null
            updates?.cancel()
            updates = null
        }

        private fun closeVisual() {
            visualClosed = true
            listening = false
            detachObserver()
        }

        fun finishCapture() { closeVisual(); capture.finishCapture() }
        fun cancel() { closeVisual(); capture.cancel() }

        private fun report(state: OrionVoiceSessionState, text: String?, confirmation: Boolean) {
            if (state == OrionVoiceSessionState.LISTENING) listening = !visualClosed else closeVisual()
            if (state.terminal) {
                terminal = Terminal(state, text, confirmation)
                return
            }
            forward(state, text, confirmation)
        }

        private fun forward(state: OrionVoiceSessionState, text: String?, confirmation: Boolean) {
            try { callback.onState(id.toString(), state.name, text, confirmation) }
            catch (_: RemoteException) { cancel() }
        }

        override fun binderDied() {
            scope.launch { cancel() }
        }

        fun complete() {
            try { callback.asBinder().unlinkToDeath(this, 0) } catch (_: NoSuchElementException) { }
            if (active !== this) return
            closeVisual()
            active = null
            // A completed capture has released the recorder, decoder and Core binding.
            terminal?.let { forward(it.state, it.text, it.confirmation) }
        }
    }

    override fun onBind(intent: Intent) = endpoint

    override fun onUnbind(intent: Intent): Boolean {
        active?.cancel()
        return false
    }

    override fun onDestroy() {
        active?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
