package network.orion.app.chat

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.OrionCommitmentInterpretation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Requests and reference event times from the November 23 pt-BR Cortex comparison. */
@RunWith(Parameterized::class)
class OrionMeetingStudyTest(private val phrase: String, private val expected: String, private val whenLocal: String?) {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val now = Instant.parse("2026-11-23T12:00:00Z")

    @Test fun interactiveInterpretationHonoursOnlyStatedCommitments() {
        val draft = parseWrittenDraft(phrase, now, zone)
        when (expected) {
            "propor", "agendar" -> {
                val event = LocalDateTime.parse(whenLocal).atZone(zone)
                val interpretation = OrionAmbientCommitment.interpretForReview(phrase, now, zone)
                assertTrue(phrase, interpretation is OrionCommitmentInterpretation.Ready)
                assertEquals(phrase, event.toInstant(), (interpretation as OrionCommitmentInterpretation.Ready).commitment.startsAt)
                assertTrue(phrase, draft is OrionWrittenDraft.Reminder)
                val reminder = draft as OrionWrittenDraft.Reminder
                val automatic = expected == "agendar"
                assertEquals(phrase, automatic, reminder.automaticReminder != null)
                assertEquals(phrase, event.minusMinutes(if (automatic) 10 else 60), reminder.civilTime)
            }
            "ignorar" -> assertNull(phrase, draft)
            "incompleto" -> assertTrue(phrase, draft == null || draft is OrionWrittenDraft.AskTime)
            else -> error(expected)
        }
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{index} {1}: {0}")
        fun corpus(): Collection<Array<String?>> = listOf(
            arrayOf("Putz, tenho uma reunião amanhã às 19h.", "agendar", "2026-11-24T19:00"),
            arrayOf("Amanhã, às três da tarde, eu me reúno com a Ana.", "propor", "2026-11-24T15:00"),
            arrayOf("Às 11h de hoje tenho uma reunião com a equipe.", "propor", "2026-11-23T11:00"),
            arrayOf("Tenho consulta ao meio-dia.", "propor", "2026-11-23T12:00"),
            arrayOf("Minha reunião com o financeiro ficou para sexta-feira às 14h30.", "propor", "2026-11-27T14:30"),
            arrayOf("Fechei com a Ana: vamos nos reunir amanhã às dez e meia da manhã.", "propor", "2026-11-24T10:30"),
            arrayOf("Hoje eu participo da reunião de planejamento às 16h15.", "propor", "2026-11-23T16:15"),
            arrayOf("Tenho reunião amanhã às nove da manhã, quer dizer, às dez.", "agendar", "2026-11-24T10:00"),
            arrayOf("A reunião de amanhã às 19h foi cancelada.", "ignorar", null),
            arrayOf("Eu não tenho reunião amanhã às 19h.", "ignorar", null),
            arrayOf("Se marcarem uma reunião amanhã às 19h, talvez eu vá.", "ignorar", null),
            arrayOf("Minha irmã tem uma reunião amanhã às 19h. Eu vou ficar em casa.", "ignorar", null),
            arrayOf("Na novela, a personagem disse: tenho uma reunião amanhã às 19h.", "ignorar", null),
            arrayOf("Ontem eu tive uma reunião às 14h.", "ignorar", null),
            arrayOf("Qual o horário da reunião da Ana amanhã?", "ignorar", null),
            arrayOf("Vi na televisão que o prefeito vai se reunir com a imprensa hoje às 17h.", "ignorar", null),
            arrayOf("Tenho uma reunião amanhã, ainda não definiram a hora.", "incompleto", null),
            arrayOf("Na próxima semana tenho uma consulta, vou confirmar o dia e o horário.", "incompleto", null),
            arrayOf("Eu participo de uma reunião na sexta, de tarde.", "incompleto", null),
            arrayOf("Marquei uma reunião com o financeiro, falta combinar quando.", "incompleto", null),
        )
    }
}
