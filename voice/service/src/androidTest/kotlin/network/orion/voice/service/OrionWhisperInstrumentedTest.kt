package network.orion.voice.service

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.time.TimeSource.Monotonic
import kotlin.time.TimeSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in software check using a pinned local model and synthetic 16 kHz mono PCM. */
@RunWith(AndroidJUnit4::class)
class OrionWhisperInstrumentedTest {
    @Test fun transcribesConsecutiveAmbientSpeechAcrossTheCaptureLimit() {
        val opts = InstrumentationRegistry.getArguments()
        val mode = opts.getString("orion_voice_fixture")
        assumeTrue(mode == "ambient" || mode == "parakeet")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = if (mode == "parakeet") null else checkNotNull(OrionVoiceModel.verified(context))
        val fixture = File(context.filesDir, "orion_voice_ambient.pcm")
        assertTrue(fixture.length() in 320_000..1_920_000)
        val input = ByteBuffer.wrap(fixture.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frame = ShortArray(OrionSileroVad.frameSamples)
        val buffer = OrionAmbientSpeechBuffer(frame.size)
        val vad = checkNotNull(OrionSileroVad.open(context))
        var recognizer: OrionLocalRecognition? = null
        val transcripts = mutableListOf<String>()
        try {
            if (mode == "parakeet") {
                recognizer = checkNotNull(OrionParakeet.open(checkNotNull(OrionParakeet.verified(context))))
            }
            val noise = ShortArray(frame.size) { sample ->
                (900 * kotlin.math.sin(2 * Math.PI * 180 * sample / OrionVoiceActivityDetection.sampleRate)).toInt().toShort()
            }
            repeat(250) {
                assertNull(buffer.accept(noise, checkNotNull(vad.confidence(noise))))
            }
            vad.reset()
            buffer.clear()
            while (input.remaining() >= frame.size) {
                input.get(frame)
                val segment = buffer.accept(frame, checkNotNull(vad.confidence(frame))) ?: continue
                transcripts += try {
                    val engine = recognizer
                    if (engine != null) engine.transcribe(segment).orEmpty()
                    else {
                        val result = OrionWhisper.transcribe(
                            transcripts.size + 1L, checkNotNull(model).absolutePath, segment, ambient = true,
                        )
                        try { result?.decodeToString(throwOnInvalidSequence = true).orEmpty() }
                        finally { result?.fill(0) }
                    }
                } finally {
                    segment.fill(0)
                }
            }
        } finally {
            frame.fill(0)
            buffer.clear()
            vad.close()
            recognizer?.close()
        }
        assertTrue("Expected several decoded chunks from continuous speech.", transcripts.count { it.isNotBlank() } >= 3)
        val text = transcripts.joinToString(" ").lowercase()
        val anchors = listOf("hebraica", "sem fio", "gráfico", "sabático", "curry")
        assertTrue("Expected words from across the recording.", anchors.count { it in text } >= 4)
    }

    @Test fun parakeetKeepsPortugueseNamesAndMeetingTimesInBothCapturePaths() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "names")
        val context = instrumentation.targetContext
        val fixtures = File(context.filesDir, "orion_voice_names")
        val prepared = checkNotNull(OrionParakeet.verified(context))
        val started = TimeSource.Monotonic.markNow()
        checkNotNull(OrionParakeet.open(prepared)).use { recognizer ->
            val loadMillis = started.elapsedNow().inWholeMilliseconds
            val examples = mapOf(
                "border" to Regex("\\bJordânia\\b", RegexOption.IGNORE_CASE),
                "garden" to Regex("\\bjardim\\b", RegexOption.IGNORE_CASE),
                "meeting" to Regex("reunião às (?:11|onze)", RegexOption.IGNORE_CASE),
            )
            val decodeMillis = mutableListOf<Long>()
            for ((name, expected) in examples) {
                val pcm = readFixture(File(fixtures, "$name.pcm"))
                val interactive = checkNotNull(OrionVoiceActivityDetection.speech(pcm, pcm.size))
                val ambient = ambientSegment(context, pcm, name)
                try {
                    for (segment in listOf(interactive, ambient)) {
                        val decode = TimeSource.Monotonic.markNow()
                        val text = recognizer.transcribe(segment).orEmpty()
                        decodeMillis.add(decode.elapsedNow().inWholeMilliseconds)
                        assertTrue("Expected the Portuguese $name phrase.", expected.containsMatchIn(text))
                    }
                } finally {
                    pcm.fill(0)
                    interactive.fill(0)
                    ambient.fill(0)
                }
            }
            val long = readFixture(File(fixtures, "long.pcm"))
            val interactive = checkNotNull(OrionVoiceActivityDetection.speech(long, long.size))
            try {
                assertTrue(interactive.size > OrionVoiceActivityDetection.maxSamples)
                val time = TimeSource.Monotonic.markNow()
                val text = recognizer.transcribe(interactive).orEmpty()
                val elapsed = time.elapsedNow().inWholeMilliseconds
                assertTrue("Expected the name and the end of the long sentence.",
                    "Jordânia" in text && Regex("(?:5|cinco) da tarde").containsMatchIn(text))
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putLong("orion_voice_model_open_ms", loadMillis)
                    putLongArray("orion_voice_names_decode_ms", decodeMillis.toLongArray())
                    putLong("orion_voice_long_decode_ms", elapsed)
                })
            } finally {
                long.fill(0)
                interactive.fill(0)
            }
        }
    }

    @Test fun recognizesAddressedPresenceInAmbientSpeechAndLoadsItsReply() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "presence")
        val context = instrumentation.targetContext
        val directory = File(context.filesDir, "orion_voice_presence")
        val presence = OrionAmbientPresence()
        checkNotNull(OrionParakeet.open(checkNotNull(OrionParakeet.verified(context)))).use { recognizer ->
            for ((name, expected) in listOf("greeting" to true, "greeting-casual" to true, "indirect" to false)) {
                val pcm = readFixture(File(directory, "$name.pcm"))
                try {
                    val segment = ambientSegment(context, pcm, name)
                    val captured = Monotonic.markNow()
                    try {
                        val text = recognizer.transcribe(segment).orEmpty()
                        assertTrue("Synthetic $name fixture must produce a transcript.", text.isNotBlank())
                        assertEquals("Synthetic $name fixture.", expected, presence.matches(text, captured))
                        instrumentation.sendStatus(0, android.os.Bundle().apply {
                            putLong("orion_presence_decode_${name}_ms", captured.elapsedNow().inWholeMilliseconds)
                        })
                    } finally { segment.fill(0) }
                } finally { pcm.fill(0) }
            }
        }
        val asset = checkNotNull(orionBundledVoiceAsset(ORION_AMBIENT_PRESENCE_REPLY))
        android.media.MediaMetadataRetriever().use { media ->
            context.assets.openFd(asset).use { media.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            assertTrue(checkNotNull(media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong() in 500..2_000)
        }
    }

    private fun readFixture(file: File): ShortArray {
        val source = file.readBytes()
        assertTrue(source.size in 2..OrionVoiceActivityDetection.maxInteractiveSamples * 2 && source.size % 2 == 0)
        return ShortArray(source.size / 2).also {
            ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
            source.fill(0)
        }
    }

    private fun ambientSegment(context: android.content.Context, pcm: ShortArray, name: String): ShortArray {
        val frame = ShortArray(OrionSileroVad.frameSamples)
        val buffer = OrionAmbientSpeechBuffer(frame.size)
        val vad = checkNotNull(OrionSileroVad.open(context))
        try {
            vad.reset()
            val last = pcm.size + OrionVoiceActivityDetection.sampleRate
            for (start in 0 until last step frame.size) {
                frame.fill(0)
                if (start < pcm.size) pcm.copyInto(frame, 0, start, minOf(pcm.size, start + frame.size))
                buffer.accept(frame, checkNotNull(vad.confidence(frame)))?.let { return it }
            }
            error("Expected an ambient speech segment for $name.")
        } finally {
            frame.fill(0)
            buffer.clear()
            vad.close()
        }
    }

    @Test fun localModelTranscribesSyntheticPortuguese() {
        val opts = InstrumentationRegistry.getArguments()
        assumeTrue(opts.getString("orion_voice_fixture") == "battery")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(OrionVoiceModel.verified(context))
        val pcm = File(context.filesDir, "orion_voice_battery.pcm").readBytes()
        assertTrue(pcm.size in 2..OrionVoiceActivityDetection.maxSamples * 2 && pcm.size % 2 == 0)
        val samples = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        pcm.fill(0)
        val speech = checkNotNull(OrionVoiceActivityDetection.speech(samples, samples.size))
        samples.fill(0)
        val start = TimeSource.Monotonic.markNow()
        val bytes = try { checkNotNull(OrionWhisper.transcribe(1, model.absolutePath, speech)) }
            finally { speech.fill(0) }
        val text = try { bytes.decodeToString(throwOnInvalidSequence = true) } finally { bytes.fill(0) }
        assertTrue("Expected the synthetic battery keyword.", "bateria" in text.lowercase())
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putLong("orion_voice_decode_wall_ms", start.elapsedNow().inWholeMilliseconds)
        })
    }
}
