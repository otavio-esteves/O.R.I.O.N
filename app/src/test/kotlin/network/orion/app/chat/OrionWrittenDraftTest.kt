package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OrionWrittenDraftTest {
    private val captured = Instant.parse("2026-11-28T16:47:42Z")
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private fun parse(text: String) = parseWrittenDraft(text, captured, saoPaulo)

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
