package network.orion.voice.service

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech
import org.junit.Assert.*
import org.junit.Test

class OrionPlatformSpeechFallbackTest {
    @Test fun confirmedAbsenceUsesFixedRepliesButKeepsTheWaitingCueSilent() = runBlocking {
        val played = mutableListOf<String>()
        for (text in listOf(ORION_PROCESSING_REPLY, "Bateria indisponível.")) {
            val complete = speakOrionPlatformOrBundled(text, "test", { absent -> absent(); null }) {
                played += text
                true
            }
            assertEquals(text != ORION_PROCESSING_REPLY, complete)
        }
        assertEquals(listOf("Bateria indisponível."), played)
    }

    @Test fun transientFailuresAndUncertainPlaybackNeverRetryInAnotherVoice() = runBlocking {
        val text = "Bateria indisponível."
        assertFalse(speakOrionPlatformOrBundled(text, "test", { null }) { error("transient failure") })
        var closed = false
        val voice = object : OrionSpeechOutput {
            override suspend fun play(text: String, id: String, begin: () -> Boolean, interrupted: Deferred<Int>): Int {
                assertTrue(begin())
                return Speech.UNKNOWN
            }
            override fun close() { closed = true }
        }
        assertFalse(speakOrionPlatformOrBundled(text, "test", { voice }) { error("uncertain effect") })
        assertTrue(closed)
    }
}
