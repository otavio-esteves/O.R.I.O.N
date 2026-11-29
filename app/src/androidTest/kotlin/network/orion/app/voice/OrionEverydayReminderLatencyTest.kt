package network.orion.app.voice

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.ZoneId
import kotlin.time.TimeSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionEverydayReminderLatencyTest {
    @Test fun measuresFinalTextToLocalDraftAndClarification() {
        val now = Instant.parse("2026-11-29T13:00:00Z")
        val zone = ZoneId.of("America/Sao_Paulo")
        val phrases = listOf("Tenho uma reunião com a Ana amanhã às 19h", "Preciso ir ao mercado depois do trabalho",
            "Saio às 18h30", "Preciso passar na farmácia hoje às 18h")
        val dialogue = OrionReminderDialogue()
        val times = mutableListOf<Long>()
        repeat(64) { run ->
            for ((index, phrase) in phrases.withIndex()) {
                val start = TimeSource.Monotonic.markNow()
                val turn = dialogue.interpret(phrase, now, zone)
                val elapsed = start.elapsedNow().inWholeMicroseconds
                if (index == 1) assertTrue(turn is OrionReminderQuestion) else assertTrue(turn is OrionSpokenReminder)
                if (run > 0) times += elapsed
            }
        }
        times.sort()
        val p95 = times[(times.size * 95 + 99) / 100 - 1]
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("orion_reminder_draft_latency", "samples=${times.size} p50_us=${times[times.size / 2]} p95_us=$p95")
        })
        assertTrue("Ready Core interpretation exceeded 500 ms at p95", p95 <= 500_000)
    }
}
