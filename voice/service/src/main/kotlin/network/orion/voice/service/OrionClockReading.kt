package network.orion.voice.service

import java.util.Locale

private val numericHalfHour = Regex("""\b(1[0-2]|0?[1-9])[h:]30[.!?…]*$""", RegexOption.IGNORE_CASE)
private val hourWords = listOf("uma", "duas", "três", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
private val spokenHalfHour = Regex("""\b(${hourWords.joinToString("|")}) e meia[.!?…]*$""", RegexOption.IGNORE_CASE)

/** The PCM supports conflicting clocks. End this turn before a fallback can submit either one. */
internal class OrionUncertainClock : Exception()

/** A short Parakeet beam may insert a digit while formatting the spoken hour as a clock. */
internal fun rereadNumericHalfHour(original: String?, samples: FloatArray, decode: (FloatArray) -> String?): String? {
    val clock = original?.let { numericHalfHour.find(it) } ?: return null
    val prefix = original.substring(0, clock.range.first).trimEnd { !it.isLetterOrDigit() }
    val hour = hourWords[clock.groupValues[1].toInt() - 1]
    fun alternative(text: String?): String? {
        val spoken = text?.let { spokenHalfHour.find(it) } ?: return null
        val before = text.substring(0, spoken.range.first).trimEnd { !it.isLetterOrDigit() }
        if (!prefix.equals(before, ignoreCase = true) || ('?' in original) != ('?' in text)) return null
        return spoken.groupValues[1].lowercase(Locale.ROOT).takeUnless { it == hour }
    }
    val smoothed = smoothSpeech(samples)
    val reading = try { optionalRecognition { decode(smoothed) } } finally { smoothed.fill(0f) }
    val revisedHour = alternative(reading) ?: return null
    // Keep the candidate only when slowing the original PCM independently supports the same spoken hour.
    val slower = FloatArray((samples.size * 25 + 21) / 22) { index ->
        val position = index * 22
        val left = position / 25
        val right = (left + 1).coerceAtMost(samples.lastIndex)
        samples[left] + (samples[right] - samples[left]) * (position % 25 / 25f)
    }
    val corroboration = try { optionalRecognition { decode(slower) } } finally { slower.fill(0f) }
    if (alternative(corroboration) != revisedHour) throw OrionUncertainClock()
    return reading
}

/** Three-tap low-pass filter on ephemeral PCM, with zero extension at the boundaries. */
internal fun smoothSpeech(samples: FloatArray) = FloatArray(samples.size) { i ->
    ((if (i == 0) 0f else samples[i - 1]) + 2f * samples[i] +
        (if (i == samples.lastIndex) 0f else samples[i + 1])) * .25f
}
