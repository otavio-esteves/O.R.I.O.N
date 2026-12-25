package network.orion.voice.service

import org.junit.Assert.*
import org.junit.Test

class OrionClockReadingTest {
    private val pcm = floatArrayOf(0f, 1f, 0f, -1f)
    private val original = "Tem uma reunião, 12h30."

    @Test fun recoversLostNegationAndQuestionOnlyFromTwoAcousticReadings() {
        val statement = "Tem uma reunião duas e meia."
        val question = "Tem uma reunião duas e meia?"
        for ((first, other) in listOf(
            "Então, tem uma reunião, duas e meia." to "Não tem uma reunião duas e meia.",
            "Então crie uma tarefa para hoje." to "Não crie uma tarefa para hoje.",
            "Crie um lembrete às 12h30." to "Não crie um lembrete às 12h30.",
            "Me lembre de sair às nove." to "Me lembre de sair às nove?",
            statement to question,
        )) {
            val audio = mutableListOf<FloatArray>()
            assertEquals(other, rereadShortStatement(first, pcm) {
                audio.add(it)
                if (audio.size == 1) other else other.replace("reunião ", "reunião, ")
            })
            assertEquals(pcm.size + 3200, audio.first().size)
            assertEquals(2, audio.size)
            assertTrue(audio.all { samples -> samples.all { it == 0f } })
            assertArrayEquals(floatArrayOf(0f, 1f, 0f, -1f), pcm, 0f)
        }
    }

    @Test fun neverAssertsTheOppositeOrSubstitutesAChangedArgument() {
        for (first in listOf("Não tenho reunião duas e meia.", "Tem reunião amanhã?", "Orion.", "Bateria.")) {
            assertNull(rereadShortStatement(first, pcm) { error("Unexpected reread") })
        }
        val first = "Tenho uma reunião às onze e meia."
        assertNull(rereadShortStatement(first, pcm) { first })
        for (other in listOf(first, null, "Tenho uma reunião às doze e meia?")) {
            val readings = listOf("Tenho uma reunião às onze e meia?", other).iterator()
            assertThrows(OrionUncertainSpeech::class.java) {
                optionalRecognition { rereadShortStatement(first, pcm) { readings.next() } }
            }
        }
    }

    @Test fun acceptsAnHourSpokenInBothAcousticReadings() {
        val audio = mutableListOf<FloatArray>()
        val heard = "Tem uma reunião, duas e meia."
        assertEquals(heard, rereadNumericHalfHour(original, pcm) { audio.add(it.copyOf()); heard })
        assertArrayEquals(floatArrayOf(.25f, .5f, 0f, -.5f), audio[0], 0f)
        assertTrue(audio[1].size > pcm.size)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f, -1f), pcm, 0f)
    }

    @Test fun checksTheSameHourAcrossDigitalAndSpokenFormats() {
        val revised = "Tem uma reunião, 2h30."
        val readings = listOf(revised, "Tem uma reunião duas e meia.").iterator()
        assertEquals(revised, rereadNumericHalfHour(original, pcm) { readings.next() })
        assertThrows(OrionUncertainClock::class.java) {
            val uncertain = listOf(revised, original).iterator()
            rereadNumericHalfHour(original, pcm) { uncertain.next() }
        }
    }

    @Test fun keepsTheClockIfTheOtherReadingDisagreesOrChangesTheRestOfTheUtterance() {
        for (control in listOf("Tem uma reunião doze e meia.", "Não tem uma reunião duas e meia.",
            "Tem uma reunião duas e meia?", "Tem uma reunião duas e meia amanhã.", null)) {
            assertNull(rereadNumericHalfHour(original, pcm) { control })
        }
    }

    @Test fun requiresTheUserToRepeatIfTwoReadingsDisagreeOnTheClock() {
        for (last in listOf("Tem uma reunião quatro e meia.", "Tem uma reunião do 12h30.", null)) {
            val readings = listOf("Tem uma reunião duas e meia.", last).iterator()
            assertThrows(OrionUncertainClock::class.java) {
                optionalRecognition { rereadNumericHalfHour(original, pcm) { readings.next() } }
            }
        }
        for (prefix in listOf("", "Não tenho reunião ", "Crie uma tarefa ", "Maria tem reunião ")) {
            val readings = listOf("${prefix}duas e meia?", "${prefix}doze e meia?").iterator()
            assertThrows(OrionUncertainClock::class.java) {
                rereadNumericHalfHour("${prefix}12h30?", pcm) { readings.next() }
            }
        }
    }

    @Test fun preservesAnExplicitAfternoonOrDifferentMinuteAndSkipsUnrelatedSpeech() {
        for (control in listOf("Reunião 14h30.", "Reunião 12h45.", "São quatro e meia.", "Orion.")) {
            assertNull(rereadNumericHalfHour(control, pcm) { error("Unexpected reread for $control") })
        }
        assertNull(rereadNumericHalfHour("Reunião 4h30.", pcm) { "Reunião quatro e meia." })
    }
}
