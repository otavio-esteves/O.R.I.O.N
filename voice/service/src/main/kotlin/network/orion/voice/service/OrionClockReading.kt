package network.orion.voice.service

import java.util.Locale

private val numericHalfHour = Regex("""\b(1[0-2]|0?[1-9])[h:]30[.!?…]*$""", RegexOption.IGNORE_CASE)
private val hourWords = listOf("uma", "duas", "três", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
private val spokenHalfHour = Regex("""\b(${hourWords.joinToString("|")}) e meia[.!?…]*$""", RegexOption.IGNORE_CASE)

/** Conflicting readings must end the turn before a fallback can submit a guess. */
internal open class OrionUncertainSpeech : Exception()
internal class OrionUncertainClock : OrionUncertainSpeech()

private val thenOpening = Regex("""^ent[ãa]o\b""", RegexOption.IGNORE_CASE)
private val negative = Regex("""\bn[ãa]o\b""", RegexOption.IGNORE_CASE)
private val appointment = Regex("""\b(?:reuni[ãa]o|consulta|compromisso)\b""", RegexOption.IGNORE_CASE)
private val reminder = Regex("""\b(?:lembrete|me lembra[r]?|me lembre|lembre-me)\b""", RegexOption.IGNORE_CASE)

/**
 * In short PT-BR turns the decoder can hear "não" as "então" or lose question intonation.
 * Compare a 200 ms silent tail with a slower reading of the original. Accept only a more
 * restrictive interpretation with identical words, allowing a different comma at a pause.
 */
internal fun rereadShortStatement(original: String?, samples: FloatArray, decode: (FloatArray) -> String?): String? {
    if (original == null || '?' in original || negative.containsMatchIn(original)) return null
    val then = thenOpening.containsMatchIn(original)
    if (!then && !reminder.containsMatchIn(original) &&
        (!appointment.containsMatchIn(original) || numericHalfHour.containsMatchIn(original))) return null
    fun clause(text: String) = text.trimEnd('.', '!', '?').replace(", ", " ").lowercase(Locale.ROOT)
    val words = clause(original)
    val negated = if (then) words.replaceFirst(thenOpening, "não") else "não $words"
    fun candidate(text: String?): String? {
        if (text == null) return null
        val body = clause(text)
        return when {
            body == negated -> body
            body == words && text.endsWith('?') -> "$body?"
            else -> null
        }
    }
    val padded = samples.copyOf(samples.size + OrionVoiceActivityDetection.sampleRate / 5)
    val reading = try { optionalRecognition { decode(padded) } } finally { padded.fill(0f) }
    val change = candidate(reading) ?: return null
    if (candidate(decodeSlower(samples, decode)) != change) throw OrionUncertainSpeech()
    return reading
}

/** A short Parakeet beam may insert a digit while formatting the spoken hour as a clock. */
internal fun rereadNumericHalfHour(original: String?, samples: FloatArray, decode: (FloatArray) -> String?): String? {
    val clock = original?.let { numericHalfHour.find(it) } ?: return null
    val prefix = original.substring(0, clock.range.first).trimEnd { !it.isLetterOrDigit() }
    val hour = hourWords[clock.groupValues[1].toInt() - 1]
    fun alternative(text: String?): String? {
        if (text == null) return null
        val spoken = spokenHalfHour.find(text) ?: numericHalfHour.find(text) ?: return null
        val before = text.substring(0, spoken.range.first).trimEnd { !it.isLetterOrDigit() }
        if (!prefix.equals(before, ignoreCase = true) || ('?' in original) != ('?' in text)) return null
        val token = spoken.groupValues[1]
        val alternativeHour = token.toIntOrNull()?.let { hourWords[it - 1] } ?: token.lowercase(Locale.ROOT)
        return alternativeHour.takeUnless { it == hour }
    }
    val smoothed = smoothSpeech(samples)
    val reading = try { optionalRecognition { decode(smoothed) } } finally { smoothed.fill(0f) }
    val revisedHour = alternative(reading) ?: return null
    // Keep the candidate only when slowing the original PCM independently supports the same spoken hour.
    if (alternative(decodeSlower(samples, decode)) != revisedHour) throw OrionUncertainClock()
    return reading
}

private fun decodeSlower(samples: FloatArray, decode: (FloatArray) -> String?): String? {
    val slower = FloatArray((samples.size * 25 + 21) / 22) { index ->
        val position = index * 22
        val left = position / 25
        val right = (left + 1).coerceAtMost(samples.lastIndex)
        samples[left] + (samples[right] - samples[left]) * (position % 25 / 25f)
    }
    return try { optionalRecognition { decode(slower) } } finally { slower.fill(0f) }
}

/** Three-tap low-pass filter on ephemeral PCM, with zero extension at the boundaries. */
internal fun smoothSpeech(samples: FloatArray) = FloatArray(samples.size) { i ->
    ((if (i == 0) 0f else samples[i - 1]) + 2f * samples[i] +
        (if (i == samples.lastIndex) 0f else samples[i + 1])) * .25f
}
