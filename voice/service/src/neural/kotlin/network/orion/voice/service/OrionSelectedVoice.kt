package network.orion.voice.service

import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val KOKORO_ASSETS = "orion_voice/kokoro"
internal enum class OrionNeuralSpeaker(val id: Int, val sampleRate: Int, val speed: Float) {
    KOKORO(43, 24_000, .96f), // pm_alex
    SUPERTONIC(5, 44_100, 1f),
}
internal object OrionTtsNative {
    init { System.loadLibrary("orion_whisper") }
    external fun beginPrivateSynthesis(): Int
    external fun endPrivateSynthesis(saved: Int)
}

internal suspend fun speakOrionVoiceReply(context: Context, text: String, id: String): Boolean {
    val asset = when (ORION_PACKAGED_SPEAKER) {
        OrionNeuralSpeaker.KOKORO -> orionBundledVoiceAsset(text)
        OrionNeuralSpeaker.SUPERTONIC -> orionSupertonicVoiceAsset(text)
    }
    if (asset != null && playOrionVoiceAsset(context, asset)) return true
    // The optional cue must never take the recognizer's heavy-work reservation.
    if (text == ORION_PROCESSING_REPLY) return false
    // Interactive replies retain the existing readout bound. The full text is visible.
    val bounded = if (text.length <= 600) text else text.take(600).substringBeforeLast(' ', text.take(600))
    return speakOrionSelectedText(context, bounded, id)
}

internal fun openOrionSelectedVoice(context: Context): OrionSpeechOutput? = object : OrionSpeechOutput {
    private val speaker = ORION_PACKAGED_SPEAKER
    override suspend fun play(text: String, id: String, begin: () -> Boolean, interrupted: Deferred<Int>): Int {
        val spokenText = orionSpokenText(text)
        if (spokenText.isEmpty()) return Speech.NOT_INVOKED
        return playOrionSpeechParts(
            render = { submit ->
                try { prepareOrionSpeech(context, speaker, orionSpeechParts(spokenText), interrupted, submit) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                catch (_: LinkageError) { false }
            },
            interrupted = interrupted,
            play = { pcm -> playSpeech(pcm, speaker.sampleRate, begin, interrupted) },
        )
    }

    override fun close() = Unit
}

private suspend fun prepareOrionSpeech(
    context: Context, speaker: OrionNeuralSpeaker, parts: List<String>, interrupted: Deferred<Int>,
    submit: suspend (ShortArray) -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    val reservation = OrionVoiceMemoryEndpoint.acquireHeavy(context) ?: return@withContext false
    reservation.use {
        currentCoroutineContext().ensureActive()
        if (interrupted.isCompleted) return@use false
        withOrionSpeechEngine(context, speaker) { engine ->
            for (part in parts) {
                currentCoroutineContext().ensureActive()
                if (interrupted.isCompleted) return@withOrionSpeechEngine false
                val audio = duringOrionSpeechNative(context) { renderOrionSpeechPart(engine, speaker, part) }
                    ?: return@withOrionSpeechEngine false
                submit(audio)
            }
            true
        } == true
    }
}

/** Waiting for playback to consume a segment is outside the native-call watchdog. */
private inline fun <T> duringOrionSpeechNative(context: Context, work: () -> T): T {
    val watchdog = Handler(Looper.getMainLooper())
    val abort = Runnable {
        if (Application.getProcessName() == "${context.packageName}:voice_session") Process.killProcess(Process.myPid())
    }
    watchdog.postDelayed(abort, 25_000)
    try { return work() } finally { watchdog.removeCallbacks(abort) }
}

private inline fun <T> withOrionSpeechEngine(
    context: Context, speaker: OrionNeuralSpeaker, use: (OfflineTts) -> T,
): T? {
    val savedStderr = OrionTtsNative.beginPrivateSynthesis()
    if (savedStderr == -1) return null
    try {
        val engine = duringOrionSpeechNative(context) { openOrionPackagedEngine(context) }
        try { return if (engine.numSpeakers() > speaker.id) use(engine) else null }
        finally { duringOrionSpeechNative(context) { engine.release() } }
    } finally {
        OrionTtsNative.endPrivateSynthesis(savedStderr)
    }
}

internal fun openOrionKokoro(context: Context, data: String) =
    OfflineTts(context.assets, OfflineTtsConfig(model = OfflineTtsModelConfig(
        kokoro = OfflineTtsKokoroModelConfig(
            model = "$KOKORO_ASSETS/model.int8.onnx", voices = "$KOKORO_ASSETS/voices.bin",
            tokens = "$KOKORO_ASSETS/tokens.txt", dataDir = data, lang = "pt-br",
        ), numThreads = 2,
    ), silenceScale = .9f))

// Reflection keeps the synthetic qualification harness out of the public voice API.
@Suppress("unused")
private fun renderOrionPackagedSpeech(context: Context, text: String): ShortArray? {
    val speaker = ORION_PACKAGED_SPEAKER
    return withOrionSpeechEngine(context, speaker) { renderOrionSpeechPart(it, speaker, text) }
}

@Suppress("unused", "UNUSED_PARAMETER")
private fun orionPackagedSampleRate(context: Context) = ORION_PACKAGED_SPEAKER.sampleRate

private fun renderOrionSpeechPart(engine: OfflineTts, speaker: OrionNeuralSpeaker, text: String): ShortArray? {
    val audio = generateOrionPortugueseSpeech(engine, speaker, text) ?: return null
    val samples = audio.samples
    try {
        if (audio.sampleRate != speaker.sampleRate || !validSpeech(samples, speaker.sampleRate)) return null
        return ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt().toShort() }
    } finally { samples.fill(0f) }
}

private fun validSpeech(samples: FloatArray, sampleRate: Int): Boolean {
    if (samples.size !in 1..sampleRate * 45) return false
    var peak = 0f
    var clipped = 0
    for (sample in samples) {
        if (!sample.isFinite()) return false
        val magnitude = abs(sample)
        peak = maxOf(peak, magnitude)
        if (magnitude >= 0.99f) clipped++
    }
    return peak > 0.02f && clipped < samples.size / 20
}

private suspend fun playSpeech(pcm: ShortArray, sampleRate: Int, begin: () -> Boolean, interrupted: Deferred<Int>): Int = withContext(Dispatchers.IO) {
    val player = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
    try {
        if (player.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING) != pcm.size) return@withContext Speech.NOT_INVOKED
        if (!begin() || interrupted.isCompleted) return@withContext Speech.NOT_INVOKED
        player.play()
        withTimeoutOrNull(pcm.size * 1_000L / sampleRate + 2_000) {
            while (player.playbackHeadPosition < pcm.size) {
                if (interrupted.isCompleted) return@withTimeoutOrNull Speech.UNKNOWN
                delay(25)
            }
            Speech.SPOKEN
        } ?: Speech.UNKNOWN
    } finally { player.release() }
}
