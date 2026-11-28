package network.orion.voice.service

import java.io.Closeable
import kotlinx.coroutines.CancellationException

internal interface OrionLocalRecognition : Closeable {
    fun transcribe(pcm: ShortArray): String?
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
