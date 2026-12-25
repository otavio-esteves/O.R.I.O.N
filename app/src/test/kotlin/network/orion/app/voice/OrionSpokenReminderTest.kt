package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import network.orion.app.chat.OrionWrittenDraft
import network.orion.app.chat.parseWrittenDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionSpokenReminderTest {
    private val now = Instant.parse("2026-12-04T14:00:00Z")
    private val zone = ZoneId.of("America/Sao_Paulo")

    @Test fun completeRequestsResolveTheirTitleAndTimeForDirectScheduling() {
        for (text in listOf("Me lembra de pagar a conta amanhã às 9h.", "Coloque um lembrete para pagar a conta amanhã às nove da manhã.",
            "Quero um lembrete para pagar a conta amanhã às 09:00.",
            "Você pode me lembrar de pagar a conta amanhã às nove da manhã?",
            "Pode criar um lembrete para pagar a conta amanhã às nove da manhã?")) {
            val draft = parseWrittenDraft(text, now, zone) as OrionWrittenDraft.Reminder
            assertEquals(text, "pagar a conta", draft.title)
            assertEquals(text, Instant.parse("2026-12-05T12:00:00Z"), draft.civilTime?.toInstant())
            assertNull(draft.automaticReminder)
            val command = checkNotNull(draft.requested).requestedCommand(UUID.randomUUID(), now, zone)
            assertEquals(draft.civilTime?.toInstant(), command?.scheduledAt)
        }
        val spoken = OrionReminderDialogue().interpretSpoken("Coloque um lembrete para pagar a conta daqui a dez minutos.", now, zone)
            as OrionSpokenReminder
        assertEquals("pagar a conta", spoken.title)
        assertEquals(10L, spoken.afterMinutes)
        assertEquals(now.plusSeconds(600), spoken.requestedCommand(UUID.randomUUID(), now, zone)?.scheduledAt)
    }

    @Test fun writtenAndSpokenRequestsAskForThePeriodBeforeCreatingTheSameReminder() {
        for (spoken in listOf(false, true)) {
            val dialogue = OrionReminderDialogue()
            fun turn(text: String) = if (spoken) dialogue.interpretSpoken(text, now, zone) else dialogue.interpret(text, now, zone)
            val request = "Me lembre de ligar amanhã às duas e meia."
            val question = turn(request) as OrionReminderQuestion
            assertTrue(question.question.contains("02:30") && question.question.contains("14:30"))
            assertEquals(question.question, (turn("Duas e meia.") as OrionReminderQuestion).question)
            val reminder = turn("Da tarde.") as OrionSpokenReminder
            assertEquals("ligar", reminder.title)
            assertEquals(Instant.parse("2026-12-05T17:30:00Z"), reminder.requestedCommand(UUID.randomUUID(), now, zone)?.scheduledAt)
            assertNull(turn("Da tarde."))
            val digital = turn("Me lembre de ligar amanhã às 2h30.")
            assertTrue(if (spoken) digital is OrionReminderQuestion else digital is OrionSpokenReminder)
            turn(request)
            assertNull(turn("Como está a bateria?"))
            assertNull(turn("Da tarde."))
        }
    }

    @Test fun theReminderKeywordAndTheMissingTimeKeepOnlyTheCurrentRequest() {
        val time = TestTimeSource()
        val dialogue = OrionReminderDialogue(time)
        fun say(text: String) = dialogue.interpretSpoken(text, now, zone)
        assertTrue(say("Lembrete.") is OrionReminderQuestion)
        assertTrue(say("Órion, lembrete?") is OrionReminderQuestion)
        assertTrue(say("Ligar para Ana amanhã.") is OrionReminderQuestion)
        assertTrue(say("Às nove.") is OrionReminderQuestion)
        val reminder = say("Da manhã.") as OrionSpokenReminder
        assertEquals("Ligar para Ana", reminder.title)
        assertEquals(Instant.parse("2026-12-05T12:00:00Z"), reminder.civilTime?.toInstant())
        assertNull(reminder.automaticReminder)
        assertNull(say("Às nove."))
        val request = "Quero um lembrete para ligar para Ana."
        assertTrue(say(request) is OrionReminderQuestion)
        assertEquals(15L, (say("Daqui a quinze minutos.") as OrionSpokenReminder).afterMinutes)
        assertTrue(say(request) is OrionReminderQuestion)
        time += 5.minutes
        assertNull(say("Às nove."))
        for (unrelated in listOf("Como está a bateria?", "Deixa pra lá.")) {
            say(request)
            assertNull(say(unrelated))
            assertNull(say("Às nove."))
        }
        for (phrase in listOf("Não quero um lembrete para pagar a conta.", "Ela quer um lembrete para pagar a conta.",
            "Se eu quiser um lembrete para pagar a conta.", "Ele disse: coloque um lembrete para ligar.",
            "Quero um lembrete para ligar amanhã às 9h ou às 11h.")) assertNull(phrase, say(phrase))
    }

    @Test fun theIsolatedMisheardKeywordNeedsSpokenAssentBeforeAskingForDetails() {
        val time = TestTimeSource()
        val dialogue = OrionReminderDialogue(time)
        fun say(text: String) = dialogue.interpretSpoken(text, now, zone)
        for (word in listOf("Embridge.", "Enbridge?", "Tem bridge.", "Embrete.", "Orion, Embridge.")) {
            assertEquals("Você quis dizer “lembrete”?", (say(word) as OrionReminderQuestion).question)
            assertTrue(say("Sim.") is OrionReminderDetails)
            val draft = say("Ligar para Ana amanhã às nove da manhã.") as OrionSpokenReminder
            assertEquals("Ligar para Ana", draft.title)
            assertNull(draft.automaticReminder)
        }
        say("Embridge")
        assertTrue(say("Não.") is OrionReminderDeclined)
        assertNull(say("Sim."))
        say("Embridge")
        assertNull(say("Quero saber sobre a Enbridge."))
        assertNull(say("Sim."))
        say("Embridge")
        time += 5.minutes
        assertNull(say("Sim."))
        assertNull(say("A Enbridge é uma empresa?"))
        assertNull(parseWrittenDraft("Enbridge", now, zone))
    }

    @Test fun aMisheardRequestedReminderKeepsTheOriginalTitleAndCivilDateAfterSpokenAssent() {
        val time = TestTimeSource()
        val dialogue = OrionReminderDialogue(time)
        val heard = Instant.parse("2026-12-05T02:59:30Z") // 23:59 in São Paulo
        val answer = heard.plusSeconds(50)
        val phrase = "Orion, crie um embridge para pagar a conta amanhã às nove da manhã."
        fun ask() = dialogue.interpretSpoken(phrase, heard, zone) as OrionReminderQuestion
        fun yes(at: Instant = answer, inZone: ZoneId = zone) = dialogue.interpretSpoken("Sim.", at, inZone)
        val confirmation = ask().question
        assertTrue(confirmation.contains("pagar a conta") && confirmation.contains("05/12") && confirmation.contains("09:00"))
        val draft = yes() as OrionSpokenReminder
        assertEquals("pagar a conta", draft.title)
        assertEquals(Instant.parse("2026-12-05T12:00:00Z"), draft.civilTime?.toInstant())
        assertNull(draft.automaticReminder)
        assertTrue(draft.explicitlyRequested)
        assertNull(yes())
        ask()
        assertTrue(dialogue.interpretSpoken("Não.", answer, zone) is OrionReminderDeclined)
        assertNull(yes())
        ask()
        assertNull(dialogue.interpretSpoken("Como está a bateria?", answer, zone))
        assertNull(yes())
        ask()
        assertNull(yes(inZone = ZoneId.of("UTC")))
        ask()
        assertNull(yes(heard.minusSeconds(1)))
        ask()
        assertNull(yes(Instant.parse("2026-12-05T12:00:00Z")))
        ask()
        time += 5.minutes
        assertNull(yes())
        assertNull(dialogue.interpret(phrase, heard, zone))
        assertNull(dialogue.interpretSpoken("Não crie um embridge para pagar a conta amanhã às nove.", heard, zone))
        val company = dialogue.interpretSpoken("Crie um lembrete para ligar para Enbridge amanhã às nove da manhã.", heard, zone) as OrionSpokenReminder
        assertEquals("ligar para Enbridge", company.title)
    }

    @Test fun assentUsesTheRelativeTimeOriginallyOffered() {
        val dialogue = OrionReminderDialogue()
        val request = "Orion, coloque um embrete daqui a dez minutos para ligar para Enbridge."
        val offered = dialogue.interpretSpoken(request, now, zone) as OrionReminderQuestion
        assertTrue(offered.question.contains("11:10"))
        val answerAt = now.plusSeconds(12)
        val answer = dialogue.interpretSpoken("Sim, pode criar.", answerAt, zone) as OrionSpokenReminder
        val command = checkNotNull(answer.requestedCommand(UUID.randomUUID(), answerAt, zone))
        assertEquals("ligar para Enbridge", command.title)
        assertEquals(now.plusSeconds(600), command.scheduledAt)
        assertNull(dialogue.interpretSpoken("Sim.", answerAt, zone))
    }

    @Test fun aNamedSubjectWithATimeAnswersTheKeywordWithoutBecomingAPersonalMeetingDeclaration() {
        val dialogue = OrionReminderDialogue()
        fun ask(text: String) = dialogue.interpretSpoken(text, now, zone)
        for ((answer, title, due) in listOf(
            Triple("Uma reunião meio dia e meia.", "Uma reunião", "2026-12-04T15:30:00Z"),
            Triple("Dentista amanhã às nove da manhã.", "Dentista", "2026-12-05T12:00:00Z"),
        )) {
            ask("Lembrete.")
            val draft = ask(answer) as OrionSpokenReminder
            assertEquals(title, draft.title)
            assertEquals(Instant.parse(due), draft.civilTime?.toInstant())
            assertNull(draft.automaticReminder)
        }
        for (other in listOf("Criar uma tarefa para pagar a conta.", "Anotar que gosto de café.",
            "Não amanhã às nove.", "Ela tem dentista amanhã às nove.", "Talvez amanhã às nove.",
            "Dentista amanhã às nove ou às dez.")) {
            ask("Lembrete")
            assertNull(other, ask(other))
            assertNull(ask("Às nove."))
        }
    }

    @Test fun recognizesSpokenRelativeDeadlinesBeforeOrAfterTheReminderTitle() {
        val dialogue = OrionReminderDialogue()
        val now = Instant.parse("2026-11-29T13:00:00Z")
        val zone = ZoneId.of("America/Sao_Paulo")
        for (phrase in listOf(
            "Me lembra de ligar para a Ana daqui a dez minutos.",
            "Me lembre daqui a dez minutos de ligar para a Ana.",
            "Crie um lembrete daqui a 10 minutos para ligar para a Ana.",
        )) {
            val draft = dialogue.interpretSpoken(phrase, now, zone) as? OrionSpokenReminder
            assertEquals(phrase, "ligar para a Ana", draft?.title)
            assertEquals(phrase, 10L, draft?.afterMinutes)
        }
        for (phrase in listOf("Não me lembre daqui a dez minutos de ligar.",
            "Me lembre daqui a 0 minutos de ligar.",
            "Me lembre de ligar daqui a cinco minutos ou daqui a dez minutos.",
            "Me lembre daqui a dez minutos de ligar ou daqui a vinte minutos.")) {
            assertNull(phrase, dialogue.interpretSpoken(phrase, now, zone))
        }
    }

    @Test fun acceptsAnExplicitRequestWithAValueInMinutes() {
        val reminder = OrionSpokenReminder.parse("Me lembre de ligar para Ana em 10 minutos.")
        assertEquals("ligar para Ana", OrionSpokenReminder.parse("Me lembre de ligar para Ana em 10 minutos?")?.title)
        assertEquals("ligar para Ana", reminder?.title)
        assertEquals(10L, reminder?.afterMinutes)
    }

    @Test fun acceptsAnExplicitRequestWithHours() {
        assertEquals(120L, OrionSpokenReminder.parse("Crie um lembrete para estudar em duas horas.")?.afterMinutes)
        assertEquals(60L, OrionSpokenReminder.parse("Me lembre de sair em uma hora")?.afterMinutes)
    }

    @Test fun requiresADirectRequestAndABoundedDuration() {
        for (input in listOf("Ela me lembrou de sair em dez minutos", "Me lembre de sair", "Me lembre de sair em 0 minutos",
            "Me lembre de sair em 10000 horas", "Me lembre de sair em 10000000000000000000 minutos")) {
            assertNull(OrionSpokenReminder.parse(input))
        }
    }
}
