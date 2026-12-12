package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import network.orion.app.reminderdelivery.OrionForegroundNotice
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.core.queries.reminders.ReminderAlertState
import network.orion.core.queries.reminders.ReminderContentState
import network.orion.core.queries.reminders.ReminderState
import network.orion.core.queries.reminders.ReminderSummary
import org.junit.Assert.*
import org.junit.Test

class OrionMeetingReminderQuestionTest {
    private val now = Instant.parse("2026-12-04T18:50:00Z")
    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun parse(text: String) = OrionMeetingReminderQuestion.parse(text, now, zone)

    @Test fun informalMeetingQuestionsRemainQueries() {
        assertNotNull(parse("Pô, Orion, tenho, porra, uma reunião às 11:30?"))
        assertNull(parse("Pô, eu não tenho uma reunião às 11:30?"))
        assertNull(parse("Ela disse que tenho uma reunião às 11:30?"))
    }

    @Test fun looksUpTheSameNoticeAsTheAffirmativeAndReportsTheStoredAlertTime() = runBlocking {
        val question = checkNotNull(parse("Orion, tenho uma reunião quatro e meia?"))
        val notice = OrionForegroundNotice(Instant.parse("2026-12-04T19:30:00Z"), zone, 15, OrionAmbientCommitment.Kind.MEETING)
        fun row(state: ReminderState, content: ReminderContentState) = ReminderSummary(notice.id,
            notice.title.takeIf { content == ReminderContentState.READABLE }, state, 1, content,
            notice.due, zone.id, "EXACT", ReminderAlertState.SCHEDULED)
        val found = question.answer { id ->
            assertEquals(notice.id, id)
            row(ReminderState.PENDING, ReminderContentState.READABLE)
        }
        assertEquals("Há um aviso automático em Lembretes para a reunião de 04/12 às 16:30. O horário do aviso é 04/12 às 16:15.", found)
        assertTrue(question.answer { null }.contains("Não encontrei um aviso automático"))
        assertTrue(question.answer(null).contains("Não consegui consultar"))
        assertTrue(question.answer { throw IllegalStateException() }.contains("Não consegui consultar"))
        assertTrue(question.answer { row(ReminderState.PENDING, ReminderContentState.KEY_UNAVAILABLE) }.contains("Não consegui consultar"))
        assertTrue(question.answer { row(ReminderState.CANCELLED, ReminderContentState.READABLE) }.contains("cancelado"))
    }

    @Test fun ambiguousClockAsksForASpecificQueryWithoutReadingOrChangingAnything() = runBlocking {
        val ambiguous = checkNotNull(parse("Tenho reunião amanhã quatro e meia?"))
        assertTrue(ambiguous.answer { error("Ambiguous date and time") }.contains("indique a data e o horário"))
        for (text in listOf("Tenho uma reunião quatro e meia.", "Não tenho uma reunião quatro e meia?",
            "Ela disse: tenho uma reunião quatro e meia?", "Se eu tiver uma reunião quatro e meia?")) {
            assertNull(text, parse(text))
        }
    }
}
