package network.orion.voice.service

import kotlin.math.abs

/** A single user-initiated turn, measured in captured samples so empty reads never advance silence. */
internal class OrionSpeechEndpoint(private val neuralConfidence: ((ShortArray) -> Float?)? = null) {
    private val frame = ShortArray(OrionSileroVad.frameSamples)
    private var analyzed = 0
    private var neuralOnsetFrames = 0
    private var energyOnsetFrames = 0
    private var neuralSpeech = false
    private var firstSpeech = -1
    private var lastSpeechEnd = 0
    private var noiseLevel = 24.0
    private val recentLevels = DoubleArray(4)

    fun observe(pcm: ShortArray, size: Int): Boolean {
        while (analyzed + frame.size <= size) {
            pcm.copyInto(frame, 0, analyzed, analyzed + frame.size)
            val confidence = neuralConfidence?.invoke(frame)
            analyzed += frame.size
            val voicedByModel = confidence != null && confidence >= (if (neuralSpeech) .30f else .50f)
            neuralOnsetFrames = if (voicedByModel) neuralOnsetFrames + 1 else 0
            if (!neuralSpeech && neuralOnsetFrames >= 4) {
                neuralSpeech = true
                if (firstSpeech < 0) firstSpeech = analyzed - neuralOnsetFrames * frame.size
            }
            if (neuralSpeech && voicedByModel) {
                lastSpeechEnd = analyzed
                energyOnsetFrames = 0
            } else {
                // Silero can miss quiet words at either end of the same utterance.
                // Require sustained, changing voiced energy across the missed frames.
                val voiced = hasVoiceEnergy(firstSpeech >= 0)
                if (voiced) {
                    energyOnsetFrames++
                    if (energyOnsetFrames >= recentLevels.size) {
                        val quiet = recentLevels.min()
                        if (recentLevels.max() - quiet > maxOf(4.0, quiet * .12)) {
                            if (firstSpeech < 0) firstSpeech = analyzed - recentLevels.size * frame.size
                            lastSpeechEnd = analyzed
                        }
                    }
                } else energyOnsetFrames = 0
            }
            if (firstSpeech >= 0 && analyzed - lastSpeechEnd >= QUIET_SAMPLES) return true
        }
        return false
    }

    fun canFinishWithin(limit: Int): Boolean = firstSpeech >= 0 && lastSpeechEnd <= limit

    /** The recorder may observe the final pause after the decoder's audio limit. */
    fun finalUtterance(pcm: ShortArray, size: Int, limit: Int, manuallyFinished: Boolean): ShortArray? {
        if (!canFinishWithin(limit) || (!manuallyFinished && analyzed - lastSpeechEnd < QUIET_SAMPLES)) return null
        return utterance(pcm, minOf(size, limit))
    }

    /** Includes consonant onset, quiet word endings and all pauses within the utterance. */
    fun utterance(pcm: ShortArray, size: Int): ShortArray? {
        if (firstSpeech < 0) return null
        val energy = OrionVoiceActivityDetection.speechRange(pcm, size)
        // speechRange already includes padding. Extend it only where it would cut observed speech,
        // including words detected by the energy fallback when Silero is unavailable or misses them.
        val start = if (energy == null || firstSpeech < energy.first)
            (firstSpeech - PADDING).coerceAtLeast(0) else energy.first
        val end = if (energy == null || lastSpeechEnd > energy.last + 1)
            (lastSpeechEnd + PADDING).coerceAtMost(size) else energy.last + 1
        return pcm.copyOfRange(start, end)
    }

    private fun hasVoiceEnergy(started: Boolean): Boolean {
        var magnitude = 0L
        var crossings = 0
        var previous = frame.first()
        for (sample in frame) {
            magnitude += abs(sample.toInt())
            if ((previous < 0) != (sample < 0)) crossings++
            previous = sample
        }
        val level = magnitude.toDouble() / frame.size
        val threshold = maxOf(48.0, noiseLevel * (if (started) 1.4 else 2.0))
        val voiced = level >= threshold && crossings in 5..93
        if (!voiced) noiseLevel += (level - noiseLevel) / 20
        else recentLevels[energyOnsetFrames % recentLevels.size] = level
        return voiced
    }

    fun clear() {
        frame.fill(0)
        recentLevels.fill(0.0)
    }

    /** Select a decoder during the existing end-of-turn wait, using only captured speech. */
    fun shortTurnForRecognition(finished: Boolean = false): Boolean? = when {
        firstSpeech < 0 -> null
        lastSpeechEnd - firstSpeech > OrionVoiceActivityDetection.sampleRate * 3 -> false
        finished || analyzed - lastSpeechEnd >= OrionVoiceActivityDetection.sampleRate * 3 / 4 -> true
        else -> null
    }

    companion object {
        private const val QUIET_SAMPLES = 3 * OrionVoiceActivityDetection.sampleRate
        const val finalPauseSamples = ((QUIET_SAMPLES + OrionSileroVad.frameSamples - 1) /
            OrionSileroVad.frameSamples) * OrionSileroVad.frameSamples
        private const val PADDING = 2 * OrionVoiceActivityDetection.sampleRate / 5
    }
}
