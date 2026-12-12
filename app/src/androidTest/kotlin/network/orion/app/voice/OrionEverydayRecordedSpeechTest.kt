package network.orion.app.voice

import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.File
import java.lang.reflect.InvocationTargetException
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
    @Test fun measuresSyntheticHalfHourReadings() {
        val profile = InstrumentationRegistry.getArguments().getString("orion_voice_fixture")
        assumeTrue(profile == "clock_readings")
        for (short in listOf(true, false)) {
            withRecordedSpeech(profile, short) { decode, _, _ ->
                for (clip in listOf("duas-e-meia-meeting", "doze-e-meia-meeting", "quatro-e-meia-meeting",
                    "duas-e-meia-negated", "duas-e-meia-question")) decode(clip)
            }
        }
    }

    @Test fun recognizesEverydayRemindersAndRejectsNegatedAndReportedCommitments() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val profile = InstrumentationRegistry.getArguments().getString("orion_voice_fixture")
        val shortMeeting = profile == "colloquial_meeting"
        assumeTrue(shortMeeting || profile == "everyday_dialogue" || profile == "private_reference")
        val at = Instant.parse("2026-11-29T13:00:00Z")
        val zone = ZoneId.of("America/Sao_Paulo")
        val dialogue = OrionReminderDialogue()

        withRecordedSpeech(profile, shortMeeting) { decode, loadMs, paths ->
            if (shortMeeting) {
                fun read(name: String): String {
                    val heard = checkNotNull(decode(name).first) { "No transcript for $name" }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("synthetic_clip", name)
                        putString("synthetic_hypothesis", heard)
                    })
                    return heard
                }
                fun hear(name: String) = dialogue.interpretSpoken(read(name), at, zone)
                fun confirmed(initial: OrionReminderTurn?): OrionSpokenReminder? {
                    val final = if (initial is OrionReminderQuestion) dialogue.interpretSpoken("Sim.", at, zone) else initial
                    return final as? OrionSpokenReminder
                }
                for (control in listOf("negated", "question")) {
                    assertNull(control, (hear("duas-e-meia-$control") as? OrionSpokenReminder)?.automaticReminder)
                    dialogue.clear()
                }
                // A different native kernel can corroborate the clock directly. Otherwise the session
                // ends locally and the user repeats the whole sentence with an explicit 24-hour time.
                val initial = try { hear("duas-e-meia-meeting") } catch (error: InvocationTargetException) {
                    if (error.targetException.javaClass.name != "network.orion.voice.service.OrionUncertainClock") throw error
                    instrumentation.sendStatus(0, Bundle().apply { putBoolean("synthetic_clock_repeat_required", true) })
                    assertNull(dialogue.interpretSpoken("Sim.", at, zone))
                    val repetition = read("quatorze-e-trinta-meeting")
                    val repeated = dialogue.interpretSpoken(repetition, at, zone)
                    if (repetition.startsWith("Em ", ignoreCase = true)) {
                        assertTrue("An incomplete utterance cannot authorize a meeting", repeated is OrionReminderQuestion)
                    }
                    if (repeated is OrionReminderQuestion) {
                        assertTrue("The user must be offered the acoustically recovered time", "14:30" in repeated.question)
                        val declined = dialogue.fork()
                        assertTrue(declined.interpretSpoken("Não.", at, zone) is OrionReminderDeclined)
                        assertNull(declined.interpretSpoken("Sim.", at, zone))
                    }
                    repeated
                }
                val reminder = confirmed(initial)
                assertEquals(Instant.parse("2026-11-29T17:30:00Z"), reminder?.automaticReminder?.startsAt)
                assertEquals(Instant.parse("2026-11-29T17:20:00Z"), reminder?.civilTime?.toInstant())

                for (noon in listOf("doze-e-meia-meeting", "doze-e-trinta-meeting")) {
                    dialogue.clear()
                    val text = read(noon)
                    assertTrue("$noon lost its spoken time", Regex("""\b(?:12[h:]30|doze e (?:meia|trinta))\b""",
                        RegexOption.IGNORE_CASE).containsMatchIn(text))
                    val atNoon = confirmed(dialogue.interpretSpoken(text, at, zone))
                    if (atNoon != null) assertEquals(noon, Instant.parse("2026-11-29T15:30:00Z"), atNoon.automaticReminder?.startsAt)
                }
                return@withRecordedSpeech
            }
            if (profile == "private_reference") {
                val markers = listOf("meeting" to Regex("reuni[ãa]o", RegexOption.IGNORE_CASE),
                    "time" to Regex("""9[,:h.]?50|nove e cinquenta""", RegexOption.IGNORE_CASE),
                    "errand" to Regex("mercado", RegexOption.IGNORE_CASE))
                for ((name, marker) in markers) {
                    val (heard, elapsed) = decode(name)
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("referenceCase", name)
                        putBoolean("markerRecognized", heard != null && marker.containsMatchIn(heard))
                        putLong("decodeMs", elapsed)
                        putLong("loadMs", loadMs)
                    })
                    assertFalse("Empty recognition output", heard.isNullOrBlank())
                }
                return@withRecordedSpeech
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
                if (index == 4 && turn is OrionReminderQuestion) {
                    val refusal = dialogue.fork()
                    repairValid = turn.question.contains("Consulta às 12h") &&
                        turn.question.contains("30/11 às 11:00") &&
                        refusal.interpretSpoken("Não.", at, zone) is OrionReminderDeclined &&
                        refusal.interpretSpoken("Sim.", at, zone) == null
                    finalTurn = dialogue.interpretSpoken("Sim.", at, zone)
                }
                val accepted = !text.isNullOrBlank() && when (index) {
                    1 -> matches(turn, "Reunião com a Ana às 19h", "2026-11-29T21:00:00Z")
                    2 -> turn is OrionReminderQuestion
                    3 -> repairValid && matches(finalTurn, "Ir ao mercado", "2026-11-29T21:20:00Z")
                    4 -> repairValid && matches(finalTurn, "Consulta às 12h", "2026-11-30T14:00:00Z")
                    else -> turn == null
                }
                if (!accepted) failures += index.toString()
                instrumentation.sendStatus(0, Bundle().apply {
                    putAll(repair)
                    putInt("paths", paths)
                    putInt("extra_user_turns", if (index in 3..4 && turn is OrionReminderQuestion) 1 else 0)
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

/** Runs test audio through the same verified, module-private model as the installed preview. */
internal fun withRecordedSpeech(profile: String?, shortTurn: Boolean,
    exercise: ((String) -> Pair<String?, Long>, Long, Int) -> Unit,
) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val fixtures = instrumentation.context.assets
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
    val recognition = checkNotNull(parakeet.getMethod("open", File::class.java, Int::class.javaPrimitiveType,
        Boolean::class.javaPrimitiveType).invoke(engine, weights, paths, shortTurn) as? Closeable)
    recognition.use {
        val loadMs = loadStart.elapsedNow().inWholeMilliseconds
        val transcribe = Class.forName("network.orion.voice.service.OrionLocalRecognition")
            .getMethod("transcribe", ShortArray::class.java)
        val vad = Class.forName("network.orion.voice.service.OrionVoiceActivityDetection")
        val speech = vad.getMethod("speech", ShortArray::class.java, Int::class.javaPrimitiveType)
        fun decode(name: String): Pair<String?, Long> {
            checkResources()
            val bytes = if (profile == "private_reference") {
                val file = File(context.cacheDir, "orion_reference_qa/$name.pcm")
                require(file.length() in 2..320_000)
                file.readBytes()
            } else fixtures.open("orion_everyday_stt/$name.pcm").use { it.readBytes() }
            require(bytes.size in 2..320_000 && bytes.size % 2 == 0) { "Invalid synthetic PCM fixture" }
            val pcm = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
            bytes.fill(0)
            val selected = try {
                checkNotNull(speech.invoke(vad.getField("INSTANCE").get(null), pcm, pcm.size) as? ShortArray)
            } finally { pcm.fill(0) }
            val decodeStart = TimeSource.Monotonic.markNow()
            val text = try {
                if (profile == "clock_readings") {
                    val inputs = FloatArray(selected.size) { selected[it] / 32768f }
                    try { measureClockReadings(recognition, name, inputs, shortTurn) } finally { inputs.fill(0f) }
                } else transcribe.invoke(recognition, selected) as? String
            } finally { selected.fill(0) }
            return text to decodeStart.elapsedNow().inWholeMilliseconds
        }
        exercise(::decode, loadMs, paths)
    }
}

/** This opt-in measurement accepts only the bundled, synthetic meeting clips listed in the test. */
private fun measureClockReadings(recognizer: Closeable, name: String, pcm: FloatArray, short: Boolean): String? {
    val method = recognizer.javaClass.getDeclaredMethod("decode", FloatArray::class.java, String::class.java)
    method.isAccessible = true
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    fun measure(condition: String, input: FloatArray): String? {
        val heard = method.invoke(recognizer, input, null) as? String
        instrumentation.sendStatus(0, Bundle().apply {
            putString("synthetic_clip", name)
            putString("profile", if (short) "short" else "greedy")
            putString("condition", condition)
            putString("synthetic_hypothesis", heard)
            putInt("samples", input.size)
        })
        return heard
    }
    val ordinary = measure("original", pcm)
    if (!short) return ordinary
    val padded = pcm.copyOf(pcm.size + 3200)
    try { measure("tail_200ms", padded) } finally { padded.fill(0f) }
    val clock = Class.forName("network.orion.voice.service.OrionClockReadingKt")
    val fir = clock.getMethod("smoothSpeech", FloatArray::class.java).invoke(null, pcm) as FloatArray
    try { measure("fir", fir) } finally { fir.fill(0f) }
    val slower = FloatArray((pcm.size * 25 + 21) / 22) { i ->
        val p = i * 22
        val left = p / 25
        val right = (left + 1).coerceAtMost(pcm.lastIndex)
        pcm[left] + (pcm[right] - pcm[left]) * (p % 25 / 25f)
    }
    try { measure("slower", slower) } finally { slower.fill(0f) }
    return ordinary
}
