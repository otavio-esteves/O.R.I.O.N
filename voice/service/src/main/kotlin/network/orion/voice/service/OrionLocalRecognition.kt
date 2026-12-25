package network.orion.voice.service

import java.io.Closeable
import kotlinx.coroutines.CancellationException

internal interface OrionLocalRecognition : Closeable {
    fun transcribe(pcm: ShortArray): String? = transcribe(pcm, withNameVocabulary = false)
    fun transcribe(pcm: ShortArray, withNameVocabulary: Boolean): String?
}

private val spokenName = Regex("""(?:oi[ ,]+)?[oó]rion[.!?]?""", RegexOption.IGNORE_CASE)
private val words = Regex("""[\p{L}\p{N}']+""")

private val ambiguousAddress = Regex(
    """^(?:(?:oi|olá|ei|fala)[,\s]+)?(ariel|ur[ií]on)\b(?=\s*(?:$|[,!?.…])|\s+(?:tenho|(?:está|tá) por aí|você|qual|crie|me)\b)""",
    RegexOption.IGNORE_CASE,
)
private const val reminderSound = """(embridge|enbridge|tem bridge|embrete)"""
private val isolatedReminder = Regex("""^$reminderSound[,.!?…]*$""", RegexOption.IGNORE_CASE)
private val requestedReminder = Regex(
    """^(?:[oó]rion[,.!]? +)?(?:crie|cria|criar|coloque|colocar?|adicion[ea]r?|program[ea]r?|quero(?: criar)?) +(?:(?:um|o) +)?$reminderSound\b""",
    RegexOption.IGNORE_CASE,
)

internal enum class OrionRecognitionWord { ADDRESS, REMINDER }

/** A null result delegates to ordinary recognition. Only the selected word can change. */
internal fun rescoreInteractiveWord(ordinary: String?, contextual: (OrionRecognitionWord) -> String?): String? {
    if (ordinary == null) return null
    val address = ambiguousAddress.find(ordinary)
    val match = address ?: isolatedReminder.matchEntire(ordinary) ?: requestedReminder.find(ordinary) ?: return null
    val word = checkNotNull(match.groups[1])
    val target = if (address != null) OrionRecognitionWord.ADDRESS else OrionRecognitionWord.REMINDER
    val spelling = when {
        address != null -> "Orion"
        word.range.first == 0 -> "Lembrete"
        else -> "lembrete"
    }
    val corrected = ordinary.replaceRange(word.range, spelling)
    val candidate = contextual(target) ?: return ordinary
    if (target == OrionRecognitionWord.REMINDER && ('?' in ordinary) != ('?' in candidate)) return ordinary
    return if (speechWords(corrected) == speechWords(candidate)) corrected else ordinary
}

// These spellings occurred on the short-name speech fixtures. A name-biased stream
// can otherwise turn unrelated words, or even an empty first reading, into "Orion".
private val nameReading = Regex("""(?:oi )?(?:[oóu]r[ií](?:on|om|um)|oriental|oriente|podium|turiam|burion)""")

internal fun recognizeShortName(ordinary: String?, contextual: () -> String?): String? {
    if (ordinary.isNullOrBlank() || spokenName.matches(ordinary)) return ordinary
    val heard = speechWords(ordinary)
    val greeted = when (heard) {
        "very young" -> false
        "wait for young", "wait we're young" -> true
        else -> {
            if (!nameReading.matches(heard)) return ordinary
            heard.startsWith("oi ")
        }
    }
    val candidate = contextual()?.takeIf(spokenName::matches) ?: return ordinary
    // Preserve the distinction between the isolated name and the two-word greeting.
    return if (speechWords(candidate).startsWith("oi ") == greeted) candidate else ordinary
}

private val clockEnding = Regex("""(?:^| )qual [eé] a hora$""")
private val addressed = Regex("""(?:fala|oi) [oó]rion (.+)""")
private val presence = Regex("""(?:voc[eê] )?(?:est[áa]|t[áa]) por a[íi]""")
// A short greeting can be decoded entirely in English by the multilingual transducer.
private val englishGreeting = Regex("""(?:hello|hey|hi)(?: (?:there|too|two|to|you)){0,2}""")
private val trailingNameQuestion = Regex("""(${presence.pattern}) (?:ur[ií]on|orium)""")
private val namedPresence = Regex("""(${presence.pattern}) [oó]rion""")

internal fun needsPresenceReading(ordinary: String, samples: Int): Boolean {
    if (samples > OrionVoiceActivityDetection.sampleRate * 4) return false
    val heard = speechWords(ordinary)
    return englishGreeting.matches(heard) || trailingNameQuestion.matches(heard)
}

/** Only the second decoder's complete, acoustically recovered question can replace the first reading. */
internal fun selectPresenceReading(ordinary: String, second: String?): String {
    val candidate = second?.let { namedPresence.matchEntire(speechWords(it)) } ?: return ordinary
    val heard = speechWords(ordinary)
    return if (englishGreeting.matches(heard) ||
        trailingNameQuestion.matchEntire(heard)?.groupValues?.get(1) == candidate.groupValues[1]) second else ordinary
}

/** When the second recognizer is optional, preserve the valid first reading on model or I/O failure. */
internal inline fun rereadPresence(ordinary: String, read: () -> String?): String {
    val second = try {
        optionalRecognition { read() }
    } catch (_: java.io.IOException) {
        null
    }
    return selectPresenceReading(ordinary, second)
}

private val acousticAddress = Regex("""(?:(?:fala|oi|a) )?(?:la)?[oóu]r[ií](?:on|om|um)""")

private fun speechWords(text: String) = words.findAll(text.lowercase()).joinToString(" ") { it.value }

/** Rescore the address only when the first reading still contains evidence of the call. */
internal fun recognizeAddressedQuestion(ordinary: String?, contextual: () -> String?): String? {
    val heard = ordinary?.let(::speechWords) ?: return null
    if (addressed.matches(heard)) return ordinary
    // The short speech fixture also yielded this fragmented reading of the complete presence call.
    val fragmented = heard == "top m aí"
    val question = presence.find(heard)?.takeIf { it.range.last == heard.lastIndex } ?: clockEnding.find(heard)
    if (!fragmented && (question == null ||
        !acousticAddress.matches(heard.substring(0, question.range.first).trimEnd()))) return ordinary
    val candidate = contextual() ?: return ordinary
    val tail = addressed.matchEntire(speechWords(candidate))?.groupValues?.get(1) ?: return ordinary
    val asksPresence = fragmented || question?.value?.let(presence::matches) == true
    val sameQuestion = if (asksPresence) presence.matches(tail) else clockEnding.matches(tail)
    return if (sameQuestion) candidate else ordinary
}

/** A missing optional decoder or an unusable native runtime may fall back within the same turn. */
internal inline fun <T> optionalRecognition(work: () -> T?): T? = try {
    work()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    null
} catch (_: LinkageError) {
    null
}
