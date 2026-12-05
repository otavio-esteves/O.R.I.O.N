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
        for (phrase in listOf("Tenho reunião às 19h.", "Minha reunião é hoje às dezenove horas.")) {
            val meeting = ready(phrase)
            assertEquals(seven, meeting.startsAt)
            assertEquals(seven.minusSeconds(600), meeting.interactiveReminderAt(sunday))
            assertEquals("Reunião às 19h", meeting.interactiveReminderTitle(sunday))
            assertEquals(seven, meeting.interactiveReminderAt(seven.minusSeconds(300)))
        }
        val direct = ready("Me lembre da reunião às 19h.")
        assertEquals(seven, direct.interactiveReminderAt(sunday))
        assertNull(OrionAmbientCommitment.parseForReview("Reunião às 19h", sunday, zone))
        assertNull(OrionAmbientCommitment.parse("Me lembre da reunião hoje às 19h", sunday, zone))
    }

    @Test fun colloquialPersonalMeetingSchedulesOnlyFromAnActiveDeclaration() {
        val phrase = "Cara tenho uma reunião às onze e meia"
        val before = Instant.parse("2026-11-29T13:00:00Z")
        val event = Instant.parse("2026-11-29T14:30:00Z")
        for (text in listOf(phrase, "Cara, eu tenho uma reunião às 11:30.", "Cara! Tenho uma reunião. Às onze e meia.")) {
            val draft = OrionReminderDialogue().interpretSpoken(text, before, zone) as OrionSpokenReminder
            assertEquals(text, event, draft.automaticReminder?.startsAt)
            assertEquals(text, event.minusSeconds(600), draft.civilTime?.toInstant())
        }
        val tonight = OrionReminderDialogue().interpretSpoken(phrase, seven, zone) as OrionSpokenReminder
        assertEquals(event.plusSeconds(12 * 3600), tonight.automaticReminder?.startsAt)
        for (clock in listOf("às 11:30", "11h30")) {
            val tomorrow = OrionReminderDialogue().interpret("Tenho reunião $clock", seven, zone) as OrionSpokenReminder
            assertEquals(clock, event.plusSeconds(86400), tomorrow.automaticReminder?.startsAt)
            val spoken = OrionReminderDialogue().interpretSpoken("Tenho reunião $clock", seven, zone) as OrionSpokenReminder
            assertEquals(clock, event.plusSeconds(12 * 3600), spoken.automaticReminder?.startsAt)
        }
        val nextMorning = OrionReminderDialogue().interpretSpoken("Tenho reunião às onze e meia da manhã", seven, zone) as OrionSpokenReminder
        assertEquals(event.plusSeconds(86400), nextMorning.automaticReminder?.startsAt)
        for (text in listOf("Cara, não tenho reunião às onze e meia.", "Cara, ele tem reunião às onze e meia.",
            "Cara, tenho uma reunião às onze e meia?", "Tem uma reunião às onze e meia.", "Reunião às onze e meia")) {
            val result = OrionReminderDialogue().interpretSpoken(text, before, zone) as? OrionSpokenReminder
            assertNull(text, result?.automaticReminder)
        }
        assertNull(OrionAmbientCommitment.parseForReview(phrase, before, zone)?.interactiveLeadMinutes)
        assertNull(OrionAmbientCommitment.parse(phrase, before, zone))
    }

    @Test fun spokenHalfHoursAndTheirUnpaddedAsrNumbersUseTheSameNextOccurrence() {
        val afternoon = Instant.parse("2026-12-04T15:01:00Z").atZone(zone) // 12:01 local
        val hours = listOf("uma", "duas", "três", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
        for ((index, number) in hours.withIndex()) {
            val hour = index + 1
            val event = afternoon.withHour(12 + hour % 12).withMinute(30).toInstant()
            for (clock in listOf("$number e meia", "${hour}h30", "$hour:30")) {
                val turn = OrionReminderDialogue().interpretSpoken("Tenho uma reunião $clock", afternoon.toInstant(), zone) as OrionSpokenReminder
                assertEquals(clock, event, turn.automaticReminder?.startsAt)
                assertEquals(clock, event.minusSeconds(600), turn.civilTime?.toInstant())
            }
        }
        for (clock in listOf("04h30", "04:30", "quatro e meia da manhã")) {
            val turn = OrionReminderDialogue().interpretSpoken("Tenho uma reunião $clock", afternoon.toInstant(), zone) as OrionSpokenReminder
            assertEquals(clock, afternoon.plusDays(1).withHour(4).withMinute(30).toInstant(), turn.automaticReminder?.startsAt)
        }
    }

    @Test fun bareHalfPastInAnActiveMeetingUsesTheNextMorningOrAfternoonOccurrence() {
        val phrase = "Tenho uma reunião duas e meia"
        val morning = Instant.parse("2026-11-29T12:00:00Z") // 09:00 local
        val evening = Instant.parse("2026-11-30T02:00:00Z") // 23:00 local
        for ((now, event) in listOf(morning to "2026-11-29T17:30:00Z", evening to "2026-11-30T05:30:00Z")) {
            val commitment = (OrionReminderDialogue().interpretSpoken(phrase, now, zone) as OrionSpokenReminder).automaticReminder!!
            assertEquals(Instant.parse(event), commitment.startsAt)
            assertEquals(Instant.parse(event).minusSeconds(600), commitment.interactiveReminderAt(now))
        }
        for (text in listOf("Tenho reunião 2 e meia.", "Tenho uma reunião, duas e meia da tarde.",
            "Tenho reunião às 2 e meia.", "Às duas e meia, tenho reunião.", "Tenho reunião às duas e meia.",
            "Tenho reunião duas e meia, quer dizer, às 14:30.")) {
            val commitment = (OrionReminderDialogue().interpretSpoken(text, morning, zone) as OrionSpokenReminder).automaticReminder
            assertEquals(text, Instant.parse("2026-11-29T17:30:00Z"), commitment?.startsAt)
        }
        for (text in listOf("Não tenho reunião duas e meia.", "Se eu tiver reunião duas e meia.",
            "Ela disse: tenho reunião duas e meia.", "Tenho reunião duas e meia?",
            "Tenho reunião duas e meia ou três e meia.", "Tenho reunião duas e meia horas de duração.",
            "Tenho reunião duas horas e meia.", "Tenho reunião duas horas.", "Tenho reunião duas.")) {
            assertNull(text, (OrionReminderDialogue().interpretSpoken(text, morning, zone) as? OrionSpokenReminder)?.automaticReminder)
        }
        assertNull(OrionAmbientCommitment.parse(phrase, morning, zone))
        assertNull(OrionAmbientCommitment.parseForReview(phrase, morning, zone))
    }

    @Test fun ambiguousSpokenOwnershipAsksOnceAndCannotCreateOnItsOwn() {
        val dialogue = OrionReminderDialogue()
        val ambiguous = "Cara, tem uma reunião às onze e meia."
        val question = dialogue.interpretSpoken(ambiguous, sunday, zone) as OrionReminderQuestion
        assertTrue(question.question.contains("11:30"))
        val decline = dialogue.fork()
        assertSame(OrionReminderTimeDeclined, decline.interpretSpoken("Não.", sunday, zone))
        assertNull(decline.interpretSpoken("Sim", sunday, zone))
        val answered = dialogue.interpretSpoken("Sim.", sunday, zone) as OrionSpokenReminder
        assertEquals(10, answered.automaticReminder?.interactiveLeadMinutes)
        assertNull(dialogue.interpretSpoken("Sim", sunday, zone))
    }

    @Test fun onlyAnExplicitSelfCorrectionReplacesTheTime() {
        val meeting = ready("Tenho reunião hoje às 18h, quer dizer, às 19h.")
        assertEquals(seven, meeting.startsAt)
        assertEquals(seven.minusSeconds(600), meeting.interactiveReminderAt(sunday))
        assertSame(OrionCommitmentInterpretation.Unrecognized, interpret("Tenho reunião às 18h ou às 19h."))
    }

    @Test fun groceryAfterWorkNeedsTheUsersWorkEndAndKeepsItsDate() {
        for (phrase in listOf("Preciso ir ao mercado depois do trabalho.", "Devo ir ao mercado após o trabalho.", "Na volta do trabalho, vou passar no mercado.", "Tenho que passar no mercado após o expediente.")) {
            val followup = interpret(phrase) as OrionCommitmentInterpretation.NeedsTime
            assertTrue(followup.question.contains("trabalho"))
            assertNull(OrionAmbientCommitment.parseForReview(phrase, sunday, zone))
            for (answer in listOf("18h30", "Saio às 18:30.", "às seis e meia da tarde", "Saio às seis, quer dizer, às seis e meia da tarde")) {
                val grocery = checkNotNull(followup.resolve(answer, sunday.plusSeconds(2)))
                assertEquals("Ir ao mercado", grocery.title)
                assertEquals(Instant.parse("2026-11-29T21:20:00Z"), grocery.interactiveReminderAt(sunday))
            }
            for (answer in listOf("não sei", "18h ou 19h", "18h?", "ontem às 18h", "5h", "às 25h")) {
                assertNull(answer, followup.resolve(answer, sunday.plusSeconds(2)))
            }
            assertNull(followup.resolve("18h", sunday.plusSeconds(86400)))
        }
    }

    @Test fun workdayLeadIsBoundToThePersonalErrandAndCanBeSpecifiedOnEitherTurn() {
        val request = "Preciso passar no banco depois do trabalho, para pagar o aluguel"
        val time = interpret(request) as OrionCommitmentInterpretation.NeedsTime
        val notice = checkNotNull(time.resolve("Saio às 18h30, me avisa quinze minutos antes.", sunday))
        assertEquals("Passar no banco para pagar o aluguel", notice.title)
        assertEquals(Instant.parse("2026-11-29T21:15:00Z"), notice.interactiveReminderAt(sunday))
        val exact = ready("Devo ir ao mercado após o trabalho, saio às 18h30, me avise 12 minutos antes.")
        assertEquals(12, exact.interactiveLeadMinutes)
        assertEquals(Instant.parse("2026-11-29T21:18:00Z"), exact.interactiveReminderAt(sunday))
        assertNull(OrionAmbientCommitment.parseForReview(request, sunday, zone))
        assertSame(OrionCommitmentInterpretation.Unrecognized, interpret("Ela deve ir ao banco depois do trabalho"))
        assertSame(OrionCommitmentInterpretation.Unrecognized, interpret("Se eu for ao mercado depois do trabalho"))
    }

    @Test fun explicitDepartureOrKnownWorkEndCanResolveTheGroceryTrip() {
        val end = LocalTime.of(17, 45)
        val expected = Instant.parse("2026-11-29T20:45:00Z")
        val result = OrionAmbientCommitment.interpretForReview("Preciso ir ao mercado depois do trabalho", sunday, zone, end)
        assertEquals(expected, (result as OrionCommitmentInterpretation.Ready).commitment.startsAt)
        for (phrase in listOf("Preciso ir ao mercado às 17h45", "Vou passar no mercado hoje às 17:45",
            "Preciso ir ao mercado depois do trabalho, saio às 17h45.")) {
            val grocery = ready(phrase)
            assertEquals(if ("depois do trabalho" in phrase) expected.minusSeconds(600) else expected, grocery.interactiveReminderAt(sunday))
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
            "Tenho reunião às 24h.", "Tenho reunião hoje às 9h.", "Preciso ir ao mercado às 18h ou às 19h.")) {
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
            val ambient = OrionAmbientCommitment.parseForReview(phrase, sunday, zone)
            assertEquals(phrase, meeting, ambient)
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
        )) {
            assertSame(phrase, OrionCommitmentInterpretation.Unrecognized, interpret(phrase))
            assertNull(phrase, OrionAmbientCommitment.parseForReview(phrase, sunday, zone))
        }
    }

    private fun interpret(text: String) = OrionAmbientCommitment.interpretForReview(text, sunday, zone)
    private fun ready(text: String) = checkNotNull((interpret(text) as? OrionCommitmentInterpretation.Ready)?.commitment) { text }
}
