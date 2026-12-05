package network.orion.voice.service

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class OrionVoiceActivityDetectionTest {
    @Test fun emptyCaptureDistinguishesAndroidSilencingFromNoRecognizableSpeech() {
        assertThrows(SecurityException::class.java) { checkedMicrophoneSpeech(null) { true } }
        assertNull(checkedMicrophoneSpeech(null) { false })
        assertNull(checkedMicrophoneSpeech(null) { null })
        val speech = shortArrayOf(100)
        assertSame(speech, checkedMicrophoneSpeech(speech) { error("A complete utterance needs no audio-service lookup.") })
    }

    @Test fun silenceAndShortBurstsStayOutOfStt() {
        val silent = ShortArray(16_000)
        assertNull(OrionVoiceActivityDetection.speech(silent, silent.size))
        silent.fill(600, 320, 640)
        assertNull(OrionVoiceActivityDetection.speech(silent, silent.size))
    }

    @Test fun voicedFramesPreserveBoundedPadding() {
        val audio = ShortArray(16_000)
        audio.fill(-1_200, 6_400, 9_600)
        val speech = checkNotNull(OrionVoiceActivityDetection.speech(audio, audio.size))
        assertEquals(16_000, speech.size)
        assertEquals(3_200, speech.count { it.toInt() == -1_200 })
    }

    @Test fun quietSpeechIsKeptAndSteadyBackgroundNoiseIsRejected() {
        val quiet = ShortArray(32_000) { 20 }
        quiet.fill(95, 10_240, 15_360)
        quiet.fill(38, 5_120, 5_440)
        val speech = checkNotNull(OrionVoiceActivityDetection.speech(quiet, quiet.size))
        assertEquals(5_120, speech.count { it.toInt() == 95 })
        assertEquals(320, speech.count { it.toInt() == 38 })

        val constantNoise = ShortArray(32_000) { if (it % 2 == 0) 360 else -360 }
        assertNull(OrionVoiceActivityDetection.speech(constantNoise, constantNoise.size))
    }

    @Test fun softlyModulatedVoicingCanFillTheEntireCapture() {
        val audio = harmonicSignal(pitchHz = 150, modulation = 0.10)
        val speech = OrionVoiceActivityDetection.speech(audio, audio.size)
        assertArrayEquals(audio, speech)
    }

    @Test fun preservesSpeechAfterEightSecondsAndSplitsFallbackAtAQuietBoundary() {
        val rate = OrionVoiceActivityDetection.sampleRate
        val audio = ShortArray(14 * rate) { 200 }
        audio.fill(0, 7 * rate, 7 * rate + OrionVoiceActivityDetection.frameSamples)
        audio.fill(420, 10 * rate, 13 * rate)
        val voiced = checkNotNull(OrionVoiceActivityDetection.speech(audio, audio.size))
        assertTrue(voiced.count { it.toInt() == 420 } == 3 * rate)
        val windows = OrionVoiceActivityDetection.whisperWindows(audio)
        assertEquals(2, windows.size)
        assertEquals(7 * rate + OrionVoiceActivityDetection.frameSamples - 1, windows.first().last)
        assertEquals(audio.indices.toList(), windows.flatMap { it.toList() })
        assertTrue(windows.all { it.count() <= OrionVoiceActivityDetection.maxSamples })
    }

    @Test fun aPauseAtEightSecondsDoesNotLeaveOnlyTrailingSilenceForWhisper() {
        val limit = OrionVoiceActivityDetection.maxSamples
        val frame = OrionVoiceActivityDetection.frameSamples
        val pcm = ShortArray(limit + frame) { if (it < limit - frame) 900 else 0 }
        val windows = OrionVoiceActivityDetection.whisperWindows(pcm)
        assertEquals(2, windows.size)
        assertTrue("The final decode needs part of the utterance", windows.last().any { pcm[it] != 0.toShort() })
        assertEquals(pcm.size, windows.sumOf { it.count() })
        assertEquals(windows.first().last + 1, windows.last().first)
    }

    @Test fun steadyTonesAndModulatedNoiseStayOutOfStt() {
        for (audio in listOf(
            harmonicSignal(pitchHz = 150, modulation = 0.0),
            harmonicSignal(pitchHz = 60, modulation = 0.10),
            harmonicSignal(pitchHz = 1_600, modulation = 0.10),
        )) {
            assertNull(OrionVoiceActivityDetection.speech(audio, audio.size))
        }
    }

    private fun harmonicSignal(pitchHz: Int, modulation: Double): ShortArray =
        ShortArray(OrionVoiceActivityDetection.sampleRate) { index ->
            val seconds = index.toDouble() / OrionVoiceActivityDetection.sampleRate
            val phase = 2 * PI * pitchHz * seconds
            val envelope = 180 * (1 + modulation * sin(2 * PI * 4 * seconds))
            (envelope * (sin(phase) + 0.30 * sin(2 * phase))).toInt().toShort()
        }
}
