package network.orion.app.voice

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.math.abs
import kotlin.time.TimeSource
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import network.orion.app.MainActivity
import network.orion.app.reminderdelivery.AndroidOrionReminderSpeaker
import network.orion.skills.notifications.NotificationPostResult
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class OrionPackagedVoiceTest {
    @Test fun voiceSessionRespectsTheCurrentAudioSettingsForFreeText() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orionPackagedVoiceSession") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use {
            // This synthetic transport ticket plays once without writing a reminder or scheduling an alarm.
            val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
            val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
            val shouldPlay = audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                audio.mode == AudioManager.MODE_NORMAL && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 &&
                notifications.areNotificationsEnabled() &&
                notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL &&
                notifications.getNotificationChannel("orion_reminder_speech")?.importance != NotificationManager.IMPORTANCE_NONE
            val speaker = AndroidOrionReminderSpeaker(context)
            val result = speaker.speak(UUID.randomUUID(), "O teste de voz terminou.") { true }
            assertEquals(if (shouldPlay) NotificationPostResult.POSTED else NotificationPostResult.NOT_INVOKED, result)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("syntheticServicePlayback", result.name)
            })
        }
    }

    @Test fun packagedVoiceRendersArbitraryPortugueseWithoutNativeCallback() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("orionPackagedVoice") == "true")
        // Exercise the installed renderer with synthetic text. Reflection keeps it internal to the voice module.
        val synthesis = Class.forName("network.orion.voice.service.OrionSelectedVoiceKt")
        val renderer = synthesis.getDeclaredMethod(
            "renderOrionPackagedSpeech", Context::class.java, String::class.java,
        ).apply { isAccessible = true }
        val context = instrumentation.targetContext
        val sampleRate = synthesis.getDeclaredMethod("orionPackagedSampleRate", Context::class.java)
            .apply { isAccessible = true }.invoke(null, context) as Int
        val expectedRate = InstrumentationRegistry.getArguments().getString("orionExpectedSampleRate")
            ?.toInt() ?: 24_000
        assertEquals(expectedRate, sampleRate)
        val cue = synthesis.getDeclaredMethod("speakOrionVoiceReply", Context::class.java, String::class.java,
            String::class.java, Continuation::class.java)
        val cuePlayed = suspendCoroutineUninterceptedOrReturn<Boolean> { continuation ->
            cue.invoke(null, context, "Só um instante.", "orion_voice_sample", continuation)
        }
        assertTrue("Processing cue played", cuePlayed)
        val formatter = Class.forName("network.orion.voice.service.OrionSpokenTextKt")
            .getDeclaredMethod("orionSpokenText", String::class.java)
        val phrase = formatter.invoke(null, "Olá! Sua reunião é amanhã às 10h30. Quer um aviso às 9h30?") as String
        assertTrue(phrase.contains("às dez e meia") && phrase.endsWith("às nove e meia?"))
        val renderStarted = TimeSource.Monotonic.markNow()
        val samples = checkNotNull(renderer.invoke(null, context, phrase) as? ShortArray)
        instrumentation.sendStatus(0, Bundle().apply {
            putLong("syntheticRenderMs", renderStarted.elapsedNow().inWholeMilliseconds)
            putLong("syntheticSpeechMs", samples.size * 1_000L / sampleRate)
            putInt("syntheticSampleRate", sampleRate)
        })
        try {
            assertTrue(samples.size in sampleRate..(20 * sampleRate))
            assertTrue(samples.any { abs(it.toInt()) > 655 })
            val playback = synthesis.getDeclaredMethod("playSpeech", ShortArray::class.java, Int::class.javaPrimitiveType, Function0::class.java,
                Deferred::class.java, Continuation::class.java).apply { isAccessible = true }
            val complete = suspendCoroutineUninterceptedOrReturn<Int> { continuation ->
                playback.invoke(null, samples, sampleRate, { true }, CompletableDeferred<Int>(), continuation)
            }
            assertEquals("Synthesized answer played to completion", Speech.SPOKEN, complete)
            if (InstrumentationRegistry.getArguments().getString("orionExportSyntheticVoice") == "true") {
                writeSyntheticVoiceWave(File(context.filesDir, "orion_voice_synthetic_sample.wav"), samples, sampleRate)
            }
        } finally { samples.fill(0) }
    }

    private fun writeSyntheticVoiceWave(target: File, samples: ShortArray, sampleRate: Int) {
        val size = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(sampleRate).putInt(2 * sampleRate).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(size)
        }
        val data = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        data.asShortBuffer().put(samples)
        target.outputStream().use { it.write(header.array()); it.write(data.array()) }
    }

    @Test fun packagedWhisperPreservesNameInPortugueseGreeting() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orionPackagedSpeech") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = File(context.noBackupFilesDir, "orion_voice_small_q5_1.bin")
        val pcm = File(context.filesDir, "orion_voice_greeting_fixture.pcm").readBytes()
        require(model.length() == 190_085_487L && pcm.size in 2..256_000 && pcm.size % 2 == 0)
        val samples = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        pcm.fill(0)
        val vad = Class.forName("network.orion.voice.service.OrionVoiceActivityDetection")
        val speech = try {
            checkNotNull(vad.getMethod("speech", ShortArray::class.java, Int::class.javaPrimitiveType)
                .invoke(vad.getField("INSTANCE").get(null), samples, samples.size) as? ShortArray)
        } finally { samples.fill(0) }
        val decoder = Class.forName("network.orion.voice.service.OrionWhisper")
        val decoded = try {
            checkNotNull(decoder.getMethod("transcribe", Long::class.javaPrimitiveType, String::class.java, ShortArray::class.java)
                .invoke(decoder.getField("INSTANCE").get(null), 1L, model.absolutePath, speech) as? ByteArray)
        } finally { speech.fill(0) }
        val text = try { decoded.decodeToString().lowercase() } finally { decoded.fill(0) }
        assertTrue("Expected the greeting and app name in the synthetic Portuguese fixture.",
            "boa noite" in text && "orion" in text && "por aí" in text)
    }
}
