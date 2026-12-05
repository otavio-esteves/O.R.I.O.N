package network.orion.voice.service

import java.io.Closeable
import java.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class OrionAmbientSegment(
    val pcm: ShortArray,
    val capturedAt: Instant,
    val queuedAt: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
)

/** Owns each received buffer through either decoder, including release of the preferred native runtime. */
internal suspend fun transcribeAmbientBatch(
    first: OrionAmbientSegment?,
    reserve: () -> Closeable?,
    open: suspend () -> OrionLocalRecognition?,
    receive: suspend () -> OrionAmbientSegment?,
    eligible: (OrionAmbientSegment) -> Boolean,
    decode: suspend (OrionLocalRecognition, OrionAmbientSegment) -> String?,
    unavailable: () -> Unit,
    publish: suspend (String, OrionAmbientSegment) -> Unit,
    fallback: suspend (OrionAmbientSegment, String?) -> Unit,
) {
    var pending = first
    var firstReading: String? = null
    try {
        if (first != null && !eligible(first)) return
        reserve()?.use {
            open()?.use { recognizer ->
                var segment = first ?: receive()
                while (segment != null) {
                    val received = segment
                    pending = received
                    currentCoroutineContext().ensureActive()
                    if (!eligible(received)) return
                    val text = optionalRecognition { decode(recognizer, received).orEmpty() }
                    if (text == null) {
                        unavailable()
                        break
                    }
                    // An empty hypothesis applies only to this speech segment. Keep the PCM
                    // for Whisper and leave Parakeet available for the next utterance.
                    if (text.isBlank()) break
                    if (needsPresenceReading(text, received.pcm.size)) {
                        firstReading = text
                        break
                    }
                    publish(text, received)
                    received.pcm.fill(0)
                    pending = null
                    segment = receive()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        pending?.let { if (eligible(it)) fallback(it, firstReading) }
    } finally {
        pending?.pcm?.fill(0)
    }
}
