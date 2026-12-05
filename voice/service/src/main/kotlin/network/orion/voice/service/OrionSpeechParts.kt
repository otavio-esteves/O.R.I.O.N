package network.orion.voice.service

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.ensureActive
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech

/** Keep whole short replies together. Long inputs prefer a sentence or word boundary. */
internal fun orionSpeechParts(text: String, limit: Int = 120): List<String> {
    require(limit >= 2)
    val parts = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        while (start < text.length && text[start].isWhitespace()) start++
        if (start == text.length) break
        val firstOfLongReply = start == 0 && text.length > limit
        val size = if (firstOfLongReply) minOf(80, limit) else limit
        var end = minOf(start + size, text.length)
        if (end < text.length) {
            if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            val space = (end downTo start + 1).firstOrNull { text[it].isWhitespace() }
            val sentence = if (firstOfLongReply) {
                // Keep a greeting with the following sentence. Start longer replies promptly.
                (start + 12..end).firstOrNull { text[it - 1] in ".!?…;" && text[it].isWhitespace() }
                    ?: (end downTo start + 30).firstOrNull { text[it - 1] == ',' && text[it].isWhitespace() }
            } else (end downTo start + 1).firstOrNull { text[it - 1] in ".!?…;" && text[it].isWhitespace() }
            end = sentence ?: space ?: end
        }
        parts += text.substring(start, end).trimEnd()
        start = end
    }
    return parts
}

/** The producer owns the native model. The channel and consumer own submitted PCM buffers. */
internal suspend fun playOrionSpeechParts(
    render: suspend (submit: suspend (ShortArray) -> Unit) -> Boolean,
    interrupted: Deferred<Int>,
    play: suspend (ShortArray) -> Int,
): Int = coroutineScope {
    if (interrupted.isCompleted) return@coroutineScope Speech.NOT_INVOKED
    val prepared = Channel<ShortArray>(capacity = 1, onUndeliveredElement = { it.fill(0) })
    val producer = async {
        try { render(prepared::send) } finally { prepared.close() }
    }
    var played = false
    try {
        while (true) {
            val pcm = select<ShortArray?> {
                interrupted.onAwait { null }
                prepared.onReceiveCatching { it.getOrNull() }
            } ?: break
            val outcome = try {
                currentCoroutineContext().ensureActive()
                if (interrupted.isCompleted) Speech.NOT_INVOKED else play(pcm)
            } finally { pcm.fill(0) }
            if (outcome != Speech.SPOKEN) return@coroutineScope if (played) Speech.UNKNOWN else outcome
            played = true
        }
        when {
            !played -> Speech.NOT_INVOKED
            interrupted.isCompleted || !producer.await() -> Speech.UNKNOWN
            else -> Speech.SPOKEN
        }
    } finally {
        producer.cancel()
        prepared.cancel()
    }
}
