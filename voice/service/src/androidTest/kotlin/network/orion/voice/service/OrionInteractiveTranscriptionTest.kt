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
    @Test fun checksReportedWordsWithPackagedDecoder() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "reported_words_pt")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = checkNotNull(OrionParakeet.verified(context))
        check(OrionParakeet.hasHeadroom(context))
        checkNotNull(OrionParakeet.open(model, shortTurn = true)).use { recognizer ->
            fun transcript(fixture: String): List<String> {
                check(OrionParakeet.hasHeadroom(context))
                val bytes = instrumentation.context.assets.open("reported_words_pt/$fixture.pcm").use { it.readBytes() }
                val pcm = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                return tokens(recognizer.transcribe(pcm).orEmpty())
            }
            assertEquals(tokens("Está por aí Orion"), transcript("faber-trailing-address"))
            assertEquals(tokens("Está por aí Bruno"), transcript("faber-trailing-bruno"))
            assertEquals(tokens("Fala Orion está por aí"), transcript("faber-address"))
            assertEquals(tokens("Fala Ariel está por aí"), transcript("faber-ariel-question"))
            assertEquals(tokens("Lembrete"), transcript("faber-reminder-truncated"))
            // On x86 the same clip rounded to PCM16 produced "Cambridge". Keep measuring it.
            instrumentation.sendStatus(0, Bundle().apply {
                putBoolean("rounded_reminder_exact", transcript("faber-reminder") == tokens("Lembrete"))
            })
            assertEquals(tokens("Crie um lembrete"), transcript("faber-create"))
            // verified() has already checked the entire installed profile by SHA-256.
            val portuguese = File(model, "encoder.int8.onnx").length() == 652_282_302L
            val edressonName = transcript("edresson-orion")
            val faberName = transcript("faber-orion")
            val literal = transcript("faber-olha-um")
            if (portuguese) {
                instrumentation.sendStatus(0, Bundle().apply {
                    putBoolean("edresson_orion_exact", edressonName == tokens("Orion"))
                    putBoolean("faber_orion_exact", faberName == tokens("Orion"))
                })
                // The local model produced the same reading for the name and a literal control.
                assertTrue("Edresson isolated name", edressonName in listOf(tokens("Orion"), tokens("Olha um")))
                assertTrue("Faber isolated name", faberName in listOf(tokens("Orion"), tokens("Júlio")))
                assertEquals(tokens("Olha um"), literal)
            } else {
                assertEquals(tokens("Orion"), edressonName)
                assertEquals(tokens("Orion"), faberName)
                assertFalse("Olha um became the name", "orion" in literal)
            }
            assertEquals(tokens("Oi, Orion"), transcript("faber-oi-orion"))
            for ((clip, reference) in mapOf(
                "faber-julio" to "Júlio", "faber-oi-julio" to "Oi, Júlio",
            )) {
                val result = transcript(clip)
                if (portuguese) assertEquals(clip, tokens(reference), result)
                else assertFalse("$clip became the assistant name", "orion" in result)
            }
            val secondJulio = transcript("faber-julio-2")
            instrumentation.sendStatus(0, Bundle().apply { putBoolean("second_julio_exact", secondJulio == tokens("Júlio")) })
            assertFalse("Second Júlio recording became the assistant name", "orion" in secondJulio)
            val permission = transcript("faber-pode-ir")
            if (portuguese) assertEquals(tokens("Pode ir"), permission)
            assertTrue("Expected a reading for Pode ir", permission.isNotEmpty())
            assertFalse("Pode ir became the assistant name", "orion" in permission)
            assertTrue(transcript("edresson-reminder-meeting").containsAll(tokens("lembrete reunião")))
            for (voice in listOf("faber", "edresson")) {
                for (company in listOf("embridge", "enbridge")) {
                    assertFalse("$voice/$company became a reminder", "lembrete" in transcript("$voice-$company"))
                }
            }
        }
    }

    @Test fun checksPortugueseRereadingOfTheReportedGreeting() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "reported_words_pt")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = checkNotNull(OrionParakeet.verified(context))
        check(OrionParakeet.hasHeadroom(context))
        val load = TimeSource.Monotonic.markNow()
        checkNotNull(OrionParakeet.open(model, shortTurn = true)).use { reader ->
            assertTrue("Reader must open within the voice watchdog", load.elapsedNow().inWholeMilliseconds < 25_000)
            for ((fixture, expected) in mapOf(
                "faber-trailing-address" to "Está por aí Orion",
                "english-hello-too" to "Hello too",
            )) {
                val bytes = instrumentation.context.assets.open("reported_words_pt/$fixture.pcm").use { it.readBytes() }
                val pcm = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                try {
                    // Supply the reported first hypothesis. The new reading receives only PCM and name vocabulary.
                    val decode = TimeSource.Monotonic.markNow()
                    val selected = rereadPresence("Hello too") {
                        reader.transcribe(pcm, withNameVocabulary = true).also {
                            assertFalse("Decoder produced no text for $fixture", it.isNullOrBlank())
                        }
                    }
                    assertTrue("Rereading must finish within the voice watchdog", decode.elapsedNow().inWholeMilliseconds < 25_000)
                    assertEquals("Portuguese rereading of $fixture", tokens(expected), tokens(selected))
                } finally { pcm.fill(0) }
            }
        }
    }

    @Test fun comparesInteractiveCaptureOnTheSameUtterances() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val options = InstrumentationRegistry.getArguments()
        assumeTrue(options.getString("orion_voice_fixture") == "endpoint_pt")
        val context = instrumentation.targetContext
        val root = File(context.filesDir, "orion_public_stt")
        val engine = options.getString("orion_engine") ?: "parakeet"
        require(engine in listOf("parakeet", "whisper"))
        val detector = options.getString("orion_endpoint_vad") ?: "silero"
        require(detector == "silero" || detector == "energy")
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
            val neuralVad = if (detector == "silero") checkNotNull(OrionSileroVad.open(context)) else null
            neuralVad.use { vad ->
                for (line in File(root, manifest).readLines()) {
                    val (key, end, reference) = line.split('\t')
                    check(key.matches(Regex("[0-9]{1,2}-(limpo|ruido)")))
                    headroom()
                    val file = File(root, "$key.pcm")
                    require(file.length() in 2L..2L * OrionVoiceActivityDetection.maxInteractiveSamples)
                    val input = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val pcm = ShortArray(input.remaining()).also(input::get)
                    val original = OrionVoiceActivityDetection.speech(pcm, pcm.size)
                    val endpoint = OrionSpeechEndpoint(vad?.let { it::confidence })
                    vad?.reset()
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
                            putString("endpoint_vad", detector)
                            putInt("selected_samples", candidate?.size ?: 0)
                            putInt("energy_samples", original?.size ?: 0)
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

    /** FLEURS pt_br/test 13009426109299278463.wav. The beam repeated this sentence eight times. */
    @Test fun ambientWhisperRecoversThePublicTransportSentenceWithoutRepeatingIt() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "whisper_transport")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(OrionVoiceModel.verified(context))
        val file = File(context.filesDir, "orion_public_stt/1-limpo.pcm")
        require(file.length() == 308_480L)
        val bytes = file.readBytes()
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val raw = ShortArray(input.remaining()).also(input::get)
        val pcm = checkNotNull(OrionVoiceActivityDetection.speech(raw, raw.size))
        try {
            assertEquals(86_080, pcm.size)
            val expected = tokens("Nos deu o trem, o carro e diversas outras formas de transporte.")
            for (ambient in listOf(false, true)) {
                val id = OrionVoiceCapture.nextOperationId()
                val result = checkNotNull(OrionWhisper.transcribe(id, model.absolutePath, pcm, ambient))
                try {
                    assertEquals("Incorrect transcription with ambient=$ambient", expected, tokens(result.decodeToString()))
                } finally { result.fill(0) }
            }
        } finally { bytes.fill(0); raw.fill(0); pcm.fill(0) }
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
}

internal fun tokens(text: String): List<String> =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

internal fun distance(reference: List<String>, hypothesis: List<String>): Int {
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
