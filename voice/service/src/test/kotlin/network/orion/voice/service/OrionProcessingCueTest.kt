package network.orion.voice.service

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class OrionProcessingCueTest {
    @Test fun aFastAnswerCancelsTheWaitingPhraseAndALongerWaitPlaysItOnce() = runBlocking {
        var cues = 0
        val pending = launchOrionProcessingCue { cues++ }
        yield()
        pending.cancelAndJoin()
        assertEquals(0, cues)

        launchOrionProcessingCue { cues++ }.join()
        assertEquals(1, cues)
    }
}
