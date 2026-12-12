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

    @Test fun informalErrandRetainsItsPurposeAndTimeAcrossTurns() {
        val request = "Poxa, eu preciso, cara, ir ao mercado depois do trabalho!"
        assertTrue(speak(request) is OrionReminderQuestion)
        val answer = speak("Ah, saio às dezoito e cinquenta e cinco, porra.") as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-29T21:55:00Z"), answer.automaticReminder?.startsAt)
        assertNull(speak("Poxa, eu não preciso ir ao mercado depois do trabalho."))
    }

    @Test fun discourseMarkersDoNotChangeOwnershipTimeOrAuthorizeAnAnswer() {
        val phrase = "Pô, Orion, tenho uma reunião, cara, às 11:30, me avise quinze minutos antes, porra!"
        val reminder = speak(phrase) as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-29T14:15:00Z"), reminder.civilTime?.toInstant())
        assertNull(OrionAmbientCommitment.parseForReview(phrase, now, zone))
        assertTrue(speak("Caramba! Tem uma reunião, porra, às onze e meia.") is OrionReminderQuestion)
        assertNull(speak("Porra, sim."))
        assertTrue(speak("Ah, tenho uma reunião às onze e meia?") is OrionReminderQuestion)
        assertTrue(speak("Não.") is OrionReminderDeclined)
        assertNull(speak("Então, tenho uma reunião às onze e meia."))
        assertNull(speak("Não tem uma reunião duas e meia."))
        assertTrue(speak("Putz, tenho uma consulta.") is OrionReminderQuestion)
        assertTrue(speak("Ah, às quinze horas, cara.") is OrionSpokenReminder)
    }

    @Test fun aFragmentWithNoOwnerCanOnlyOfferTheAppointmentForConfirmation() {
        val fragment = "Em uma consulta amanhã ao meio-dia."
        val question = speak(fragment) as OrionReminderQuestion
        assertTrue(question.question.contains("Consulta às 12h") && question.question.contains("30/11 às 11:00"))
        assertTrue(dialogue.fork().interpretSpoken("Não.", now, zone) is OrionReminderDeclined)
        val accepted = speak("Sim.") as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-30T14:00:00Z"), accepted.civilTime?.toInstant())
        assertNull(speak("Sim."))
        assertNull(dialogue.interpret(fragment, now, zone))
        assertNull(OrionAmbientCommitment.parseForReview(fragment, now, zone))
        for (phrase in listOf("Ela estará em uma consulta amanhã ao meio-dia.", "Em uma consulta amanhã ao meio-dia?",
            "Em uma consulta da minha irmã amanhã ao meio-dia.", "Em uma consulta sem hora marcada.")) {
            assertNull(phrase, speak(phrase))
            assertNull(speak("Sim."))
        }
    }

    @Test fun aRepeatedMeetingWithAnExplicitTimeAndNoOwnerRequiresAnAnswer() {
        val phrase = "Em uma reunião às catorze horas e trinta minutos."
        val offer = speak(phrase) as OrionReminderQuestion
        assertTrue(offer.question.contains("14:30") && offer.question.contains("14:20"))
        val declined = dialogue.fork()
        assertTrue(declined.interpretSpoken("Não.", now, zone) is OrionReminderDeclined)
        assertNull(declined.interpretSpoken("Sim.", now, zone))
        val accepted = speak("Sim.") as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-29T17:30:00Z"), accepted.automaticReminder?.startsAt)
        assertEquals(Instant.parse("2026-11-29T17:20:00Z"), accepted.civilTime?.toInstant())
        assertNull(speak("Sim."))
        assertNull(dialogue.interpret(phrase, now, zone))
        assertNull(OrionAmbientCommitment.parseForReview(phrase, now, zone))
        for (control in listOf("Em uma reunião às catorze horas e trinta minutos?",
            "Não estou em uma reunião às catorze horas.", "Minha irmã está em uma reunião às catorze horas.",
            "Em uma reunião da minha irmã às catorze horas.")) {
            assertNull(control, speak(control))
            assertNull(speak("Sim."))
        }
    }

    @Test fun malformedMeetingTimesRequestTheClockAndPreserveOwnershipAndDate() {
        for (malformed in listOf("4h6", "4:6", "4h76", "24h30")) {
            val turn = speak("Tem uma reunião $malformed.") as OrionReminderQuestion
            assertTrue(turn.question.contains("horário"))
            assertNull(dialogue.fork().interpretSpoken("Sim.", now, zone))
            val question = (speak("Quatro e meia.") as OrionReminderQuestion).question
            assertTrue(question.contains("sua reunião") && question.contains("29/11 às 16:30") && question.contains("16:20"))
            assertNull(dialogue.fork().interpret("Sim.", now, zone))
            val accepted = speak("Sim.") as OrionSpokenReminder
            assertEquals(Instant.parse("2026-11-29T19:20:00Z"), accepted.civilTime?.toInstant())
            assertNull(speak("Sim."))
        }
        assertTrue(speak("Tenho uma reunião amanhã às 4h6, me avise quinze minutos antes.") is OrionReminderQuestion)
        val corrected = speak("Às 16h30.") as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-30T19:15:00Z"), corrected.civilTime?.toInstant())
        for (input in listOf("Não tenho reunião 4h6.", "Ela tem reunião 4h6.", "Tenho reunião com Ana 4h6.",
            "Se eu tiver reunião 4h6.", "Ela disse: tenho reunião 4h6.", "Tenho reunião 4h6 de duração.",
            "Tenho reunião 4h6 ou 4h30.", "Tenho reunião 4h6 às 16h.")) {
            assertNull(input, speak(input))
            assertNull(input, speak("Sim."))
        }
    }

    @Test fun aSpokenMeetingQuestionMayOfferAnAlertButOnlyANewAnswerCanScheduleIt() {
        for (input in listOf("Tenho uma reunião quatro e meia?", "Orion, tem uma reunião 4h30?")) {
            val question = (speak(input) as OrionReminderQuestion).question
            assertTrue(input, question.contains("sua reunião") && question.contains("16:30") && question.contains("16:20"))
            val declined = dialogue.fork()
            assertTrue(declined.interpretSpoken("Não.", now, zone) is OrionReminderDeclined)
            assertNull(declined.interpretSpoken("Sim.", now, zone))
            assertNull(dialogue.fork().interpretSpoken("Sim.", now, ZoneId.of("UTC")))
            assertNull(dialogue.fork().interpretSpoken("Sim, mas às 17h.", now, zone))
            assertEquals(Instant.parse("2026-11-29T19:20:00Z"), (speak("Sim.") as OrionSpokenReminder).civilTime?.toInstant())
            assertNull(speak("Sim."))
            assertNull(dialogue.interpret(input, now, zone))
        }
        for (input in listOf("Ela tem uma reunião quatro e meia?", "Não tenho reunião 4h30?", "Tenho uma reunião?",
            "Tenho reunião? Às quatro e meia?", "Tenho reunião amanhã às 16h com Ana?", "Se eu tiver reunião às 16h?")) {
            assertNull(input, speak(input))
            assertNull(input, speak("Sim."))
        }
        val period = (speak("Tem uma reunião amanhã 4h30?") as OrionReminderQuestion).question
        assertTrue(period.contains("04:30") && period.contains("16:30"))
        assertEquals(period, (speak("4h30.") as OrionReminderQuestion).question)
        assertTrue((speak("Da tarde.") as OrionReminderQuestion).question.contains("30/11 às 16:30"))
        clock += 5.minutes
        assertNull(speak("Sim."))
    }

    @Test fun aDelayedYesCannotSilentlyChangeTheOfferedNoticeTime() {
        val beforeNotice = Instant.parse("2026-11-29T19:19:59Z")
        val later = beforeNotice.plusSeconds(3)
        val question = dialogue.interpretSpoken("Tenho uma reunião quatro e meia?", beforeNotice, zone) as OrionReminderQuestion
        assertTrue(question.question.contains("16:20"))
        val updated = dialogue.interpretSpoken("Sim.", later, zone) as OrionReminderQuestion
        assertTrue(updated.question.contains("16:30") && !updated.question.contains("16:20"))
        val accepted = dialogue.interpretSpoken("Sim.", later.plusSeconds(2), zone) as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-29T19:30:00Z"), accepted.civilTime?.toInstant())
    }

    @Test fun uncertainAddressRequiresAnExplicitRequestForTheMeetingAlert() {
        for (clock in listOf("meio-dia e meia", "meio dia de meia")) {
            val phrase = "Ariel, tenho uma reunião $clock."
            val prompt = speak(phrase) as OrionReminderQuestion
            assertTrue(prompt.question.contains("Orion") && prompt.question.contains("aviso") && prompt.question.contains("29/11 às 12:30"))
            val declined = dialogue.fork()
            assertTrue(declined.interpretSpoken("Não.", now, zone) is OrionReminderDeclined)
            assertNull(declined.interpretSpoken("Sim.", now, zone))
            val reminder = speak("Sim.") as OrionSpokenReminder
            assertEquals(Instant.parse("2026-11-29T15:30:00Z"), reminder.automaticReminder?.startsAt)
            assertEquals(Instant.parse("2026-11-29T15:20:00Z"), reminder.civilTime?.toInstant())
            assertNull(dialogue.interpret(phrase, now, zone))
        }
        for (phrase in listOf("Aaron, tenho uma reunião meio-dia e meia.", "Ariel disse: tenho uma reunião meio-dia e meia.",
            "Ariel, ela tem uma reunião meio-dia e meia.", "Ariel, tenho reunião com Ana meio-dia e meia.",
            "Ariel, tem uma reunião meio-dia e meia.", "Ariel, não tenho reunião meio-dia e meia.",
            "Ariel, tenho uma reunião meio-dia e meia?", "Ela disse: Ariel, tenho uma reunião meio-dia e meia.")) {
            assertNull(phrase, speak(phrase))
            assertNull(phrase, speak("Sim."))
        }
        val namedMeeting = speak("Tenho reunião com Ariel ao meio-dia e meia.") as OrionSpokenReminder
        assertTrue(namedMeeting.title.contains("Ariel"))
        assertNull(namedMeeting.automaticReminder)
    }

    @Test fun uncertainHalfPastNoonNeedsAnAnswerAboutTheSpecificMeeting() {
        val heard = "Órion, tenho uma reunião meio dia de meia."
        val prompt = (speak(heard) as OrionReminderQuestion).question
        assertTrue(prompt.contains("reunião") && prompt.contains("29/11") && prompt.contains("12:30"))
        val declined = dialogue.fork()
        assertSame(OrionReminderTimeDeclined, declined.interpretSpoken("Não.", now, zone))
        assertNull(declined.interpretSpoken("Sim.", now, zone))
        val reminder = speak("Sim.") as OrionSpokenReminder
        assertEquals(Instant.parse("2026-11-29T15:30:00Z"), reminder.automaticReminder?.startsAt)
        assertEquals(Instant.parse("2026-11-29T15:20:00Z"), reminder.civilTime?.toInstant())
        assertNull(speak("Sim."))
        val uncertainOwner = speak("Orion, tem uma reunião meio dia de meia.") as OrionReminderQuestion
        assertEquals(prompt, uncertainOwner.question)
        assertNull(speak("Sim, mas é às 13h."))
        assertNull(speak("Sim."))
        speak(heard)
        clock += 5.minutes
        assertNull(speak("Sim."))
        for (phrase in listOf("Sim, uma reunião meio dia de meia.", "Tenho uma reunião meio dia de meia ou às 13h.",
            "Se eu tiver reunião meio dia de meia.", "Não tenho reunião meio dia de meia.",
            "A Ana tem uma reunião meio dia de meia.", "Tenho uma reunião com Ana meio dia de meia.",
            "Tenho uma reunião meio dia de meia?", "Ele disse: tenho uma reunião meio dia de meia.")) {
            assertNull(phrase, speak(phrase))
            assertNull(phrase, speak("Sim."))
        }
    }

    @Test fun clockPunctuationFromTheDecoderNeedsAnExplicitTimeContext() {
        for (answer in listOf("Por volta de umas 18h50.", "Por volta das 18,50.", "Saio às 18,50.")) {
            assertTrue(speak(errand) is OrionReminderQuestion)
            val reminder = speak(answer) as OrionSpokenReminder
            assertEquals(answer, Instant.parse("2026-11-29T21:40:00Z"), reminder.civilTime?.toInstant())
        }
        for (answer in listOf("18,50", "Custou 18,50", "Por volta de uns 18,50 reais", "Às 18,75")) {
            speak(errand)
            assertNull(answer, speak(answer))
        }
    }

    @Test fun imperfectTranscriptNeedsExplicitAssentToTheExactErrandAndTime() {
        assertTrue(speak(errand) is OrionReminderQuestion)
        val prompt = (speak(heard) as OrionReminderQuestion).question
        assertTrue(prompt.contains("mercado") && prompt.contains("29/11") && prompt.contains("18:30"))
        val draft = speak("Sim, é esse horário.") as OrionSpokenReminder
        assertEquals("Ir ao mercado", draft.title)
        assertEquals(Instant.parse("2026-11-29T21:20:00Z"), draft.civilTime?.toInstant())
        assertNull(speak("Sim."))
        speak(errand)
        speak(heard)
        assertSame(OrionReminderTimeDeclined, speak("Não, outro horário."))
        assertNull(speak("Sim."))
        speak(errand)
        assertTrue(speak("Sair às 18h30.") is OrionReminderQuestion)
        assertEquals(draft, speak("Sim."))
        assertNull(speak("Saiu às seis e meia da tarde."))
        speak(errand)
        val offer = speak("Saiu às seis e meia da tarde.") as OrionReminderQuestion
        assertTrue(offer.question.contains("mercado") && offer.question.contains("18:30"))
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
            "Não saiam às 18h.", "Saiam às 18h ou às 19h.", "Saiam às 18h?", "Ele disse: saiam às 18h.",
            "Ela saiu às seis e meia da tarde.", "Saiu às dezoito horas?")) {
            speak(errand)
            assertNull(text, speak(text))
            assertNull(speak("Sim."))
        }
    }
}
