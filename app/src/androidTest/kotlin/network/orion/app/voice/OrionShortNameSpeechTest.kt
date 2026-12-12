package network.orion.app.voice

import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.time.TimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Paired endpoint and recognizer comparison on opt-in, externally staged public or synthetic PCM. */
@RunWith(AndroidJUnit4::class)
class OrionShortNameSpeechTest {
    @Test fun measuresDeliveredNamesAndControlWordsWithThePackagedRecognizer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = InstrumentationRegistry.getArguments().getString("orion_voice_fixture")
        assumeTrue(fixture == "short_name_pt" || fixture == "short_name_human_pt" || fixture == "addressed_questions")
        val humanHoldout = fixture == "short_name_human_pt"
        val context = instrumentation.targetContext
        val questions = fixture == "addressed_questions"
        val corpus = File(context.filesDir, when {
            questions -> "orion_address_qa"
            humanHoldout -> "orion_short_name_human_qa"
            else -> "orion_short_name_qa"
        })
        val cases = File(corpus, "index.tsv").readLines().map { line ->
            val fields = line.split('\t')
            require(fields.size == 3 && fields[0].matches(Regex("[a-z0-9-]{1,60}")) &&
                fields[1].matches(Regex("[a-f0-9]{64}")) && fields[2].isNotBlank())
            Case(fields[0], fields[1], normalize(fields[2]))
        }
        require(cases.size in 2..96 && cases.distinctBy { it.id }.size == cases.size)
        fun name(text: String) = if (questions) "orion" in text.split(' ') else isName(text)
        require(cases.any { name(it.expected) } && cases.any { !name(it.expected) })

        val parakeet = Class.forName("network.orion.voice.service.OrionParakeet")
        val factory = parakeet.getField("INSTANCE").get(null)
        val power = context.getSystemService(PowerManager::class.java)
        val headroom = parakeet.getMethod("hasHeadroom", Context::class.java)
        fun checkResources() {
            check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
            check(headroom.invoke(factory, context) == true)
        }
        checkResources()
        val model = checkNotNull(parakeet.getMethod("verified", Context::class.java).invoke(factory, context) as? File)
        val open = parakeet.getMethod("open", File::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        val transcribe = Class.forName("network.orion.voice.service.OrionLocalRecognition")
            .getMethod("transcribe", ShortArray::class.java)
        val inputs = captureSamples(context, corpus, cases)
        val hits = IntArray(2)
        val errors = IntArray(2)
        val exact = IntArray(2)
        var falseNames = 0
        try {
            for (profile in 0..1) {
                checkResources()
                (open.invoke(factory, model, 1, profile == 1) as Closeable).use { recognition ->
                    for ((index, input) in inputs.withIndex()) {
                        // Production keeps its ordinary decoder for longer utterances.
                        if (profile == 1 && !input.shortTurn) continue
                        checkResources()
                        val start = TimeSource.Monotonic.markNow()
                        val text = if (input.pcm == null) "" else
                            normalize(transcribe.invoke(recognition, input.pcm) as? String ?: "")
                        val elapsed = start.elapsedNow().inWholeMilliseconds
                        val reference = cases[index].expected
                        val distance = wordErrors(text, reference)
                        errors[profile] += distance
                        if (text == reference) exact[profile]++
                        if (profile == 0 && !input.shortTurn) {
                            errors[1] += distance
                            if (text == reference) exact[1]++
                        }
                        if (text == reference && name(text)) {
                            hits[profile]++
                            if (profile == 0 && !input.shortTurn) hits[1]++
                        }
                        if ((profile == 1 || !input.shortTurn) && name(text) && !name(cases[index].expected)) {
                            falseNames++
                        }
                        instrumentation.sendStatus(0, Bundle().apply {
                            putInt("case_index", index)
                            putBoolean("short_profile", profile == 1)
                            putBoolean("short_eligible", input.shortTurn)
                            putBoolean("detected_speech", input.pcm != null)
                            putBoolean("exact", text == cases[index].expected)
                            putBoolean("recognized_name", name(text))
                            putInt("word_errors", distance)
                            putLong("decode_ms", elapsed)
                        })
                    }
                }
            }
        } finally {
            inputs.forEach { it.pcm?.fill(0) }
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putInt("words", cases.sumOf { it.expected.split(' ').size })
            putInt("baselineWordErrors", errors[0])
            putInt("deliveredWordErrors", errors[1])
            putInt("baselineExact", exact[0])
            putInt("deliveredExact", exact[1])
            putInt("baselineNames", hits[0])
            putInt("deliveredNames", hits[1])
            putInt("expectedNames", cases.count { name(it.expected) })
            putInt("falseNames", falseNames)
        })
        if (questions) assertTrue("No word-error reduction", errors[1] < errors[0])
        else if (humanHoldout) assertTrue("Regression on held-out human speech", hits[1] >= hits[0])
        else assertTrue("No gain for the isolated name or greeting", hits[1] > hits[0])
        assertEquals("A control word became the assistant's name", 0, falseNames)
    }

    private fun wordErrors(hypothesis: String, reference: String): Int {
        val actual = hypothesis.split(' ').filter(String::isNotEmpty)
        val row = IntArray(actual.size + 1) { it }
        for (word in reference.split(' ')) {
            var previous = row[0]++
            for (j in actual.indices) {
                val above = row[j + 1]
                row[j + 1] = minOf(above + 1, row[j] + 1, previous + if (word == actual[j]) 0 else 1)
                previous = above
            }
        }
        return row.last()
    }

    private data class Recorded(val shortTurn: Boolean, val pcm: ShortArray?)

    private fun captureSamples(context: Context, corpus: File, cases: List<Case>): List<Recorded> {
        val silero = Class.forName("network.orion.voice.service.OrionSileroVad")
        val companion = silero.getField("Companion").get(null)
        val vad = checkNotNull(companion.javaClass.getMethod("open", Context::class.java)
            .invoke(companion, context) as? AutoCloseable)
        val confidence = silero.getMethod("confidence", ShortArray::class.java)
        val evaluate: (ShortArray) -> Float? = { confidence.invoke(vad, it) as? Float }
        val endpoint = Class.forName("network.orion.voice.service.OrionSpeechEndpoint")
        val create = endpoint.getConstructor(Function1::class.java)
        val intType = Int::class.javaPrimitiveType
        val observe = endpoint.getMethod("observe", ShortArray::class.java, intType)
        val short = endpoint.getMethod("shortTurnForRecognition", Boolean::class.javaPrimitiveType)
        val utterance = endpoint.getMethod("utterance", ShortArray::class.java, intType)
        val reset = silero.getMethod("reset")
        return vad.use {
            cases.map { case ->
                val file = File(corpus, "${case.id}.pcm")
                require(file.length() in 2L..512_000L && file.length() % 2 == 0L)
                val bytes = file.readBytes()
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                require(digest == case.sha256)
                val pcm = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                bytes.fill(0)
                reset.invoke(vad)
                val detector = create.newInstance(evaluate)
                try {
                    var samples = 0
                    var shortTurn: Boolean? = null
                    while (samples < pcm.size) {
                        samples = minOf(pcm.size, samples + 320)
                        val complete = observe.invoke(detector, pcm, samples) as Boolean
                        if (shortTurn == null) shortTurn = short.invoke(detector, false) as? Boolean
                        if (complete) break
                    }
                    val selected = shortTurn ?: (short.invoke(detector, true) == true)
                    Recorded(selected, utterance.invoke(detector, pcm, samples) as? ShortArray)
                } finally {
                    pcm.fill(0)
                    endpoint.getMethod("clear").invoke(detector)
                }
            }
        }
    }

    private data class Case(val id: String, val sha256: String, val expected: String)
    private fun isName(text: String) = text == "orion" || text == "oi orion"
    private fun normalize(text: String) = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("""\p{M}+"""), "").replace(Regex("[^a-z0-9]+"), " ").trim()
}
