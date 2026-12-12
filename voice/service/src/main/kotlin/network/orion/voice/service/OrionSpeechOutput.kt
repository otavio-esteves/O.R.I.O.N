package network.orion.voice.service

import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech

internal const val ORION_PROCESSING_REPLY = "Só um instante."

internal interface OrionSpeechOutput : Closeable {
    suspend fun play(text: String, id: String, begin: () -> Boolean, interrupted: Deferred<Int>): Int
}

internal suspend fun speakOrionPlatformOrBundled(
    text: String,
    id: String,
    open: suspend (noOfflineVoice: () -> Unit) -> OrionSpeechOutput?,
    bundled: suspend () -> Boolean,
): Boolean {
    var noOfflineVoice = false
    val output = open { noOfflineVoice = true }
    if (output == null) return noOfflineVoice && text != ORION_PROCESSING_REPLY && bundled()
    return output.use { it.play(text, id, { true }, CompletableDeferred()) == Speech.SPOKEN }
}
