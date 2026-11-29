package network.orion.voice.service

import android.os.Bundle
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.Locale
import kotlin.time.TimeSource
import network.orion.voice.ipc.OrionPowerNotice
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in paired measurement with a bounded corpus of public, 16 kHz Brazilian Portuguese speech. */
@RunWith(AndroidJUnit4::class)
class OrionInteractiveTranscriptionTest {
    @Test fun comparesInteractiveCaptureOnTheSameUtterances() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val options = InstrumentationRegistry.getArguments()
        assumeTrue(options.getString("orion_voice_fixture") == "endpoint_pt")
        val context = instrumentation.targetContext
        val root = File(context.filesDir, "orion_public_stt")
        val engine = options.getString("orion_engine") ?: "parakeet"
        require(engine in listOf("parakeet", "whisper"))
        val power = context.getSystemService(PowerManager::class.java)
        fun headroom() {
            // Foreground recognition remains available at MODERATE; keep this software comparison
            // paced on a warm device and stop heavy work at the platform's SEVERE level.
            check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE) { "Thermal pause" }
            check(OrionParakeet.hasHeadroom(context)) { "Insufficient memory" }
        }
        headroom()
        val whisper = if (engine == "whisper") checkNotNull(OrionVoiceModel.verified(context)) else null
        val paths = options.getString("orion_paths")?.toInt() ?: 1
        val recognizer = if (engine == "parakeet")
            checkNotNull(OrionParakeet.open(checkNotNull(OrionParakeet.verified(context)), paths)) else null
        val manifest = if (options.getString("orion_holdout") == "true") "holdout.tsv" else "index.tsv"
        var sequence = 1L
        fun decode(pcm: ShortArray?, tuned: Boolean): String {
            if (pcm == null) return ""
            if (recognizer != null) return recognizer.transcribe(pcm).orEmpty()
            val bytes = OrionWhisper.transcribe(sequence++, checkNotNull(whisper).absolutePath, pcm, tuned) ?: return ""
            try { return bytes.decodeToString() } finally { bytes.fill(0) }
        }
        try {
            checkNotNull(OrionSileroVad.open(context)).use { vad ->
                for (line in File(root, manifest).readLines()) {
                    val (key, end, reference) = line.split('\t')
                    check(key.matches(Regex("[0-9]{1,2}-(limpo|ruido)")))
                    headroom()
                    val file = File(root, "$key.pcm")
                    require(file.length() in 2L..2L * OrionVoiceActivityDetection.maxInteractiveSamples)
                    val input = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val pcm = ShortArray(input.remaining()).also(input::get)
                    val original = OrionVoiceActivityDetection.speech(pcm, pcm.size)
                    val endpoint = OrionSpeechEndpoint(vad::confidence)
                    vad.reset()
                    var stopped = 0
                    for (count in OrionSileroVad.frameSamples..pcm.size step OrionSileroVad.frameSamples) {
                        if (endpoint.observe(pcm, count)) { stopped = count; break }
                    }
                    val candidate = endpoint.utterance(pcm, if (stopped > 0) stopped else pcm.size)
                    try {
                        val words = tokens(reference)
                        val before = TimeSource.Monotonic.markNow()
                        val previous = tokens(decode(original, false))
                        val originalMs = before.elapsedNow().inWholeMilliseconds
                        headroom()
                        val clock = TimeSource.Monotonic.markNow()
                        val current = tokens(decode(candidate, true))
                        instrumentation.sendStatus(0, Bundle().apply {
                            putString("public_fixture", key)
                            putInt("words", words.size)
                            putInt("old_errors", distance(words, previous))
                            putInt("new_errors", distance(words, current))
                            putLong("decode_ms", clock.elapsedNow().inWholeMilliseconds)
                            putLong("old_decode_ms", originalMs)
                            val highWater = File("/proc/self/status").useLines { rows ->
                                rows.first { it.startsWith("VmHWM:") }.substringAfter(':').trim().substringBefore(' ').toLong()
                            }
                            putLong("peak_rss_kib", highWater)
                            putInt("stop_ms_minus_clip_end", (stopped - end.toInt()) * 1_000 / 16_000)
                        })
                        assertTrue("Automatic endpoint for $key", stopped > 0)
                        assertTrue("Nonempty recognition for $key", current.isNotEmpty())
                    } finally {
                        pcm.fill(0)
                        original?.fill(0)
                        candidate?.fill(0)
                        endpoint.clear()
                    }
                    if (power.currentThermalStatus == PowerManager.THERMAL_STATUS_MODERATE) Thread.sleep(3_000)
                }
            }
        } finally { recognizer?.close() }
    }

    @Test fun recognizesTheTwoSpokenPowerAnswersAfterThePause() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "power_answers")
        val context = instrumentation.targetContext
        val root = File(context.filesDir, "orion_public_stt")
        check(OrionParakeet.hasHeadroom(context))
        check(context.getSystemService(PowerManager::class.java).currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
        checkNotNull(OrionParakeet.open(checkNotNull(OrionParakeet.verified(context)))).use { engine ->
            checkNotNull(OrionSileroVad.open(context)).use { vad ->
                for ((key, expected) in listOf("sim" to OrionPowerNotice.ACCEPT, "nao" to OrionPowerNotice.DECLINE)) {
                    vad.reset()
                    val file = File(root, "$key.pcm")
                    require(file.length() in 2L..2L * OrionVoiceActivityDetection.maxInteractiveSamples)
                    val input = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val pcm = ShortArray(input.remaining()).also(input::get)
                    val endpoint = OrionSpeechEndpoint(vad::confidence)
                    val end = (OrionSileroVad.frameSamples..pcm.size step OrionSileroVad.frameSamples)
                        .first { endpoint.observe(pcm, it) }
                    val utterance = checkNotNull(endpoint.utterance(pcm, end))
                    try {
                        assertEquals(key, expected, OrionPowerNotice.classify(engine.transcribe(utterance).orEmpty()))
                    } finally { pcm.fill(0); utterance.fill(0); endpoint.clear() }
                }
            }
        }
    }

    private fun tokens(text: String): List<String> =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    private fun distance(reference: List<String>, hypothesis: List<String>): Int {
        var row = IntArray(hypothesis.size + 1) { it }
        for ((i, word) in reference.withIndex()) {
            val next = IntArray(row.size)
            next[0] = i + 1
            for (j in hypothesis.indices) next[j + 1] = minOf(
                next[j] + 1, row[j + 1] + 1, row[j] + if (word == hypothesis[j]) 0 else 1,
            )
            row = next
        }
        return row.last()
    }
}
