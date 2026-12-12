package network.orion.voice.service

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrionPortugueseVoiceTest {
    private val brazil = Locale.forLanguageTag("pt-BR")
    private fun voice(name: String, quality: Int, locale: Locale = brazil, installed: Boolean = true) =
        OrionTtsVoice(name, locale, quality, installed)

    @Test fun expandsTimesAndKeepsQuestionIntonationAndSentenceBreaks() {
        assertEquals("Sua reunião é às dez e meia. Quer um aviso às 9 horas?",
            orionSpokenText("Sua reunião é às 10h30.\nQuer um aviso às 09:00?"))
        assertEquals("Uma pausa! Às duas horas e um minuto.", orionSpokenText("Uma pausa! Às 2:01"))
        assertEquals("item17h42b e 25:99.", orionSpokenText("item17h42b e 25:99"))
        assertEquals("Às duas e meia da tarde ou às nove e meia da noite?",
            orionSpokenText("Às 14h30 ou às 21h30?"))
        assertEquals("Dura duas horas e meia.", orionSpokenText("Dura 2h30."))
        assertEquals("Às 0 horas e 30 minutos.", orionSpokenText("Às 00:30."))
        assertEquals("Órion está ouvindo.", orionSpokenText("O.R.I.O.N. está ouvindo."))
        assertEquals("Quer um aviso às dez e meia?", orionSpokenText("Quer um aviso\nàs 10h30?"))
        assertEquals("Leite. Pão.", orionSpokenText("- Leite\n- Pão"))
    }

    @Test fun preservesNoonMidnightAndTheDifferenceBetweenDaysAndDurations() {
        assertEquals("Às 0 horas e às doze e meia.", orionSpokenText("Às 00:00 e às 12h30"))
        assertEquals("Em 24 horas. Às 24 horas.", orionSpokenText("Em 24h. Às 24:00."))
        assertEquals("Às 24:30.", orionSpokenText("Às 24:30."))
        assertEquals("Às duas e meia da tarde.", orionSpokenText("Às 14h30 da tarde."))
        assertEquals("Duração de 14 horas e meia.", orionSpokenText("Duração de 14h30."))
    }

    @Test fun readsCivilReminderTimesInConversationalPortuguese() {
        assertEquals("Vou te lembrar hoje às seis e vinte da tarde de ir ao mercado.",
            orionSpokenText("Vou te lembrar hoje às 18:20 de ir ao mercado."))
        assertEquals("Às nove e cinquenta da manhã?", orionSpokenText("Às 09:50?"))
        assertEquals("Dura 18 horas e 20 minutos.", orionSpokenText("Dura 18h20."))
    }

    @Test fun preferenceAndStableQualityRankingApplyToEveryNewEngineInstance() {
        val voices = listOf(voice("br-b", 400), voice("br-a", 400), voice("preferred", 200),
            voice("download", 500, installed = false), voice("international", 500, Locale.US))
        for (ordering in listOf(voices, voices.reversed())) {
            assertEquals("preferred", orionPortugueseVoice(ordering, "preferred"))
            assertEquals("br-a", orionPortugueseVoice(ordering, null))
            assertEquals("br-a", orionPortugueseVoice(ordering, "download"))
        }
    }

    @Test fun brazilianVoiceTakesPriorityAndMissingLocalPortugueseFallsBackToText() {
        val pt = voice("portugal", 500, Locale.forLanguageTag("pt-PT"))
        assertEquals("br", orionPortugueseVoice(listOf(pt, voice("br", 200)), pt.name))
        assertEquals(pt.name, orionPortugueseVoice(listOf(pt), null))
        assertNull(orionPortugueseVoice(listOf(voice("needs-network", 500, installed = false)), null))
    }
}
