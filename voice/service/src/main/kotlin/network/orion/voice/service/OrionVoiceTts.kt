package network.orion.voice.service

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech

internal data class OrionTtsVoice(val name: String, val locale: Locale, val quality: Int, val availableOffline: Boolean)

internal fun orionPortugueseVoice(voices: List<OrionTtsVoice>, preferred: String?): String? =
    voices.filter { it.availableOffline && it.locale.language == "pt" }.sortedWith(
        compareByDescending<OrionTtsVoice> { it.locale.country == "BR" }
            .thenByDescending { it.name == preferred }
            .thenByDescending { it.quality }
            .thenBy { it.name },
    ).firstOrNull()?.name

internal suspend fun openOrionPlatformVoice(context: Context, noOfflineVoice: () -> Unit = {}): OrionSpeechOutput? {
    val opening = TimeSource.Monotonic.markNow()
    val installed = context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        .map { it.serviceInfo.packageName }.distinct().sorted()
    var preferredEngine: String? = null
    for (engine in listOf<String?>(null) + installed) {
        if (engine != null && engine == preferredEngine) continue
        val initialized = CompletableDeferred<Int>()
        val tts = TextToSpeech(context, { initialized.complete(it) }, engine)
        var ready = false
        try {
            // A transient failure must not switch identities halfway through a conversation.
            val remaining = 10_000L - opening.elapsedNow().inWholeMilliseconds
            val status = withTimeoutOrNull(remaining) { initialized.await() }
            if (status != TextToSpeech.SUCCESS) {
                if (status == TextToSpeech.ERROR && installed.isEmpty()) noOfflineVoice()
                return null
            }
            if (engine == null) preferredEngine = tts.defaultEngine
            val voices = tts.voices ?: return null
            val selected = orionPortugueseVoice(voices.map {
                OrionTtsVoice(it.name, it.locale, it.quality, !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty())
            }, tts.defaultVoice?.name) ?: continue
            if (tts.setVoice(voices.first { it.name == selected }) != TextToSpeech.SUCCESS) return null
            val speech = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            if (tts.setAudioAttributes(speech) != TextToSpeech.SUCCESS) return null
            ready = true
            return OrionPlatformSpeech(tts)
        } finally {
            if (!ready) tts.shutdown()
        }
    }
    noOfflineVoice()
    return null
}

private class OrionPlatformSpeech(private val tts: TextToSpeech) : OrionSpeechOutput {
    override suspend fun play(text: String, id: String, begin: () -> Boolean, interrupted: Deferred<Int>): Int {
        val done = CompletableDeferred<Int>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(Speech.SPOKEN) }
            @Deprecated("Required by Android's progress listener.")
            override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(Speech.UNKNOWN) }
            override fun onStop(utteranceId: String?, wasInterrupted: Boolean) {
                if (utteranceId == id) done.complete(Speech.UNKNOWN)
            }
        })
        if (!begin()) return Speech.NOT_INVOKED
        if (tts.speak(orionSpokenText(text), TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) return Speech.UNKNOWN
        return select {
            interrupted.onAwait { it }
            done.onAwait { it }
        }
    }

    override fun close() {
        try { tts.stop() } finally { tts.shutdown() }
    }
}

internal suspend fun speakOrionSelectedText(context: Context, text: String, id: String): Boolean =
    withTimeoutOrNull(Speech.PLAYBACK_TIMEOUT_MS) {
        openOrionSelectedVoice(context)?.use { it.play(text, id, { true }, CompletableDeferred()) } == Speech.SPOKEN
    } ?: false
