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
    private fun parse(text: String) = parseWrittenDraft(text, captured, saoPaulo)

    @Test fun meetingShowsBothTheEventTimeAndTheProposedAlertTime() {
        val draft = parse("Tenho uma reunião às 19h") as OrionWrittenDraft.Reminder
        assertTrue(draft.title.contains("19h"))
        assertEquals(Instant.parse("2026-11-28T21:00:00Z"), draft.civilTime?.toInstant())
        val soon = parseWrittenDraft("Tenho uma reunião às 19h", Instant.parse("2026-11-28T21:45:00Z"), saoPaulo)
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
        assertEquals(Instant.parse("2026-11-28T21:00:00Z"), draft.civilTime?.toInstant())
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
        assertEquals(Instant.parse("2026-11-28T21:00:00Z"), original.civilTime?.toInstant())
        assertEquals(Instant.parse("2026-11-28T20:30:00Z"), edited.civilTime?.toInstant())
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
