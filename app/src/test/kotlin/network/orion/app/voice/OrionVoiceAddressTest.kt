package network.orion.app.voice

import java.util.UUID
import network.orion.core.orchestrator.chat.OrionChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrionVoiceAddressTest {
    @Test fun aCompletePresenceQuestionCanEndWithTheAddressee() {
        for (text in listOf("Está por aí, Orion?", "Você tá por aí, Órion.", "Orion, está por aí?")) {
            assertEquals(text, "Estou aqui.", interactiveVoiceAddressReply(text, emptyList()))
        }
        for (text in listOf("Está por aí, Ariel?", "Ela perguntou se você está por aí, Orion.", "Hello too.")) {
            assertNull(text, interactiveVoiceAddressReply(text, emptyList()))
        }
    }

    @Test fun onlyAnIsolatedAddressOrAnAmbiguousFirstWordGetsALocalReply() {
        val unrelated = listOf(OrionChatTurn(UUID.randomUUID(), true, "Qual é a capital da França?"),
            OrionChatTurn(UUID.randomUUID(), false, "Paris."))
        val relevant = listOf(OrionChatTurn(UUID.randomUUID(), true, "Que tipos de culinária existem?"),
            OrionChatTurn(UUID.randomUUID(), false, "Um exemplo é a culinária oriental."))
        val question = listOf(OrionChatTurn(UUID.randomUUID(), false, "Quer mais um exemplo?"))
        for (name in listOf("Orion", "Órion?", "O.R.I.O.N.!", "Oi, Orion.", "Fala, Orion, está por aí?", "Oi Órion, você tá por aí?")) {
            assertEquals("Estou aqui.", interactiveVoiceAddressReply(name, unrelated))
        }
        for (prior in listOf(emptyList(), unrelated)) {
            assertEquals("Ouvi “Ariel”. Você quis chamar o Orion ou falar sobre Ariel?",
                interactiveVoiceAddressReply("Ariel.", prior))
            assertEquals("Ouvi “oriental”. Você quis me chamar ou quer saber algo sobre essa palavra?",
                interactiveVoiceAddressReply("Oriental.", prior))
            assertEquals("Pode completar a pergunta?", interactiveVoiceAddressReply("Long.", prior))
            assertEquals("Estou ouvindo. Pode continuar.", interactiveVoiceAddressReply("Hum…", prior))
            assertEquals("Olá!", interactiveVoiceAddressReply("Olá.", prior))
        }
        for (text in listOf("O que significa oriental?", "Orion, o que é uma estrela?", "Bateria?", "Por quê?", "Continue.", "Socorro!")) {
            assertNull(interactiveVoiceAddressReply(text, unrelated))
        }
        assertNull(interactiveVoiceAddressReply("Oriental.", relevant))
        assertNull(interactiveVoiceAddressReply("Sim.", question))
        assertNull(interactiveVoiceAddressReply("Mingau", question))
        assertNull(interactiveVoiceAddressReply("Ariel.", question))
        assertNull(interactiveVoiceAddressReply("Quem é Ariel?", unrelated))
        assertNull(interactiveVoiceAddressReply("Oriental?", emptyList()))
        assertNull(interactiveVoiceAddressReply("Quero falar de culinária oriental.", unrelated))
        assertEquals("Pode completar a pergunta?", interactiveVoiceAddressReply("Sim.", unrelated))
    }
}
