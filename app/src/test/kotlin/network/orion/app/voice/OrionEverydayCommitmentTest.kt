package network.orion.app.voice

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OrionEverydayCommitmentTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val sunday = Instant.parse("2026-11-29T13:37:00Z")
    private val seven = Instant.parse("2026-11-29T22:00:00Z")
    private val id = UUID.fromString("bcd674bb-c387-448a-9747-ba1449273cc5")

    @Test fun meetingWordOrderParticipantAndWeekdaySurviveReview() {
        for (phrase in listOf(
            "Tenho uma reunião com a Ana amanhã às 19h.",
            "Amanhã, tenho reunião às 19h com a Ana.",
            "Minha reunião com a Ana é amanhã às sete da noite.",
            "Tenho reunião na segunda-feira com a Ana às 19h.",
        )) {
            val meeting = OrionAmbientCommitment.parseForReview(phrase, sunday, zone)
            assertNotNull(phrase, meeting)
            val draft = meeting!!.prepareReview(id, id, sunday)
            assertEquals(phrase, "Reunião com a Ana às 19h", draft.title)
            assertEquals(phrase, seven.plusSeconds(86400 - 3600), draft.scheduledAt)
        }
    }

    @Test fun proposalsRespectTheDifferenceBetweenAnEventAndAnExplicitAlarmTime() {
        for (phrase in listOf("Tenho reunião às 19h.", "Reunião às 19h", "Minha reunião é hoje às dezenove horas.")) {
            val meeting = ready(phrase)
            assertEquals(seven, meeting.startsAt)
            assertEquals(seven.minusSeconds(3600), meeting.interactiveReminderAt(sunday))
            assertEquals("Reunião às 19h", meeting.interactiveReminderTitle(sunday))
            assertEquals(seven, meeting.interactiveReminderAt(seven.minusSeconds(900)))
        }
        val direct = ready("Me lembre da reunião às 19h.")
        assertEquals(seven, direct.interactiveReminderAt(sunday))
        assertNull(OrionAmbientCommitment.parseForReview("Reunião às 19h", sunday, zone))
        assertNull(OrionAmbientCommitment.parse("Me lembre da reunião hoje às 19h", sunday, zone))
    }

    @Test fun onlyAnExplicitSelfCorrectionReplacesTheTime() {
        val meeting = ready("Tenho reunião hoje às 18h, quer dizer, às 19h.")
        assertEquals(seven, meeting.startsAt)
        assertEquals(seven.minusSeconds(3600), meeting.interactiveReminderAt(sunday))
        assertSame(OrionCommitmentInterpretation.Unrecognized, interpret("Tenho reunião às 18h ou às 19h."))
    }

    @Test fun groceryAfterWorkNeedsTheUsersWorkEndAndKeepsItsDate() {
        for (phrase in listOf("Preciso ir ao mercado depois do trabalho.", "Tenho que passar no mercado após o expediente.")) {
            val followup = interpret(phrase) as OrionCommitmentInterpretation.NeedsTime
            assertTrue(followup.question.contains("trabalho"))
            assertNull(OrionAmbientCommitment.parseForReview(phrase, sunday, zone))
            for (answer in listOf("18h30", "Saio às 18:30.", "às seis e meia da tarde")) {
                val grocery = checkNotNull(followup.resolve(answer, sunday.plusSeconds(2)))
                assertEquals("Ir ao mercado", grocery.title)
                assertEquals(Instant.parse("2026-11-29T21:30:00Z"), grocery.interactiveReminderAt(sunday))
            }
            for (answer in listOf("não sei", "18h ou 19h", "18h?", "ontem às 18h", "5h", "às 25h")) {
                assertNull(answer, followup.resolve(answer, sunday.plusSeconds(2)))
            }
            assertNull(followup.resolve("18h", sunday.plusSeconds(86400)))
        }
    }

    @Test fun explicitDepartureOrKnownWorkEndCanResolveTheGroceryTrip() {
        val end = LocalTime.of(17, 45)
        val expected = Instant.parse("2026-11-29T20:45:00Z")
        val result = OrionAmbientCommitment.interpretForReview("Preciso ir ao mercado depois do trabalho", sunday, zone, end)
        assertEquals(expected, (result as OrionCommitmentInterpretation.Ready).commitment.startsAt)
        for (phrase in listOf("Preciso ir ao mercado às 17h45", "Vou passar no mercado hoje às 17:45",
            "Preciso ir ao mercado depois do trabalho, saio às 17h45.")) {
            val grocery = ready(phrase)
            assertEquals(expected, grocery.interactiveReminderAt(sunday))
            assertEquals("Ir ao mercado", grocery.interactiveReminderTitle(sunday))
        }
    }

    @Test fun onlyAnAffirmativePersonalStatementProducesAnActionableInterpretation() {
        for (phrase in listOf("Não tenho reunião às 19h.", "Se eu tiver reunião às 19h, te aviso.",
            "Talvez eu vá ao mercado depois do trabalho.", "João tem reunião amanhã às 19h.",
            "Ela disse: “Tenho reunião amanhã às 19h”.", "Tenho reunião com a Ana às 19h, se ela puder.",
            "Minha reunião às 19h foi cancelada.", "Tenho uma reunião cancelada amanhã às 19h.",
            "A Ana precisa ir ao mercado depois do trabalho.", "Preciso ir ao mercado depois do trabalho?",
            "Preciso ir ao mercado depois do trabalho ou amanhã.", "Tenho reunião hoje amanhã às 19h.",
            "Tenho reunião às 18h às 19h.", "Tenho reunião às 19h amanhã com a Ana cancelada.",
            "Tenho reunião às 24h.", "Tenho reunião às 9h.", "Preciso ir ao mercado às 18h ou às 19h.")) {
            assertSame(phrase, OrionCommitmentInterpretation.Unrecognized, interpret(phrase))
        }
    }

    @Test fun aFollowupRequiresAnUnambiguousFutureInstantEvenWhenClocksChange() {
        val newYork = ZoneId.of("America/New_York")
        for ((date, answer) in listOf("2026-03-07T17:00:00Z" to "2h30", "2026-10-31T16:00:00Z" to "1h30")) {
            val captured = Instant.parse(date)
            val pending = OrionAmbientCommitment.interpretForReview(
                "Amanhã preciso ir ao mercado depois do trabalho", captured, newYork,
            ) as OrionCommitmentInterpretation.NeedsTime
            assertNull(pending.resolve(answer, captured.plusSeconds(3)))
        }
    }

    @Test fun schoolPickupAndPharmacyUseTheRequestedActionAndTime() {
        val errands = listOf(
            Triple("Preciso buscar minha filha na escola amanhã às 17h.", "Buscar minha filha na escola", "2026-11-30T20:00:00Z"),
            Triple("Amanhã vou buscar meu filho na escola às cinco da tarde.", "Buscar meu filho na escola", "2026-11-30T20:00:00Z"),
            Triple("Tenho que passar na farmácia hoje às 18h.", "Passar na farmácia", "2026-11-29T21:00:00Z"),
        )
        for ((text, title, at) in errands) {
            val reminder = ready(text)
            assertEquals(title, reminder.interactiveReminderTitle(sunday))
            assertEquals(Instant.parse(at), reminder.interactiveReminderAt(sunday))
            assertNull(OrionAmbientCommitment.parse(text, sunday, zone))
        }
        for (text in listOf("Meu vizinho precisa buscar minha filha na escola amanhã às 17h.",
            "Não preciso buscar meu filho na escola às 18h.", "Se eu passar na farmácia às 18h, aviso.",
            "Tenho que passar na farmácia hoje às 18h ou às 19h.")) {
            assertSame(text, OrionCommitmentInterpretation.Unrecognized, interpret(text))
        }
    }

    @Test fun aWorkDepartureAnswerCannotSetTheTimeOfAnUnrelatedAppointment() {
        val followup = interpret("Tenho uma consulta amanhã.") as OrionCommitmentInterpretation.NeedsTime
        assertNull(followup.resolve("Saio do trabalho às 19h.", sunday.plusSeconds(1)))
        val appointment = checkNotNull(followup.resolve("às 19h", sunday.plusSeconds(1)))
        assertEquals("Consulta às 19h", appointment.interactiveReminderTitle(sunday))
        val halfPast = ready("Minha consulta às cinco e meia da tarde.")
        assertEquals(Instant.parse("2026-11-29T20:30:00Z"), halfPast.startsAt)
    }

    @Test fun personalMeetingVerbsComposeWithParticipantTopicAndFrontedTime() {
        for ((phrase, title) in listOf(
            "Às sete da noite, amanhã eu me reúno com o Pedro." to "Reunião com o Pedro",
            "Me reúno com a Bia amanhã às 19h." to "Reunião com a Bia",
            "Amanhã às 19h tenho uma reunião com o time." to "Reunião com o time",
            "Minha consulta ficou para amanhã às 19h." to "Consulta",
            "Minha reunião com a Bia ficou para amanhã às 19h." to "Reunião com a Bia",
            "Participo de uma reunião de orçamento amanhã às 19h." to "Reunião de orçamento",
            "Amanhã participo da reunião de projeto com a Bia às 19h." to "Reunião de projeto com a Bia",
            "Combinei com Pedro, vamos nos reunir amanhã às 19h." to "Reunião com Pedro",
            "Acertei com a Bia: vamos nos reunir amanhã às 19h." to "Reunião com a Bia",
        )) {
            val meeting = ready(phrase)
            assertEquals(phrase, title, meeting.title)
            assertEquals(phrase, seven.plusSeconds(86_400), meeting.startsAt)
            assertNull(phrase, OrionAmbientCommitment.parse(phrase, sunday, zone))
        }
    }

    @Test fun quotedConditionalAndContradictoryMeetingVerbsDoNotProposeAnything() {
        for (phrase in listOf(
            "Se eu me reúno com Pedro amanhã às 19h, ainda não sei.",
            "Amanhã às 19h a Ana se reúne com a equipe.",
            "Minha reunião ficou para amanhã às 19h se a Ana confirmar.",
            "Amanhã às 19h, talvez eu participe da reunião de planejamento.",
            "A Bia disse: fechei com Pedro: vamos nos reunir amanhã às 19h.",
            "Amanhã, às 19h, eu me reúno com a Ana às 20h.",
            "Fechei com Pedro: vamos nos reunir com a Ana amanhã às 19h.",
        )) assertSame(phrase, OrionCommitmentInterpretation.Unrecognized, interpret(phrase))
    }

    private fun interpret(text: String) = OrionAmbientCommitment.interpretForReview(text, sunday, zone)
    private fun ready(text: String) = checkNotNull((interpret(text) as? OrionCommitmentInterpretation.Ready)?.commitment) { text }
}
