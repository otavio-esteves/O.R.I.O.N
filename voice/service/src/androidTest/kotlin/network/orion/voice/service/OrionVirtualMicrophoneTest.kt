package network.orion.voice.service

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionVirtualMicrophoneTest {
    /** The dedicated emulator receives the synthetic Bruno clip from a private virtual microphone. */
    @Test fun recognizesPortugueseThroughAudioRecord() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "virtual_microphone_bruno")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val intent = Intent().setClassName(context, "androidx.test.core.app.InstrumentationActivityInvoker\$EmptyActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            instrumentation.waitForIdleSync()
            var shortTurn = false
            var peakLevel = 0
            val meter = OrionVisualVoiceMeter { level -> peakLevel = maxOf(peakLevel, level) }
            val pcm = runBlocking {
                OrionVoiceRecorder(context).capture(finished = { false }, requireAuthority = {},
                    maxSamples = OrionVoiceActivityDetection.maxInteractiveSamples, visualMeter = { meter },
                    onRecognitionProfile = { shortTurn = it }) {
                    instrumentation.sendStatus(0, Bundle().apply { putBoolean("orion_mic_ready", true) })
                }
            }
            checkNotNull(pcm) { "No complete utterance from the virtual microphone (peak meter level $peakLevel)" }
            try {
                instrumentation.sendStatus(0, Bundle().apply { putInt("orion_captured_samples", pcm.size) })
                check(OrionParakeet.hasHeadroom(context))
                val model = checkNotNull(OrionParakeet.verified(context))
                checkNotNull(OrionParakeet.open(model, shortTurn = shortTurn)).use { reader ->
                    val words = Regex("""[\p{L}]+""").findAll(reader.transcribe(pcm).orEmpty().lowercase())
                        .map { it.value }.toList()
                    assertEquals(listOf("está", "por", "aí", "bruno"), words)
                }
            } finally { pcm.fill(0) }
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
