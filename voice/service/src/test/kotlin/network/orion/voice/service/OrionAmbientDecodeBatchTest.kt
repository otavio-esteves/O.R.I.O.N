package network.orion.voice.service

import java.io.Closeable
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OrionAmbientDecodeBatchTest {
    @Test fun emptyReadingReleasesTheModelAndHandsTheSameSpeechToWhisperOnce() = runBlocking {
        for (empty in listOf(null, "", " \t")) {
            val clip = segment(9)
            val events = mutableListOf<String>()
            transcribeAmbientBatch(null, { Closeable { events += "released" } },
                { FakeRecognizer(onClose = { events += "closed" }) { empty } },
                receive = { if (events.isEmpty()) clip.also { events += "received" } else null },
                eligible = { true }, decode = { engine, part -> engine.transcribe(part.pcm) },
                unavailable = { fail("An empty hypothesis is specific to this segment") },
                publish = { _, _ -> fail("An empty hypothesis cannot be published") },
                fallback = { part, reading ->
                    assertNull(reading)
                    assertSame(clip, part)
                    assertEquals(9, part.pcm.single().toInt())
                    events += "whisper"
                })
            assertEquals(listOf("received", "closed", "released", "whisper"), events)
            assertEquals(0, clip.pcm.single().toInt())
        }
    }

    @Test fun fallbackKeepsTheExactSegmentWhenColdWarmedOrReusingTheRecognizer() = runBlocking {
        for (warm in listOf(false, true)) for (failAt in 1..2) {
            val segments = (1..failAt).map { segment(it) }
            val queue = (if (warm) segments else segments.drop(1)).iterator()
            val events = mutableListOf<String>()
            val engine = FakeRecognizer(onClose = { events += "closed" }) { pcm ->
                val id = pcm.single().toInt()
                if (id == failAt) {
                    if (warm) throw UnsatisfiedLinkError() else error("decoder")
                }
                "texto"
            }
            transcribeAmbientBatch(
                first = if (warm) null else segments.first(),
                reserve = { Closeable { events += "released" } }, open = { engine },
                receive = { if (queue.hasNext()) queue.next() else null },
                eligible = { true }, decode = { recognizer, part -> recognizer.transcribe(part.pcm) },
                unavailable = { events += "unavailable" },
                publish = { _, part -> events += "published ${part.pcm.single()}" },
                fallback = { failed, _ ->
                    assertSame(segments.last(), failed)
                    assertEquals(failAt, failed.pcm.single().toInt())
                    events += "fallback"
                },
            )
            val published = if (failAt == 2) listOf("published 1") else emptyList()
            assertEquals(published + listOf("unavailable", "closed", "released", "fallback"), events)
            assertTrue(segments.all { it.pcm.single() == 0.toShort() })
        }
    }

    @Test fun aShortForeignGreetingKeepsItsAudioThroughPortugueseRereadingAndLeavesParakeetAvailable() = runBlocking {
        val clip = segment(9)
        val events = mutableListOf<String>()
        transcribeAmbientBatch(clip, { Closeable { events += "released" } },
            { FakeRecognizer(onClose = { events += "closed" }) { "Hello too" } },
            receive = { error("must release before rereading") }, eligible = { true },
            decode = { recognizer, part -> recognizer.transcribe(part.pcm) },
            unavailable = { error("valid decoder") }, publish = { _, _ -> fail() },
            fallback = { part, first ->
                assertSame(clip, part)
                assertEquals(9, part.pcm.single().toInt())
                assertEquals("Hello too", first)
                events += "reread"
            })
        assertEquals(listOf("closed", "released", "reread"), events)
        assertEquals(0, clip.pcm.single().toInt())
    }

    @Test fun unavailableModelDuringWarmupLeavesAudioInTheQueueForWhisper() = runBlocking {
        val waiting = segment(9)
        val fallbacks = mutableListOf<OrionAmbientSegment>()
        for (first in listOf(null, waiting)) {
            transcribeAmbientBatch(first, { Closeable {} }, { null },
                receive = { error("cannot dequeue until the preferred decoder is open") },
                eligible = { true }, decode = { _, _ -> error("no recognizer") }, unavailable = {},
                publish = { _, _ -> fail() }, fallback = { part, _ ->
                    assertEquals(9, part.pcm.single().toInt())
                    fallbacks += part
                })
        }
        assertEquals(listOf(waiting), fallbacks)
        assertEquals(0, waiting.pcm.single().toInt())
    }

    @Test fun releaseRevalidatesEligibilityBeforeFallbackAndAlwaysWipesAudio() = runBlocking {
        val failed = segment(5)
        var eligible = true
        val engine = FakeRecognizer(onClose = {}) { throw UnsatisfiedLinkError() }
        transcribeAmbientBatch(failed, { Closeable { eligible = false } }, { engine },
            receive = { error("unexpected receive") }, eligible = { eligible },
            decode = { recognizer, part -> recognizer.transcribe(part.pcm) },
            unavailable = {}, publish = { _, _ -> fail() }, fallback = { _, _ -> fail() })
        assertEquals(0, failed.pcm.single().toInt())
    }

    @Test fun cancellationInEitherDecoderWipesOwnedPcmAndReleasesTheReservation() {
        for (cancelInPreferred in listOf(true, false)) {
            val failed = segment(1)
            val events = mutableListOf<String>()
            val engine = FakeRecognizer(onClose = { events += "closed" }) {
                if (cancelInPreferred) throw CancellationException()
                error("decoder")
            }
            assertThrows(CancellationException::class.java) {
                runBlocking {
                    transcribeAmbientBatch(null, { Closeable { events += "released" } }, { engine },
                        receive = { failed }, eligible = { true },
                        decode = { recognizer, part -> recognizer.transcribe(part.pcm) }, unavailable = {},
                        publish = { _, _ -> fail() },
                        fallback = { _, _ -> events += "fallback"; throw CancellationException() })
                }
            }
            val expected = listOf("closed", "released") + if (cancelInPreferred) emptyList() else listOf("fallback")
            assertEquals(expected, events)
            assertEquals(0, failed.pcm.single().toInt())
        }
    }

    private fun segment(id: Int) = OrionAmbientSegment(shortArrayOf(id.toShort()), Instant.EPOCH)

    private class FakeRecognizer(private val onClose: () -> Unit, private val run: (ShortArray) -> String?) :
        OrionLocalRecognition {
        override fun transcribe(pcm: ShortArray, withNameVocabulary: Boolean) = run(pcm)
        override fun close() = onClose()
    }
}
