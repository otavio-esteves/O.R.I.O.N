package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import org.junit.Assert.*
import org.junit.Test

class OrionSpokenTimeRepairTest {
    private val clock = TestTimeSource()
    private val dialogue = OrionReminderDialogue(clock)
    private val now = Instant.parse("2026-11-29T13:00:00Z")
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val errand = "Preciso ir ao mercado depois do trabalho."
    private val heard = "Saiam às seis e meia da tarde."
    private fun speak(text: String) = dialogue.interpretSpoken(text, now, zone)

    @Test fun imperfectTranscriptNeedsExplicitAssentToTheExactErrandAndTime() {
        assertTrue(speak(errand) is OrionReminderQuestion)
        val prompt = (speak(heard) as OrionReminderQuestion).question
        assertTrue(prompt.contains("mercado") && prompt.contains("29/11") && prompt.contains("18:30"))
        val draft = speak("Sim, é esse horário.") as OrionSpokenReminder
        assertEquals("Ir ao mercado", draft.title)
        assertEquals(Instant.parse("2026-11-29T21:30:00Z"), draft.civilTime?.toInstant())
        assertNull(speak("Sim."))
        speak(errand)
        speak(heard)
        assertSame(OrionReminderTimeDeclined, speak("Não, outro horário."))
        assertNull(speak("Sim."))
        speak(errand)
        assertTrue(speak("Sair às 18h30.") is OrionReminderQuestion)
        assertEquals(draft, speak("Sim."))
    }

    @Test fun askingForAnotherTimeDeclinesOnlyThePendingSpokenOffer() {
        for (answer in listOf("Então, outro horário.", "Outro horário.")) {
            assertNull(answer, speak(answer))
            speak(errand)
            speak(heard)
            assertSame(answer, OrionReminderTimeDeclined, speak(answer))
            assertNull(speak("Sim."))
            speak(errand)
            speak(heard)
            assertNull(answer, dialogue.interpret(answer, now, zone))
        }
        for (answer in listOf("Ela prefere outro horário.", "Outro horário às 19h.", "Então, sim, outro horário.")) {
            speak(errand)
            speak(heard)
            assertNull(answer, speak(answer))
            assertNull(speak("Sim."))
        }
    }

    @Test fun theQuestionAndItsCandidateExpireTogetherOrWhenTheConversationMovesOn() {
        speak(errand)
        clock += 4.minutes
        speak(heard)
        clock += 1.minutes
        assertNull(speak("Sim."))
        for (answer in listOf("Sim, mas às 19h.", "18h ou 20h", "Ele disse que sim", "Como está a bateria?")) {
            speak(errand)
            speak(heard)
            assertNull(answer, speak(answer))
            assertNull(speak("Sim."))
        }
        speak(errand)
        speak(heard)
        assertNull(dialogue.interpretSpoken("Sim.", Instant.parse("2026-11-29T22:00:00Z"), zone))
    }

    @Test fun writtenAmbientAndUnrelatedVoiceTurnsCannotUseTheRepair() {
        assertNull(speak(heard))
        assertNull(OrionAmbientCommitment.parseForReview(heard, now, zone))
        dialogue.interpret(errand, now, zone)
        assertNull(dialogue.interpret(heard, now, zone))
        assertNull(dialogue.interpret("Sim.", now, zone))
        speak(errand)
        speak(heard)
        assertNull(dialogue.interpret("Sim.", now, zone))
        speak("Tenho uma consulta amanhã")
        assertNull(speak(heard))
        for (text in listOf("Eles saem às seis e meia da tarde.", "Ana, saiam às 18h.", "Ela vai sair às 18h.", "Sair com eles às 18h.",
            "Não saiam às 18h.", "Saiam às 18h ou às 19h.", "Saiam às 18h?", "Ele disse: saiam às 18h.")) {
            speak(errand)
            assertNull(text, speak(text))
            assertNull(speak("Sim."))
        }
    }
}
