package network.orion.voice.service

import kotlin.math.abs

private const val frameSamples = OrionVoiceActivityDetection.sampleRate / 100
private const val quietLevel = 48f / 32768
private val wordPiece = Regex(""".*\p{L}.*""")
private val repeatedAlternative = Regex(
    """(Oriental|Oriente|Oriundo|Reunião|Olá|Oi|Orion)(?: \1)+ (Orion[.!?]?)""",
    RegexOption.IGNORE_CASE,
)

/** Parakeet can emit repeated hotwords in its 80 ms encoder steps before speech starts. */
internal fun nameAfterSilentRepetitions(
    text: String,
    tokens: Array<String>,
    timestamps: FloatArray,
    samples: FloatArray,
): String {
    val repeated = repeatedAlternative.matchEntire(text) ?: return text
    if (tokens.size != timestamps.size || tokens.size < 5) return text
    val last = tokens.indexOfLast(wordPiece::matches)
    if (last < 3 || tokens[last - 2].trimStart(' ', '▁') != "O" ||
        tokens[last - 1] != "ri" || tokens[last] != "on") return text
    if (timestamps.any { !it.isFinite() || it < 0f || it > samples.size.toFloat() / OrionVoiceActivityDetection.sampleRate } ||
        (1..last).any { timestamps[it] < timestamps[it - 1] }) return text

    val frames = BooleanArray(samples.size / frameSamples) { i ->
        var magnitude = 0f
        for (j in i * frameSamples until (i + 1) * frameSamples) magnitude += abs(samples[j])
        magnitude / frameSamples > quietLevel
    }
    val onset = (0 until frames.lastIndex).firstOrNull { frames[it] && frames[it + 1] } ?: return text
    if (timestamps[last - 3] > onset * .01f - .08f) return text

    // At least two pieces of the final name must have nearby voiced energy,
    // with two encoder steps between them. A name emitted entirely in silence is discarded.
    fun supported(time: Float): Boolean {
        val position = (time * 100).toInt()
        if (position + 1 < onset) return false
        val nearby = maxOf(0, position - 8) until minOf(frames.lastIndex, position + 8)
        return nearby.any { frames[it] && frames[it + 1] }
    }
    val times = (last - 2..last).map { timestamps[it] }.filter(::supported)
    if (times.size < 2 || times.last() - times.first() < .15f) return text
    return repeated.groupValues[2]
}
