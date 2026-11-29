package network.orion.voice.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import network.orion.voice.ipc.IOrionReminderSpeechTicket
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech
import network.orion.voice.ipc.OrionVoiceWire

/** A one-shot playback session. Only MAIN can release text for the claimed action. */
class OrionReminderSpeechService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var playing = false
    private var lastStart = 0

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val id = intent?.getStringExtra(Speech.ID_KEY)
        val ticket = IOrionReminderSpeechTicket.Stub.asInterface(intent?.extras?.getBinder(Speech.TICKET_KEY))
        val admitted = try {
            enterForeground() && intent != null && Speech.compatible(
                intent.getIntExtra(Speech.MAJOR_KEY, -1), intent.getIntExtra(Speech.MINOR_KEY, -1)) &&
                id != null && OrionVoiceWire.requestId(id) != null && ticket != null
        } catch (_: RuntimeException) { false }
        if (!admitted || playing || id == null || ticket == null) {
            if (id != null && ticket != null) finish(ticket, id, Speech.NOT_INVOKED)
            if (!playing) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        playing = true
        scope.launch {
            try {
                val result = try { withContext(Dispatchers.IO) { play(ticket, id) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: RuntimeException) { Speech.UNKNOWN }
                finish(ticket, id, result)
            } finally {
                playing = false
                stopSelfResult(lastStart)
            }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean {
        val manager = notifications ?: return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Leitura de lembretes", NotificationManager.IMPORTANCE_LOW)
            .apply { setSound(null, null) })
        val status = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("O.R.I.O.N. · aviso falado")
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOnlyAlertOnce(true)
            .build()
        startForeground(NOTIFICATION, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun finish(ticket: IOrionReminderSpeechTicket, id: String, outcome: Int) {
        try { ticket.finish(Speech.MAJOR, Speech.MINOR, id, outcome) } catch (_: RemoteException) { }
    }

    private fun audible(audio: AudioManager) =
        audio.ringerMode == AudioManager.RINGER_MODE_NORMAL && audio.mode == AudioManager.MODE_NORMAL &&
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 &&
            notifications?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL

    private suspend fun play(ticket: IOrionReminderSpeechTicket, id: String): Int {
        val audio = getSystemService(AudioManager::class.java) ?: return Speech.NOT_INVOKED
        if (!audible(audio) || OrionAmbientAudioPriority.interactive.value) return Speech.NOT_INVOKED
        val initialized = CompletableDeferred<Int>()
        val tts = try { TextToSpeech(this) { initialized.complete(it) } }
            catch (_: RuntimeException) { return Speech.NOT_INVOKED }
        val done = CompletableDeferred<Int>()
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ if (it < 0) done.complete(Speech.UNKNOWN) }, Handler(Looper.getMainLooper())).build()
        var focused = false
        var invoked = false
        var reservation: OrionAmbientAudioPriority.ReminderReservation? = null
        try {
            if (withTimeoutOrNull(ENGINE_INIT_TIMEOUT_MS) { initialized.await() } != TextToSpeech.SUCCESS ||
                !tts.selectOrionOfflinePortugueseVoice() || tts.setAudioAttributes(attributes) != TextToSpeech.SUCCESS) {
                return Speech.NOT_INVOKED
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (id == utteranceId) done.complete(Speech.SPOKEN) }
                @Deprecated("Required by the platform.")
                override fun onError(utteranceId: String?) { if (id == utteranceId) done.complete(Speech.UNKNOWN) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (id == utteranceId) done.complete(Speech.UNKNOWN)
                }
            })
            return withTimeoutOrNull(Speech.PLAYBACK_TIMEOUT_MS) {
                reservation = OrionAmbientAudioPriority.tryReserveReminder { done.complete(Speech.UNKNOWN) }
                    ?: return@withTimeoutOrNull Speech.NOT_INVOKED
                OrionAmbientAudioPriority.awaitAmbientRelease()
                if (done.isCompleted) return@withTimeoutOrNull Speech.NOT_INVOKED
                focused = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!focused || !audible(audio) || done.isCompleted) return@withTimeoutOrNull Speech.NOT_INVOKED
                val text = ticket.takeText(Speech.MAJOR, Speech.MINOR, id) ?: return@withTimeoutOrNull Speech.NOT_INVOKED
                if (text.isBlank() || text.length > Speech.MAX_TEXT || done.isCompleted || !audible(audio))
                    return@withTimeoutOrNull Speech.NOT_INVOKED
                invoked = true
                if (tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), id) != TextToSpeech.SUCCESS)
                    return@withTimeoutOrNull Speech.UNKNOWN
                done.await()
            } ?: if (invoked) Speech.UNKNOWN else Speech.NOT_INVOKED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return if (invoked) Speech.UNKNOWN else Speech.NOT_INVOKED
        } finally {
            try {
                tts.stop()
                tts.shutdown()
                if (focused) audio.abandonAudioFocusRequest(focus)
            } finally { reservation?.close() }
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private companion object {
        const val ENGINE_INIT_TIMEOUT_MS = 10_000L
        const val CHANNEL = "orion_reminder_speech"
        const val NOTIFICATION = 0x4f5221
    }
}
