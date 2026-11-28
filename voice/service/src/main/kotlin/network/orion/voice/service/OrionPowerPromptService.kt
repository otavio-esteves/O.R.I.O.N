package network.orion.voice.service

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import network.orion.voice.ipc.*
import java.util.UUID

/** Fixed, local foreground dialogue. The only output is an enumerated choice for the same prompt. */
class OrionPowerPromptService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var active: Prompt? = null

    private inner class Prompt(val id: String, val callback: IOrionPowerAnswer) : IBinder.DeathRecipient {
        val listens = Channel<Unit>(Channel.CONFLATED)
        var job: Job? = null
        var capture: OrionVoiceCapture? = null
        override fun binderDied() { scope.launch { stop() } }
        fun stop() {
            if (active === this) active = null
            capture?.cancel()
            job?.cancel()
        }

        fun begin(battery: Int, heat: Int, saver: Int, listenInitially: Boolean) {
            if (listenInitially) listens.trySend(Unit)
            job = scope.launch {
                try {
                    OrionAmbientAudioPriority.beginInteractive().use {
                        for (clip in OrionPowerNotice.clips(battery, heat, saver)) {
                            if (!playOrionVoiceAsset(this@OrionPowerPromptService, "orion_voice/pt_br/$clip.mp3")) {
                                speakOrionPlatformVoiceReply(this@OrionPowerPromptService, OrionPowerNotice.message(battery, heat, saver), id)
                                break
                            }
                        }
                        callback.answer(OrionPowerNotice.VERSION, id, OrionPowerNotice.READY)
                        for (ignored in listens) {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                callback.answer(OrionPowerNotice.VERSION, id, OrionPowerNotice.UNRECOGNIZED)
                                continue
                            }
                            val recorder = OrionVoiceCapture(this@OrionPowerPromptService, this, UUID.fromString(id),
                                { active === this@Prompt }, observe = { state, _, _ ->
                                    if (state == OrionVoiceSessionState.LISTENING)
                                        callback.answer(OrionPowerNotice.VERSION, id, OrionPowerNotice.LISTENING)
                                })
                            capture = recorder
                            val choice = withTimeoutOrNull(30_000) { recorder.recognizePowerAnswer() } ?: OrionPowerNotice.UNRECOGNIZED
                            capture = null
                            callback.answer(OrionPowerNotice.VERSION, id, choice)
                            if (choice == OrionPowerNotice.ACCEPT || choice == OrionPowerNotice.DECLINE) break
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failed() }
                catch (_: LinkageError) { failed() }
                finally {
                    try { callback.answer(OrionPowerNotice.VERSION, id, OrionPowerNotice.CLOSED) } catch (_: RemoteException) { }
                    try { callback.asBinder().unlinkToDeath(this@Prompt, 0) } catch (_: NoSuchElementException) { }
                    listens.close()
                    if (active === this@Prompt) active = null
                }
            }
        }

        private fun failed() {
            try { callback.answer(OrionPowerNotice.VERSION, id, OrionPowerNotice.UNRECOGNIZED) }
            catch (_: RemoteException) { }
        }
    }

    private val binder = object : IOrionPowerPrompt.Stub() {
        override fun present(version: Int, promptId: String, battery: Int, thermal: Int, saver: Int, listen: Boolean, callback: IOrionPowerAnswer) {
            requireVoiceAppCaller()
            if (version != OrionPowerNotice.VERSION || OrionVoiceWire.requestId(promptId) == null || !OrionPowerNotice.valid(battery, thermal, saver)) return
            scope.launch {
                if (active != null) return@launch
                val prompt = Prompt(promptId, callback)
                try { callback.asBinder().linkToDeath(prompt, 0) } catch (_: RemoteException) { return@launch }
                active = prompt
                prompt.begin(battery, thermal, saver, listen)
            }
        }

        override fun listen(version: Int, promptId: String) {
            requireVoiceAppCaller()
            if (version == OrionPowerNotice.VERSION) scope.launch { active?.takeIf { it.id == promptId }?.listens?.trySend(Unit) }
        }

        override fun close(version: Int, promptId: String) {
            requireVoiceAppCaller()
            if (version == OrionPowerNotice.VERSION) scope.launch { active?.takeIf { it.id == promptId }?.stop() }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder
    override fun onUnbind(intent: Intent): Boolean { active?.stop(); return false }
    override fun onDestroy() { active?.stop(); scope.cancel(); super.onDestroy() }
}
