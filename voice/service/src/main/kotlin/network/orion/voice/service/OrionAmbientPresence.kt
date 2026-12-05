package network.orion.voice.service

import java.text.Normalizer
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val ORION_AMBIENT_PRESENCE_REPLY = "Estou aqui."

/** Matches a complete question addressed to the already-running listener. */
internal class OrionAmbientPresence(private val timeSource: TimeSource = TimeSource.Monotonic) {
    private var lastReply: TimeMark? = null

    fun matches(text: String, captured: TimeMark): Boolean {
        if (!canReply(captured) || text.length !in 1..96 || text.any(Char::isISOControl)) return false
        val normalized = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(accents, "").replace(spacedName, "orion").replace(punctuation, " ")
            .trim().replace(spaces, " ")
        return question.matches(normalized)
    }

    fun beginReply(captured: TimeMark): Boolean {
        if (!canReply(captured)) return false
        lastReply = timeSource.markNow()
        return true
    }

    private fun canReply(captured: TimeMark) = captured.elapsedNow() in Duration.ZERO..20.seconds &&
        (lastReply?.elapsedNow()?.let { it >= 8.seconds } ?: true)

    private companion object {
        // The multilingual recognizer can transcribe the final word as "ahí".
        const val presenceWords = "(?:voce )?(?:esta|ta) (?:por )?ah?i"
        val question = Regex("(?:(?:oi|ei) )?orion $presenceWords|$presenceWords orion")
        val accents = Regex("\\p{M}+")
        val spacedName = Regex("\\bo\\.r\\.i\\.o\\.n\\.?(?=[ ,.!?]|$)")
        val punctuation = Regex("[,.!?]+")
        val spaces = Regex(" +")
    }
}
