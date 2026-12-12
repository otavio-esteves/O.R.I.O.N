package network.orion.voice.service

import kotlin.math.abs

/** Keeps at most eight seconds of PCM per chunk. */
internal class OrionAmbientSpeechBuffer(
    private val frameSamples: Int = OrionVoiceActivityDetection.frameSamples,
) {
    private val preRoll = Array(frames(300)) { ShortArray(frameSamples) }
    private val onsetFrames = frames(60)
    private val minSpeechFrames = frames(160)
    private val endFrames = frames(1_200)
    private val trailingFrames = frames(800)
    private val pcm = ShortArray(OrionVoiceActivityDetection.maxSamples / frameSamples * frameSamples)
    private var preRollEnd = 0
    private var preRollSize = 0
    private var onset = 0
    private var size = 0
    private var voicedFrames = 0
    private var quietFrames = 0
    private var continuing = false
    private var noiseFloor = 24.0
    private var quietestSpeechFrame = Double.POSITIVE_INFINITY
    private var loudestSpeechFrame = 0.0

    val confirmedSpeech: Boolean get() = voicedFrames >= minSpeechFrames && hasVaryingLevel()

    fun accept(frame: ShortArray, confidence: Float? = null): ShortArray? {
        require(frame.size == frameSamples)
        val level = frame.sumOf { abs(it.toInt()) }.toDouble() / frameSamples
        if (size == 0) {
            frame.copyInto(preRoll[preRollEnd])
            preRollEnd = (preRollEnd + 1) % preRoll.size
            preRollSize = minOf(preRollSize + 1, preRoll.size)
            val threshold = if (continuing) speechThreshold() else maxOf(60.0, noiseFloor * 2.0)
            val confidenceThreshold = if (continuing) 0.30f else 0.50f
            val voiced = confidence?.let { it >= confidenceThreshold } ?: (level >= threshold)
            if (!voiced) {
                onset = 0
                continuing = false
                if (confidence == null) noiseFloor += (level - noiseFloor) / 16
                return null
            }
            if (++onset < onsetFrames && !continuing) return null
            repeat(preRollSize) { offset ->
                val index = (preRollEnd - preRollSize + offset + preRoll.size) % preRoll.size
                append(preRoll[index])
                preRoll[index].fill(0)
            }
            preRollSize = 0
            voicedFrames = onset
            quietestSpeechFrame = level
            loudestSpeechFrame = level
            return null
        }

        val voiced = confidence?.let { it >= 0.30f } ?: (level >= speechThreshold())
        if (voiced) {
            voicedFrames++
            quietFrames = 0
            quietestSpeechFrame = minOf(quietestSpeechFrame, level)
            loudestSpeechFrame = maxOf(loudestSpeechFrame, level)
        } else quietFrames++
        append(frame)
        val pauseNearLimit = size >= pcm.size * 3 / 4 && quietFrames >= minSpeechFrames
        if (size < pcm.size && quietFrames < endFrames && !pauseNearLimit) return null
        // Periodic electrical or motor noise can score as speech. Speech changes the envelope
        // across voiced frames, including when it is quiet.
        val detected = voicedFrames >= minSpeechFrames && (confidence == null || hasVaryingLevel())
        // Wait through a possible pause before a spoken time. Only the final
        // silence is shortened for decoding, never a pause inside the sentence.
        val trailingExcess = (quietFrames - trailingFrames).coerceAtLeast(0)
        val result = if (detected || continuing) pcm.copyOf(size - trailingExcess * frameSamples) else null
        continuing = result != null && size == pcm.size && quietFrames == 0
        clearUtterance()
        return result
    }

    private fun speechThreshold() = maxOf(45.0, noiseFloor * 1.4)

    private fun hasVaryingLevel() =
        loudestSpeechFrame - quietestSpeechFrame > maxOf(1.0, quietestSpeechFrame * 0.07)

    private fun frames(milliseconds: Int): Int =
        (OrionVoiceActivityDetection.sampleRate * milliseconds / 1_000 + frameSamples - 1) / frameSamples

    private fun append(frame: ShortArray) {
        frame.copyInto(pcm, size)
        size += frameSamples
    }

    private fun clearUtterance() {
        pcm.fill(0, toIndex = size)
        size = 0
        onset = 0
        voicedFrames = 0
        quietFrames = 0
        quietestSpeechFrame = Double.POSITIVE_INFINITY
        loudestSpeechFrame = 0.0
    }

    fun clear() {
        clearUtterance()
        preRoll.forEach { it.fill(0) }
        preRollEnd = 0
        preRollSize = 0
        continuing = false
        noiseFloor = 24.0
    }
}
