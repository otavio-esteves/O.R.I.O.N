package network.orion.voice.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrionSupertonicVoiceClipTest {
    @Test fun selectedPortugueseSpeakerOnlyUsesClipsFromItsOwnPack() {
        assertEquals("orion_voice/supertonic/processing.wav", orionSupertonicVoiceAsset(ORION_PROCESSING_REPLY))
        assertEquals("orion_voice/supertonic/presence.wav", orionSupertonicVoiceAsset(ORION_AMBIENT_PRESENCE_REPLY))
        for (text in listOf("Bateria em 42 por cento.", "Revise e confirme o pedido na tela Tarefas.", "Texto livre.")) {
            assertNull(orionSupertonicVoiceAsset(text))
        }
    }
}
