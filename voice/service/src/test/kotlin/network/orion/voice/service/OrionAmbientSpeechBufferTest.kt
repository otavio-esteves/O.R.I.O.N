package network.orion.voice.service

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionAmbientSpeechBufferTest {
    private val frame = OrionVoiceActivityDetection.frameSamples
    private val quiet = ShortArray(frame)
    private val voiced = ShortArray(frame) { 1_000 }

    @Test fun keepsQuietOnsetAndNaturalPausesWhileRejectingBriefSounds() {
        val buffer = OrionAmbientSpeechBuffer()
        repeat(100) { assertNull(buffer.accept(quiet)) }
        assertNull(buffer.accept(voiced))
        repeat(40) { assertNull(buffer.accept(quiet)) }
        val onset = ShortArray(frame) { 40 }
        repeat(5) { assertNull(buffer.accept(onset)) }
        repeat(15) { assertNull(buffer.accept(voiced)) }
        repeat(35) { assertNull(buffer.accept(quiet)) }
        repeat(15) { assertNull(buffer.accept(voiced)) }
        repeat(59) { assertNull(buffer.accept(quiet)) }
        val segment = checkNotNull(buffer.accept(quiet))
        assertEquals((12 + 15 + 35 + 15 + 40) * frame, segment.size)
        assertArrayEquals(onset, segment.copyOfRange(7 * frame, 8 * frame))
    }

    @Test fun chunksContinuousSpeechAndRetainsTheRestWithoutDuplication() {
        val buffer = OrionAmbientSpeechBuffer()
        val segments = buildList {
            repeat(430) { index ->
                buffer.accept(ShortArray(frame) { (1_000 + index).toShort() })?.let(::add)
            }
            repeat(60) { buffer.accept(quiet)?.let(::add) }
        }
        assertEquals(listOf(400 * frame, 70 * frame), segments.map { it.size })
        val voicedLevels = segments.flatMap { pcm -> pcm.asList().chunked(frame).map { it.first().toInt() } }
        assertEquals((1_000..1_429).toList(), voicedLevels.filter { it != 0 })
    }

    @Test fun splitsAtAQuietBoundaryNearTheCaptureLimit() {
        val buffer = OrionAmbientSpeechBuffer()
        repeat(300) { assertNull(buffer.accept(voiced)) }
        repeat(7) { assertNull(buffer.accept(quiet)) }
        assertEquals(308 * frame, checkNotNull(buffer.accept(quiet)).size)
    }

    @Test fun preservesAShortTailAfterAHardSplit() {
        val buffer = OrionAmbientSpeechBuffer()
        repeat(399) { assertNull(buffer.accept(voiced)) }
        assertEquals(400 * frame, checkNotNull(buffer.accept(voiced)).size)
        repeat(5) { assertNull(buffer.accept(voiced)) }
        repeat(59) { assertNull(buffer.accept(quiet)) }
        assertEquals(45 * frame, checkNotNull(buffer.accept(quiet)).size)
    }

    @Test fun adaptsToBackgroundAndKeepsSpeechBelowTheOldThreshold() {
        val buffer = OrionAmbientSpeechBuffer()
        val background = ShortArray(frame) { 54 }
        val softSpeech = ShortArray(frame) { 120 }
        repeat(80) { assertNull(buffer.accept(background)) }
        repeat(12) { assertNull(buffer.accept(softSpeech)) }
        repeat(59) { assertNull(buffer.accept(background)) }
        assertEquals(64 * frame, checkNotNull(buffer.accept(background)).size)
    }

    @Test fun usesSpeechConfidenceToRejectLoudBackgroundAndKeepQuietSpeech() {
        val samples = OrionSileroVad.frameSamples
        val detector = OrionAmbientSpeechBuffer(samples)
        val background = ShortArray(samples) { 2_000 }
        repeat(300) { assertNull(detector.accept(background, 0.07f)) }
        repeat(12) { index ->
            val softSpeech = ShortArray(samples) { (25 + index).toShort() }
            assertNull(detector.accept(softSpeech, 0.85f))
        }
        assertTrue(detector.confirmedSpeech)
        repeat(37) { assertNull(detector.accept(background, 0.07f)) }
        val segment = checkNotNull(detector.accept(background, 0.07f))
        assertEquals(12 * samples, segment.count { it.toInt() in 25..36 })
        assertFalse(detector.confirmedSpeech)
    }

    @Test fun keepsTheTimeAfterAPauseWithinTheSentenceAndSeparatesLaterSpeech() {
        val samples = OrionSileroVad.frameSamples
        val buffer = OrionAmbientSpeechBuffer(samples)
        val clips = mutableListOf<ShortArray>()
        fun speak(frames: Int, level: Int) {
            repeat(frames) { i ->
                val voice = ShortArray(samples) { (level + (i % 4) * 80).toShort() }
                buffer.accept(voice, .90f)?.let(clips::add)
            }
        }
        fun pause(frames: Int) {
            val quiet = ShortArray(samples)
            repeat(frames) { buffer.accept(quiet, .02f)?.let(clips::add) }
        }
        speak(24, 300) // commitment
        pause(34) // 1,088 ms below the speech threshold in the measured utterance
        speak(26, 800) // time
        pause(48)
        speak(20, 1_400)
        pause(48)

        assertEquals(2, clips.size)
        assertEquals(24 * samples, clips[0].count { it in 300..540 })
        assertEquals(26 * samples, clips[0].count { it in 800..1_040 })
        assertEquals(20 * samples, clips[1].count { it in 1_400..1_640 })
    }

    @Test fun rejectsStationaryTonesEvenWhenTheModelMistakesThemForSpeech() {
        val samples = OrionSileroVad.frameSamples
        val detector = OrionAmbientSpeechBuffer(samples)
        repeat(300) { index ->
            val tone = ShortArray(samples) { (900 + index % 16).toShort() }
            assertNull(detector.accept(tone, 0.85f))
            assertFalse(detector.confirmedSpeech)
        }
        repeat(25) { assertNull(detector.accept(ShortArray(samples), 0.05f)) }
    }
}
