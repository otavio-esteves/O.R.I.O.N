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
import java.time.Instant
import java.time.ZoneId
import kotlin.time.TimeSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional pre-segmented, synthetic PT-BR samples. Exercises the installed offline decoder with no microphone. */
@RunWith(AndroidJUnit4::class)
class OrionEverydayRecordedSpeechTest {
    @Test fun recognizesEverydayRemindersAndRejectsNegatedAndReportedCommitments() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_voice_fixture") == "everyday_dialogue")
        val context = instrumentation.targetContext
        val fixtures = instrumentation.context.assets
        val at = Instant.parse("2026-11-29T13:00:00Z")
        val zone = ZoneId.of("America/Sao_Paulo")
        val dialogue = OrionReminderDialogue()

        // Use the same module-private recognizer and PCM extraction as the packaged speech qualification.
        val parakeet = Class.forName("network.orion.voice.service.OrionParakeet")
        val engine = parakeet.getField("INSTANCE").get(null)
        val headroom = parakeet.getMethod("hasHeadroom", Context::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        fun checkResources() {
            check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE) { "Thermal limit" }
            check(headroom.invoke(engine, context) == true) { "Insufficient memory for Parakeet" }
        }
        checkResources()
        val weights = checkNotNull(parakeet.getMethod("verified", Context::class.java).invoke(engine, context) as? File)
        val paths = InstrumentationRegistry.getArguments().getString("orion_paths")?.toInt() ?: 1
        require(paths == 1 || paths == 3)
        val loadStart = TimeSource.Monotonic.markNow()
        val recognition = checkNotNull(parakeet.getMethod("open", File::class.java, Int::class.javaPrimitiveType)
            .invoke(engine, weights, paths) as? Closeable)
        recognition.use {
            val loadMs = loadStart.elapsedNow().inWholeMilliseconds
            val transcribe = Class.forName("network.orion.voice.service.OrionLocalRecognition")
                .getMethod("transcribe", ShortArray::class.java)
            val vad = Class.forName("network.orion.voice.service.OrionVoiceActivityDetection")
            val speech = vad.getMethod("speech", ShortArray::class.java, Int::class.javaPrimitiveType)
            fun decode(name: String): Pair<String?, Long> {
                checkResources()
                val bytes = fixtures.open("orion_everyday_stt/$name.pcm").use { it.readBytes() }
                require(bytes.size in 2..256_000 && bytes.size % 2 == 0) { "Invalid synthetic PCM fixture" }
                val pcm = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                bytes.fill(0)
                val selected = try {
                    checkNotNull(speech.invoke(vad.getField("INSTANCE").get(null), pcm, pcm.size) as? ShortArray)
                } finally { pcm.fill(0) }
                val decodeStart = TimeSource.Monotonic.markNow()
                val text = try { transcribe.invoke(recognition, selected) as? String } finally { selected.fill(0) }
                return text to decodeStart.elapsedNow().inWholeMilliseconds
            }
            val failures = mutableListOf<String>()
            for (index in 1..6) {
                val (text, decodeMs) = decode("$index-limpo")
                val interpretationStart = TimeSource.Monotonic.markNow()
                val turn = text?.takeIf { it.isNotBlank() }?.let { dialogue.interpretSpoken(it, at, zone) }
                val interpretationUs = interpretationStart.elapsedNow().inWholeMicroseconds
                val repair = Bundle()
                var finalTurn = turn
                var repairValid = true
                if (index == 3 && turn is OrionReminderQuestion) {
                    val refusal = dialogue.fork()
                    val (yes, positiveMs) = decode("sim-horario")
                    val positiveStart = TimeSource.Monotonic.markNow()
                    finalTurn = yes?.let { dialogue.interpretSpoken(it, at, zone) }
                    repair.putLong("repair_yes_interpret_us", positiveStart.elapsedNow().inWholeMicroseconds)
                    val (no, negativeMs) = decode("nao-horario")
                    val negativeStart = TimeSource.Monotonic.markNow()
                    val declined = no?.let { refusal.interpretSpoken(it, at, zone) }
                    repair.putLong("repair_no_interpret_us", negativeStart.elapsedNow().inWholeMicroseconds)
                    repairValid = turn.question.contains("mercado") && turn.question.contains("18:30") &&
                        declined == OrionReminderTimeDeclined && refusal.interpretSpoken("Sim.", at, zone) == null
                    repair.putString("synthetic_yes_hypothesis", yes.orEmpty().take(240))
                    repair.putString("synthetic_no_hypothesis", no.orEmpty().take(240))
                    repair.putLong("repair_yes_decode_ms", positiveMs)
                    repair.putLong("repair_no_decode_ms", negativeMs)
                }
                val accepted = !text.isNullOrBlank() && when (index) {
                    1 -> matches(turn, "Reunião com a Ana às 19h", "2026-11-29T21:00:00Z")
                    2 -> turn is OrionReminderQuestion
                    3 -> repairValid && matches(finalTurn, "Ir ao mercado", "2026-11-29T21:30:00Z")
                    4 -> matches(turn, "Consulta às 12h", "2026-11-30T14:00:00Z")
                    else -> turn == null
                }
                if (!accepted) failures += index.toString()
                instrumentation.sendStatus(0, Bundle().apply {
                    putAll(repair)
                    putInt("paths", paths)
                    putInt("extra_user_turns", if (index == 3 && turn is OrionReminderQuestion) 1 else 0)
                    putInt("synthetic_case", index)
                    putBoolean("matched", accepted)
                    // These waveforms come exclusively from synthetic test assets in this APK.
                    putString("synthetic_hypothesis", text.orEmpty().take(240))
                    putLong("load_ms", loadMs)
                    putLong("decode_ms", decodeMs)
                    putLong("interpret_us", interpretationUs)
                })
            }
            assertTrue("Unexpected reminder interpretation for synthetic cases $failures", failures.isEmpty())
        }
    }

    private fun matches(turn: OrionReminderTurn?, title: String, due: String) =
        turn is OrionSpokenReminder && turn.title.equals(title, ignoreCase = true) &&
            turn.civilTime?.toInstant() == Instant.parse(due)
}
