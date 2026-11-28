package network.orion.voice.service

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class OrionSpeechEndpointTest {
    private val frame = OrionSileroVad.frameSamples
    private val rate = OrionVoiceActivityDetection.sampleRate
    private val thresholdFrames = (3 * rate + frame - 1) / frame

    @Test fun threeSecondsOfCapturedSilenceAfterTheLastWordEndsOneTurn() {
        // Nine seconds of leading silence and a pause within the utterance are both legal.
        val markers = List(282) { 0f } + List(10) { .88f } + List(thresholdFrames - 1) { .02f } +
            List(7) { .75f } + List(thresholdFrames) { .02f }
        var evaluated = 0
        val endpoint = OrionSpeechEndpoint { markers[evaluated++] }
        val pcm = ShortArray(markers.size * frame) { if (markers[it / frame] > .5f) 2_000 else 30 }
        for (size in 101 until pcm.size step 101) assertFalse(endpoint.observe(pcm, size))
        assertTrue(endpoint.observe(pcm, pcm.size))
        val audio = checkNotNull(endpoint.utterance(pcm, pcm.size))
        val paddedSize = (17 + thresholdFrames - 1) * frame + 2 * (rate * 2 / 5)
        assertTrue(kotlin.math.abs(paddedSize - audio.size) <= 2 * OrionVoiceActivityDetection.frameSamples)
        assertTrue(audio.size < pcm.size)
        assertEquals(17 * frame, audio.count { it > 800 })
    }

    @Test fun aClickOrSilenceAloneNeverTriggersTranscription() {
        for (signal in listOf(0f, .9f)) {
            var i = 0
            val endpoint = OrionSpeechEndpoint { if (++i in 5..6) signal else .02f }
            val pcm = ShortArray(rate * 5) { if (it / frame in 4..5) 9_000 else 0 }
            assertFalse(endpoint.observe(pcm, pcm.size))
            assertNull(endpoint.utterance(pcm, pcm.size))
        }
    }

    @Test fun manualFinishPreservesTheQuietTailAndTheOriginalSampleLevels() {
        var frames = 0
        val endpoint = OrionSpeechEndpoint { if (++frames <= 12) .8f else 0f }
        val pcm = ShortArray(12 * frame + 250) { if (it < 12 * frame) 100 else -30 }
        assertFalse(endpoint.observe(pcm, pcm.size))
        val result = checkNotNull(endpoint.utterance(pcm, pcm.size))
        assertEquals(pcm.size, result.size)
        assertArrayEquals(pcm, result)
    }

    @Test fun veryQuietFirstAndLastWordsSurviveWhenTheMiddleIsMuchLouder() {
        val first = 12
        val last = 110
        val pcm = ShortArray(180 * frame) { sample ->
            when (sample / frame) {
                in 45..75 -> 3_000
                in first..last -> 20
                else -> 0
            }
        }
        var position = 0
        val endpoint = OrionSpeechEndpoint { if (position++ in first..last) .8f else .02f }
        endpoint.observe(pcm, pcm.size)
        val oldAudio = checkNotNull(OrionVoiceActivityDetection.speech(pcm, pcm.size))
        val newAudio = checkNotNull(endpoint.utterance(pcm, pcm.size))
        val quietSamples = pcm.count { it.toInt() == 20 }
        assertTrue(oldAudio.count { it.toInt() == 20 } < quietSamples)
        assertEquals(quietSamples, newAudio.count { it.toInt() == 20 })
    }

    @Test fun lowButValidNeuralScoresKeepQuietVoicedWordsOnManualAndAutomaticFinish() {
        fun endpoint() = OrionSpeechEndpoint { .12f }
        val word = ShortArray(rate / 2) { index ->
            val t = index.toDouble() / rate
            val level = 175 + 140 * sin(2 * PI * 4 * t)
            (level * sin(2 * PI * 160 * t)).toInt().toShort()
        }
        val pcm = ShortArray(word.size + 4 * rate).also { word.copyInto(it) }
        val manual = endpoint()
        assertFalse(manual.observe(pcm, word.size))
        assertArrayEquals(word, manual.utterance(pcm, word.size))
        val automatic = endpoint()
        assertFalse(automatic.observe(pcm, word.size + 2 * rate))
        assertTrue(automatic.observe(pcm, pcm.size))
        assertTrue(checkNotNull(automatic.utterance(pcm, pcm.size)).size < pcm.size)
    }

    @Test fun steadyRoomHumAfterAQuietWordDoesNotKeepTheMicrophoneOpen() {
        val endOfWord = rate / 2
        val pcm = ShortArray(endOfWord + 4 * rate) { i ->
            val t = i.toDouble() / rate
            val gain = if (i < endOfWord) 185 + 130 * sin(2 * PI * 4 * t) else 100.0
            (gain * sin(2 * PI * 156.25 * t)).toInt().toShort()
        }
        val endpoint = OrionSpeechEndpoint { .1f }
        assertFalse(endpoint.observe(pcm, endOfWord + 2 * rate))
        assertTrue(endpoint.observe(pcm, pcm.size))
    }

    @Test fun fallbackRejectsSteadyHumButEndpointsModulatedVoicing() {
        for (modulated in listOf(false, true)) {
            val pcm = ShortArray(rate * 5) { index ->
                if (index >= rate) 0 else {
                    val time = index.toDouble() / rate
                    val gain = if (modulated) 100 + 95 * sin(2 * PI * 3 * time) else 180.0
                    (gain * sin(2 * PI * 150 * time)).toInt().toShort()
                }
            }
            for (confidence in listOf(null, .09f)) {
                val endpoint = OrionSpeechEndpoint { confidence }
                assertEquals(modulated, endpoint.observe(pcm, pcm.size))
                assertEquals(modulated, endpoint.utterance(pcm, pcm.size) != null)
            }
        }
    }
}
