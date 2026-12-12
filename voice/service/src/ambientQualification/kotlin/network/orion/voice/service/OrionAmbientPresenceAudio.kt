package network.orion.voice.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun playOrionAmbientPresence(context: Context): Boolean = coroutineScope {
    val manager = context.getSystemService(AudioManager::class.java) ?: return@coroutineScope false
    val playback = async(start = CoroutineStart.LAZY) {
        speakOrionVoiceReply(context, ORION_AMBIENT_PRESENCE_REPLY, java.util.UUID.randomUUID().toString())
    }
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ if (it < 0) playback.cancel() }, Handler(Looper.getMainLooper()))
        .build()
    try {
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return@coroutineScope false
        try {
            playback.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            false
        } finally {
            manager.abandonAudioFocusRequest(focus)
        }
    } finally {
        playback.cancel()
    }
}
