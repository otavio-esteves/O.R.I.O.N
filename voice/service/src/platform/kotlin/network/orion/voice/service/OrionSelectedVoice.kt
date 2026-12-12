package network.orion.voice.service

import android.content.Context
import kotlinx.coroutines.withTimeoutOrNull
import network.orion.voice.ipc.OrionReminderSpeechProtocol as Speech

internal suspend fun openOrionSelectedVoice(context: Context) = openOrionPlatformVoice(context)

internal suspend fun speakOrionVoiceReply(context: Context, text: String, id: String): Boolean =
    withTimeoutOrNull(Speech.PLAYBACK_TIMEOUT_MS) {
        speakOrionPlatformOrBundled(text, id, { absent -> openOrionPlatformVoice(context, absent) }) {
            playOrionBundledVoiceReply(context, text)
        }
    } ?: false
