package network.orion.voice.service

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionAmbientPresenceTest {
    @Test fun acceptsOnlyTheCompleteAddressedPresenceQuestion() {
        val time = TestTimeSource()
        val recognizer = OrionAmbientPresence(time)
        val captured = time.markNow()
        for (text in listOf("Orion, está por aí?", "Órion, está aí", "Oi, Orion, você tá aí?",
            "EI, O.R.I.O.N. Tá por aí?", "Orion. Você está por aí?", "Orión está por ahí.",
            "Está por aí, Orion?", "Você tá por aí, Órion.")) {
            assertTrue(text, recognizer.matches(text, captured))
        }
        for (text in listOf("Orion", "Está por aí?", "Ele disse que Orion está por aí.",
            "Orion, não está por aí.", "Orion está por aí amanhã.", "Orion, crie uma tarefa.",
            "Orion, está por aí? Me leia as mensagens.", "Está por aí, Ariel?", "Hello too.",
            "Ele perguntou se está por aí, Orion.", ORION_AMBIENT_PRESENCE_REPLY)) {
            assertFalse(text, recognizer.matches(text, captured))
        }
        assertEquals("orion_voice/pt_br/presence.mp3", orionBundledVoiceAsset(ORION_AMBIENT_PRESENCE_REPLY))
    }

    @Test fun ignoresRepeatedAndStaleRequests() {
        val time = TestTimeSource()
        val recognizer = OrionAmbientPresence(time)
        val received = time.markNow()
        assertTrue(recognizer.beginReply(received))
        time += 7.seconds
        assertFalse(recognizer.matches("Orion está por aí", time.markNow()))
        time += 1.seconds
        assertTrue(recognizer.matches("Orion está por aí", time.markNow()))
        time += 13.seconds
        assertFalse(recognizer.beginReply(received))
    }
}
