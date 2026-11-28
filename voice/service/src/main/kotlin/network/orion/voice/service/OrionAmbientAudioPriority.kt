package network.orion.voice.service

import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Both microphone clients live in :voice_session. Interactive turns can preempt ambient work. */
internal object OrionAmbientAudioPriority {
    val interactive = MutableStateFlow(false)
    val ambient = Mutex()
    private var decoding: Long? = null

    private var interactiveLeases = 0

    suspend fun beginInteractive(): Closeable {
        synchronized(this) {
            interactiveLeases++
            interactive.value = true
            cancelDecode()
        }
        val released = java.util.concurrent.atomic.AtomicBoolean()
        val lease = Closeable {
            synchronized(this) {
                if (released.compareAndSet(false, true)) interactive.value = --interactiveLeases > 0
            }
        }
        try {
            ambient.withLock { /* Wait for the ambient recorder to release the microphone. */ }
            return lease
        } catch (failure: Exception) {
            lease.close()
            throw failure
        }
    }

    @Synchronized
    fun beginDecode(operation: Long): Boolean {
        if (interactive.value) return false
        check(decoding == null)
        decoding = operation
        return true
    }

    @Synchronized
    fun endDecode() { decoding = null }

    @Synchronized
    fun decodeInProgress() = decoding != null

    @Synchronized
    fun cancelDecode() {
        val operation = decoding ?: return
        try { OrionWhisper.cancel(operation) } catch (_: LinkageError) { }
    }
}
