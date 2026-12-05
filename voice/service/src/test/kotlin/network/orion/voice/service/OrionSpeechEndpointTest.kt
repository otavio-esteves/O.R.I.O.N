package network.orion.voice.service

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class OrionSpeechEndpointTest {
    private val frame = OrionSileroVad.frameSamples
    private val rate = OrionVoiceActivityDetection.sampleRate
    private val thresholdFrames = (3 * rate + frame - 1) / frame

    @Test fun aDeadlineDuringSpeechDoesNotCommitAPartialTurn() {
        for (limit in listOf(8 * rate, 16 * rate)) {
            val pcm = ShortArray(limit) { 600 }
            val endpoint = OrionSpeechEndpoint { .9f }
            // A full buffer and a recorder timeout during a shorter read used to
            // produce the same final PCM as an explicit press of Finish.
            assertFalse(endpoint.observe(pcm, pcm.size - frame))
            assertNull(endpoint.finalUtterance(pcm, pcm.size - frame, limit, manuallyFinished = false))
            assertFalse(endpoint.observe(pcm, pcm.size))
            assertNull(endpoint.finalUtterance(pcm, pcm.size, limit, manuallyFinished = false))
            assertArrayEquals(pcm, endpoint.finalUtterance(pcm, pcm.size, limit, manuallyFinished = true))
        }
    }

    @Test fun theLastWordAtTheLimitCanFinishWithSilenceOutsideTheDecoderBuffer() {
        for (limit in listOf(8 * rate, 16 * rate)) {
            val pcm = ShortArray(limit + thresholdFrames * frame)
            pcm.fill(600, 0, limit)
            val endpoint = OrionSpeechEndpoint { if (it.first() == 600.toShort()) .9f else 0f }
            assertFalse(endpoint.observe(pcm, limit))
            assertTrue(endpoint.observe(pcm, pcm.size))
            assertArrayEquals(pcm.copyOf(limit), endpoint.finalUtterance(pcm, pcm.size, limit, manuallyFinished = false))
        }
    }

    @Test fun speechResumingAcrossTheLimitCannotSubmitOnlyTheFirstPart() {
        val limit = 8 * rate
        val pcm = ShortArray(limit + rate) { 600 }
        pcm.fill(0, limit - rate, limit + 4 * frame)
        val endpoint = OrionSpeechEndpoint { if (it.first() == 600.toShort()) .9f else 0f }
        assertFalse(endpoint.observe(pcm, pcm.size))
        assertNull(endpoint.finalUtterance(pcm, pcm.size, limit, manuallyFinished = false))
        assertNull(endpoint.finalUtterance(pcm, pcm.size, limit, manuallyFinished = true))
    }

    @Test fun selectsTheShortRecognitionProfileOnlyAfterSpeechPausesOrEnds() {
        var confidence = 0f
        val endpoint = OrionSpeechEndpoint { confidence }
        val pcm = ShortArray(4 * rate)
        endpoint.observe(pcm, 8 * frame)
        assertNull(endpoint.shortTurnForRecognition(finished = true))
        confidence = .9f
        endpoint.observe(pcm, 22 * frame)
        assertNull(endpoint.shortTurnForRecognition())
        assertEquals(true, endpoint.shortTurnForRecognition(finished = true))
        confidence = 0f
        endpoint.observe(pcm, 46 * frame)
        assertEquals(true, endpoint.shortTurnForRecognition())
        confidence = .9f
        endpoint.observe(pcm, pcm.size)
        assertEquals(false, endpoint.shortTurnForRecognition())
    }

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

    @Test fun softSpeechAfterARecognizedWordKeepsTheTurnOpenUntilTheActualPause() {
        val loudFrames = 12
        val softFrames = 130
        val wordEnd = (loudFrames + softFrames) * frame
        val pcm = ShortArray(wordEnd + 4 * rate) { i ->
            val seconds = i.toDouble() / rate
            val gain = when {
                i < loudFrames * frame -> 1_200.0
                i < wordEnd -> 260 + 140 * sin(2 * PI * 3 * seconds)
                else -> 100.0 // steady room hum
            }
            (gain * sin(2 * PI * 156.25 * seconds)).toInt().toShort()
        }
        var evaluated = 0
        val endpoint = OrionSpeechEndpoint { if (evaluated++ < loudFrames) .85f else .10f }
        val stopped = (frame..pcm.size step frame).first { endpoint.observe(pcm, it) }

        assertTrue("Stopped during the quiet continuation", stopped >= wordEnd + 2 * rate)
        val audio = checkNotNull(endpoint.utterance(pcm, stopped))
        assertTrue(audio.size >= wordEnd)
        assertArrayEquals(pcm.copyOf(wordEnd), audio.copyOfRange(0, wordEnd))
    }

    @Test fun modelOnsetAfterAShortPausePreservesTheFirstQuietWord() {
        val pcm = ShortArray(2 * rate) { i ->
            val seconds = i.toDouble() / rate
            val gain = when {
                i < rate / 2 -> 132 + 50 * sin(2 * PI * 4 * seconds)
                i < 3 * rate / 2 -> 150.0
                else -> 1_200.0
            }
            (gain * sin(2 * PI * 156.25 * seconds)).toInt().toShort()
        }
        var analyzed = 0
        val endpoint = OrionSpeechEndpoint {
            analyzed += frame
            if (analyzed > 3 * rate / 2) .85f else .10f
        }
        assertFalse(endpoint.observe(pcm, pcm.size))
        assertArrayEquals(pcm, endpoint.utterance(pcm, pcm.size))
    }

    @Test fun quietWordsAroundALoudMiddleSurviveWithoutNeuralDetection() {
        val pcm = ShortArray(4 * rate) { i ->
            val t = i.toDouble() / rate
            val gain = when {
                t in .2..1.15 || t in 2.0..3.1 -> 144 + 24 * sin(2 * PI * 4 * t)
                t in 1.25..1.9 -> 1_200.0
                else -> 120.0 // steady background raises the whole-recording energy threshold
            }
            (gain * sin(2 * PI * 156.25 * t)).toInt().toShort()
        }
        for (confidence in listOf(null, .1f)) {
            val endpoint = OrionSpeechEndpoint { confidence }
            assertFalse(endpoint.observe(pcm, pcm.size))
            val speech = checkNotNull(endpoint.utterance(pcm, pcm.size))
            val lastWordEnd = 31 * rate / 10
            assertTrue(speech.size >= lastWordEnd)
            assertArrayEquals(pcm.copyOf(lastWordEnd), speech.copyOf(lastWordEnd))
            assertTrue(speech.size < pcm.size)
        }
    }

    @Test fun keepsTheExistingCropWhenItAlreadyContainsAllDetectedSpeech() {
        val first = 25
        val end = 69
        val pcm = ShortArray(100 * frame) { i -> if (i / frame in 35..58) 1_200 else 30 }
        var position = 0
        val endpoint = OrionSpeechEndpoint { if (position++ in first until end) .8f else .05f }
        assertFalse(endpoint.observe(pcm, pcm.size))
        val crop = checkNotNull(OrionVoiceActivityDetection.speechRange(pcm, pcm.size))
        assertTrue(first * frame in crop && end * frame - 1 in crop)
        assertArrayEquals(pcm.copyOfRange(crop.first, crop.last + 1), endpoint.utterance(pcm, pcm.size))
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
