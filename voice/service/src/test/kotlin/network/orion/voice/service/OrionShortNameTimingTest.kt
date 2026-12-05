package network.orion.voice.service

import org.junit.Assert.assertEquals
import org.junit.Test

class OrionShortNameTimingTest {
    private val repeated = "Oriental Oriental Orion."
    private val pieces = arrayOf(" O", "ri", "ent", "al", " O", "ri", "ent", "al", " O", "ri", "on", ".")
    private val timing = floatArrayOf(0f, .08f, .08f, .08f, .08f, .08f, .08f, .16f, .40f, .56f, .80f, .96f)
    private val speech = FloatArray(16_000) { if (it in 5_120 until 14_400) .03f else 0f }

    @Test fun dropsOnlyRepeatedAlternativesThatFinishedBeforeTheSpeech() {
        assertEquals("Orion.", nameAfterSilentRepetitions(repeated, pieces, timing, speech))
        for (text in listOf("Oriental.", "Oriental Orion.", "Não não Orion.", "Orion, que horas são?")) {
            assertEquals(text, nameAfterSilentRepetitions(text, pieces, timing, speech))
        }
        assertEquals(repeated, nameAfterSilentRepetitions(repeated, pieces, timing, FloatArray(16_000) { .03f }))
    }

    @Test fun requiresTwoDistinctVoicedPiecesInTheFinalName() {
        val duringQuiet = timing.copyOf().apply {
            this[7] = .08f
            this[8] = .08f
            this[9] = .08f
            this[10] = .08f
        }
        assertEquals(repeated, nameAfterSilentRepetitions(repeated, pieces, duringQuiet, speech))
        assertEquals(repeated, nameAfterSilentRepetitions(repeated, pieces, timing, FloatArray(16_000)))
        val clipped = FloatArray(16_000) { if (it in 5_120 until 7_200) .03f else 0f }
        assertEquals(repeated, nameAfterSilentRepetitions(repeated, pieces, timing, clipped))
    }

    @Test fun unusableTimestampsAndDifferentWordPiecesPreserveTheTranscript() {
        for (bad in listOf(timing.copyOf(3), timing.copyOf().apply { this[2] = Float.NaN },
            timing.copyOf().apply { this[7] = .31f; this[6] = .40f })) {
            assertEquals(repeated, nameAfterSilentRepetitions(repeated, pieces, bad, speech))
        }
        val other = pieces.copyOf().also { it[10] = "um" }
        assertEquals(repeated, nameAfterSilentRepetitions(repeated, other, timing, speech))
    }
}
