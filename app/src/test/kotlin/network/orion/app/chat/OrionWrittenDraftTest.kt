package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import network.orion.app.voice.OrionReminderDialogue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionWrittenDraftTest {
    private val captured = Instant.parse("2026-11-28T16:47:42Z")
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")

    @Test fun onlyTheOpeningOfFreeTextRequestsIsConversational() {
        fun draft(text: String) = parseWrittenDraft(text, captured, saoPaulo)
        val content = "o cara disse porra, não hoje"
        assertEquals(content, (draft("Ah, Orion, guarde que $content") as OrionWrittenDraft.Memory).content)
        assertEquals(content, (draft("Pô, tarefa para $content") as OrionWrittenDraft.Task).title)
        assertEquals(content, (draft("Oi, timer de 3 minutos para $content") as OrionWrittenDraft.Timer).title)
        assertNull(draft("Ah, não guarde que $content"))
        assertNull(draft("Ela pediu, porra, guarde que $content"))
    }
    private fun parse(text: String) = parseWrittenDraft(text, captured, saoPaulo)

    @Test fun capturesPersonalObligationsAndSpokenTimerDurations() {
        assertEquals("comprar filtro de café", (parse("Orion, preciso comprar filtro de café.") as OrionWrittenDraft.Task).title)
        assertEquals("revisar o contrato", (parse("Tenho que revisar o contrato") as OrionWrittenDraft.Task).title)
        assertEquals("revisar o caso da Ana", (parse("Preciso revisar o caso da Ana.") as OrionWrittenDraft.Task).title)
        assertEquals("buscar a Ana", (parse("Criar tarefa: buscar a Ana") as OrionWrittenDraft.Task).title)
        val timer = parse("Coloque um timer de cinco minutos para o café.") as OrionWrittenDraft.Timer
        assertEquals(300L, timer.seconds)
        assertEquals("o café", timer.title)
        assertEquals(1800L, (parse("Inicie um timer de meia hora") as OrionWrittenDraft.Timer).seconds)
        assertEquals(1500L, (parse("Faça um timer de vinte e cinco minutos") as OrionWrittenDraft.Timer).seconds)
        for (text in listOf("Será que preciso comprar café?", "Se chover, preciso comprar um guarda-chuva.",
            "Ela precisa comprar café.", "Preciso comprar café se acabar.", "Preciso comprar o que ela disse: café.",
            "Preciso comprar pão caso a padaria esteja aberta.", "Preciso comprar pão desde que a padaria esteja aberta.",
            "Tenho que revisar o contrato a menos que ele chegue assinado.",
            "Não inicie um timer de cinco minutos.", "Timer de cinco ou dez minutos", "Timer de meia hora?")) {
            assertNull(text, parse(text))
        }
    }

    @Test fun aPersonalConsultationCanCollectItsMissingTimeBeforeScheduling() {
        val dialogue = OrionReminderDialogue()
        fun turn(text: String) = parseWrittenDraft(text, captured, saoPaulo, dialogue)
        assertTrue(turn("Tenho uma consulta amanhã.") is OrionWrittenDraft.AskTime)
        val notice = turn("Às dez da manhã.") as OrionWrittenDraft.Reminder
        assertEquals(Instant.parse("2026-11-29T12:00:00Z"), notice.requested?.civilTime?.toInstant())
        assertNull((turn("Tem uma consulta amanhã às dez.") as? OrionWrittenDraft.Reminder)?.requested)
        assertNull((turn("Minha consulta com a Ana amanhã às dez.") as? OrionWrittenDraft.Reminder)?.requested)
    }

    @Test fun aPersonalConsultationAsksForThePeriodOfAnAmbiguousTime() {
        val dialogue = OrionReminderDialogue()
        fun turn(text: String) = parseWrittenDraft(text, captured, saoPaulo, dialogue)
        for (phrase in listOf("Tenho consulta amanhã às duas.", "Tenho consulta amanhã.")) {
            val question = turn(phrase) as OrionWrittenDraft.AskTime
            val period = if ("às duas" in phrase) question else turn("Às duas.") as OrionWrittenDraft.AskTime
            assertTrue(period.question.contains("02:00") && period.question.contains("14:00"))
            val notice = turn("Da tarde.") as OrionWrittenDraft.Reminder
            assertEquals(Instant.parse("2026-11-29T16:00:00Z"), notice.requested?.civilTime?.toInstant())
        }
    }

    @Test fun colloquialMeetingSchedulesInChatAndAsksForThePeriodOnlyWhenTheDateAllowsBoth() {
        val direct = parse("Tenho uma reunião duas e meia") as OrionWrittenDraft.Reminder
        assertEquals(Instant.parse("2026-11-28T17:30:00Z"), direct.automaticReminder?.startsAt)
        assertEquals(Instant.parse("2026-11-28T17:20:00Z"), direct.civilTime?.toInstant())
        val dialogue = OrionReminderDialogue()
        fun turn(text: String) = parseWrittenDraft(text, captured, saoPaulo, dialogue)
        val phrase = "Tenho reunião amanhã duas e meia, me avise quinze minutos antes."
        val question = turn(phrase) as OrionWrittenDraft.AskTime
        assertTrue(question.question.contains("02:30") && question.question.contains("14:30"))
        assertEquals(question.question, (turn("2 e meia") as OrionWrittenDraft.AskTime).question)
        val clarified = turn("Da tarde.") as OrionWrittenDraft.Reminder
        assertEquals(Instant.parse("2026-11-29T17:30:00Z"), clarified.automaticReminder?.startsAt)
        assertEquals(Instant.parse("2026-11-29T17:15:00Z"), clarified.civilTime?.toInstant())
        assertNull(turn("Da tarde."))
        for (answer in listOf("quatorze e trinta", "14h30", "duas e meia da tarde")) {
            turn(phrase)
            assertEquals(answer, clarified.civilTime, (turn(answer) as OrionWrittenDraft.Reminder).civilTime)
        }
    }

    @Test fun localClockChangesAskForAValidTimeAndKeepTheMeetingDate() {
        val zone = ZoneId.of("America/New_York")
        for ((phrase, now) in listOf("Tenho reunião duas e meia" to "2026-03-08T05:15:00Z",
            "Tenho reunião uma e meia" to "2026-11-01T05:45:00Z")) {
            val dialogue = OrionReminderDialogue()
            val instant = Instant.parse(now)
            fun turn(text: String) = parseWrittenDraft(text, instant, zone, dialogue)
            val question = turn(phrase) as OrionWrittenDraft.AskTime
            assertTrue(phrase, question.question.contains("mudança de horário"))
            val resolved = turn("14h30") as OrionWrittenDraft.Reminder
            assertEquals(instant.atZone(zone).toLocalDate().atTime(14, 30), resolved.automaticReminder?.startsAt?.atZone(zone)?.toLocalDateTime())
        }
        val dialogue = OrionReminderDialogue()
        val instant = Instant.parse("2026-03-07T18:00:00Z")
        fun turn(text: String) = parseWrittenDraft(text, instant, zone, dialogue)
        assertTrue(turn("Tenho reunião amanhã duas e meia") is OrionWrittenDraft.AskTime)
        assertTrue((turn("da manhã") as OrionWrittenDraft.AskTime).question.contains("mudança de horário"))
        assertEquals(Instant.parse("2026-03-08T18:30:00Z"), (turn("14h30") as OrionWrittenDraft.Reminder).automaticReminder?.startsAt)
    }

    @Test fun addressingOrionSchedulesTheNextHalfPastNoonMeeting() {
        val draft = parse("Orion, tenho uma reunião meio dia e meia.") as OrionWrittenDraft.Reminder
        assertEquals(Instant.parse("2026-11-29T15:30:00Z"), draft.automaticReminder?.startsAt)
        assertEquals(Instant.parse("2026-11-29T15:20:00Z"), draft.civilTime?.toInstant())
        for (phrase in listOf("Orion, não tenho reunião meio dia e meia.", "Orion, tenho reunião meio dia e meia?",
            "Orion disse que tenho uma reunião meio dia e meia.", "Orion, tenho uma reunião meio dia de meia.")) {
            assertNull(phrase, parse(phrase))
        }
    }

    @Test fun meetingShowsBothTheEventTimeAndTheProposedAlertTime() {
        val draft = parse("Tenho uma reunião às 19h") as OrionWrittenDraft.Reminder
        assertTrue(draft.title.contains("19h"))
        assertEquals(Instant.parse("2026-11-28T21:50:00Z"), draft.civilTime?.toInstant())
        val soon = parseWrittenDraft("Tenho uma reunião às 19h", Instant.parse("2026-11-28T21:55:00Z"), saoPaulo)
            as OrionWrittenDraft.Reminder
        assertEquals(Instant.parse("2026-11-28T22:00:00Z"), soon.civilTime?.toInstant())
    }

    @Test fun errandUsesTheAnswerToItsOwnQuestionAndConsumesItOnlyOnce() {
        val time = TestTimeSource()
        val dialogue = OrionReminderDialogue(time)
        fun turn(text: String) = parseWrittenDraft(text, captured, saoPaulo, dialogue)
        val statement = "Preciso ir ao mercado depois do trabalho"
        assertTrue((turn(statement) as OrionWrittenDraft.AskTime).question.isNotBlank())
        val draft = turn("às 18h") as OrionWrittenDraft.Reminder
        assertEquals("Ir ao mercado", draft.title)
        assertEquals(Instant.parse("2026-11-28T20:50:00Z"), draft.civilTime?.toInstant())
        assertNull(turn("às 19h"))
        turn(statement)
        assertNull(turn("Como está a bateria?"))
        assertNull(turn("às 18h"))
        turn(statement)
        time += 6.minutes
        assertNull(turn("às 18h"))
    }

    @Test fun editingAVoiceAnswerRecomputesTheReminderFromTheQuestionBeforeThatTurn() {
        val dialogue = OrionReminderDialogue()
        dialogue.interpret("Preciso ir ao mercado depois do trabalho", captured, saoPaulo)
        val editor = dialogue.fork()
        val original = dialogue.interpret("às 18h", captured, saoPaulo) as network.orion.app.voice.OrionSpokenReminder
        val edited = parseWrittenDraft("às 17h30", captured, saoPaulo, editor) as OrionWrittenDraft.Reminder
        assertEquals("Ir ao mercado", edited.title)
        assertEquals(Instant.parse("2026-11-28T20:50:00Z"), original.civilTime?.toInstant())
        assertEquals(Instant.parse("2026-11-28T20:20:00Z"), edited.civilTime?.toInstant())
        assertNull(parse("às 17h30"))
    }

    @Test fun onlyDirectInstructionsGetEditableDrafts() {
        assertEquals("guardar os cabos", (parse("Crie uma tarefa para guardar os cabos") as OrionWrittenDraft.Task).title)
        val timer = parse("Timer de 5 minutos para passar o café.") as OrionWrittenDraft.Timer
        assertEquals(300L, timer.seconds)
        assertEquals("passar o café", timer.title)
        assertEquals("Timer", (parse("Timer de 1 hora") as OrionWrittenDraft.Timer).title)
        val memory = parse("Guarde que o café é da Ana.") as OrionWrittenDraft.Memory
        assertEquals("o café é da Ana.", memory.content)
        assertFalse(memory.toString().contains("café"))
        val relative = parse("Me lembre de levar o microfone em três horas") as OrionWrittenDraft.Reminder
        assertEquals(180L, relative.afterMinutes)
        assertNull(relative.civilTime)
        listOf("Onde guardei o cabo?", "Guarde que horas?", "Timer de 5 minutos?",
            "Timer de 0 segundos", "Timer de 5 ou 10 minutos", "Timer de 10000000 horas",
            "Me lembra de pagar amanhã às 26h", "Me lembra de pagar hoje às 10h",
            "Me lembra de ligar em 5 minutos?", "Guarde que \nsegredo", "Guarde que " + "á".repeat(513))
            .forEach { assertNull(it, parse(it)) }
    }

    @Test fun naturalTaskCommandsOfferOnlyTheRequestedTitleToTheEditor() {
        for (phrase in listOf("Orion, adiciona comprar pão à minha lista de tarefas.",
            "Coloca comprar pão na minha lista de tarefas", "Órion, crie uma tarefa para comprar pão",
            "Você pode adicionar comprar pão à minha lista de tarefas?")) {
            assertEquals(phrase, "comprar pão", (parse(phrase) as? OrionWrittenDraft.Task)?.title)
        }
        assertNull(parse("Ela falou: coloca comprar pão na minha lista de tarefas."))
    }

    @Test fun anExplicitMemoryInstructionOffersTheSameValidatedContentInSpeechAndWriting() {
        for (phrase in listOf("Orion, lembra que prefiro café sem açúcar", "Guarda na memória que prefiro café sem açúcar",
            "Quero que você se lembre de que prefiro café sem açúcar", "Anote que prefiro café sem açúcar",
            "Por favor, guarde na memória que prefiro café sem açúcar",
            "Orion, você pode guardar na memória que prefiro café sem açúcar?")) {
            assertEquals(phrase, "prefiro café sem açúcar", parseMemoryDraft(phrase)?.content)
            assertEquals(phrase, "prefiro café sem açúcar", (parse(phrase) as? OrionWrittenDraft.Memory)?.content)
        }
        for (phrase in listOf("Eu prefiro café sem açúcar", "Não guarda na memória que prefiro café sem açúcar",
            "Ela disse: lembra que prefiro café sem açúcar", "Orion, lembra que prefiro café sem açúcar?",
            "Você pode dizer o que guardou na memória?", "Você já guardou que eu prefiro café?",
            "Guarda na memória que x\n", "Lembra que \uD800", "Guarde que " + "á".repeat(513),
            "Guarde que x" + " ".repeat(1024), " ".repeat(4096) + "lembra que x")) {
            assertNull(parseMemoryDraft(phrase))
            assertNull(parse(phrase))
        }
    }

    @Test fun relativeDatesUseTheUsersZoneAndRejectDaylightSavingAmbiguity() {
        val reminder = parse("Me lembra de buscar o amplificador amanhã às 18h.") as OrionWrittenDraft.Reminder
        assertEquals("buscar o amplificador", reminder.title)
        assertEquals(Instant.parse("2026-11-29T21:00:00Z"), reminder.civilTime?.toInstant())
        assertNull(reminder.afterMinutes)
        val zone = ZoneId.of("America/New_York")
        assertNull(parseWrittenDraft("Me lembra de ligar amanhã às 02:30", Instant.parse("2026-03-07T18:00:00Z"), zone))
        assertNull(parseWrittenDraft("Me lembra de ligar amanhã às 01:30", Instant.parse("2026-10-31T18:00:00Z"), zone))
    }
}
