package network.orion.voice.service

import org.junit.Assert.*
import org.junit.Test

class OrionClockReadingTest {
    private val pcm = floatArrayOf(0f, 1f, 0f, -1f)
    private val original = "Tem uma reunião, 12h30."

    @Test fun acceptsAnHourSpokenInBothAcousticReadings() {
        val audio = mutableListOf<FloatArray>()
        val heard = "Tem uma reunião, duas e meia."
        assertEquals(heard, rereadNumericHalfHour(original, pcm) { audio.add(it.copyOf()); heard })
        assertArrayEquals(floatArrayOf(.25f, .5f, 0f, -.5f), audio[0], 0f)
        assertTrue(audio[1].size > pcm.size)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f, -1f), pcm, 0f)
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
