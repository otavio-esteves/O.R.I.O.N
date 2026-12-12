package network.orion.voice.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech
import org.junit.Assert.*
import org.junit.Test

class OrionSpeechPartsTest {
    @Test fun keepsShortRepliesTogetherAndStartsLongAnswersAtAnIntelligibleBoundary() {
        val short = "Olá! A reunião é amanhã de manhã. Quer que eu avise?"
        assertEquals(listOf(short), orionSpeechParts(short))
        val first = "Boa tarde! A reunião passou para amanhã."
        val long = "$first " + List(115) { "lembrete" }.joinToString(" ")
        val parts = orionSpeechParts(long)
        assertEquals(first, parts.first())
        assertEquals(long, parts.joinToString(" "))
        assertTrue(parts.all { it.length in 1..120 })
        val continuous = "a" + "🌃".repeat(125)
        val split = orionSpeechParts(continuous)
        assertEquals(continuous, split.joinToString(""))
        assertTrue(split.all { !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })
    }

    @Test fun firstSpeechCanStartDuringSynthesisAndLastSpeechCanFinishAfterRelease() = runBlocking {
        withTimeout(5_000) {
            val firstHeard = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val order = mutableListOf<Int>()
            val samples = listOf(shortArrayOf(1), shortArrayOf(2))
            val result = playOrionSpeechParts({ send ->
                try {
                    send(samples.first())
                    firstHeard.await()
                    send(samples.last())
                    true
                } finally { released.complete(Unit) }
            }, CompletableDeferred()) { pcm ->
                order += pcm.single().toInt()
                if (order.size == 1) {
                    assertFalse(released.isCompleted)
                    firstHeard.complete(Unit)
                } else released.await()
                Speech.SPOKEN
            }
            assertEquals(listOf(1, 2), order)
            assertEquals(Speech.SPOKEN, result)
            assertTrue(samples.all { it.single() == 0.toShort() })
        }
    }

    @Test fun laterRenderFailureOrDeniedPlaybackAfterSpeechHasBegunIsUncertain() = runBlocking {
        withTimeout(5_000) {
            for (renderFails in listOf(true, false)) {
                val heard = CompletableDeferred<Unit>()
                val audio = mutableListOf<ShortArray>()
                val outcome = playOrionSpeechParts({ send ->
                    send(shortArrayOf(1).also(audio::add))
                    heard.await()
                    if (!renderFails) send(shortArrayOf(2).also(audio::add))
                    !renderFails
                }, CompletableDeferred()) { pcm ->
                    if (pcm.single() == 1.toShort()) {
                        heard.complete(Unit)
                        Speech.SPOKEN
                    } else Speech.NOT_INVOKED
                }
                assertEquals(Speech.UNKNOWN, outcome)
                assertTrue(audio.all { it.single() == 0.toShort() })
            }
        }
    }

    @Test fun preemptionWipesQueuedAndBlockedSamplesAndStopsTheProducer() = runBlocking {
        withTimeout(5_000) {
            val stop = CompletableDeferred<Int>()
            val blocked = CompletableDeferred<Unit>()
            val playing = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val samples = (1..4).map { shortArrayOf(it.toShort()) }
            val accepted = mutableListOf<Int>()
            val utterance = async {
                playOrionSpeechParts({ send ->
                    try {
                        for ((index, pcm) in samples.withIndex()) {
                            if (index == 1) playing.await()
                            if (index == 2) blocked.complete(Unit)
                            send(pcm)
                            accepted += index
                        }
                        true
                    } finally { released.complete(Unit) }
                }, stop) {
                    playing.complete(Unit)
                    stop.await()
                }
            }
            blocked.await()
            assertEquals(listOf(0, 1), accepted)
            stop.complete(Speech.UNKNOWN)
            assertEquals(Speech.UNKNOWN, utterance.await())
            assertTrue(released.isCompleted)
            assertTrue(samples.take(3).all { it.single() == 0.toShort() })
            assertEquals(4, samples.last().single().toInt())
        }
    }

    @Test fun preemptionBeforeRenderingAndFailureBeforeTheFirstSoundAreNotInvoked() = runBlocking {
        val stop = CompletableDeferred<Int>().apply { complete(Speech.UNKNOWN) }
        assertEquals(Speech.NOT_INVOKED, playOrionSpeechParts({ error("already stopped") }, stop) { error("stopped") })
        assertEquals(Speech.NOT_INVOKED, playOrionSpeechParts({ false }, CompletableDeferred()) { error("no audio") })
        val pcm = shortArrayOf(3)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                playOrionSpeechParts({ send -> send(pcm); true }, CompletableDeferred()) { throw CancellationException() }
            }
        }
        assertEquals(0, pcm.single().toInt())
    }
}
