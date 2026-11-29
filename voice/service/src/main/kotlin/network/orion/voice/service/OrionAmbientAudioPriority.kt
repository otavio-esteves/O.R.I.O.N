package network.orion.voice.service

import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Both microphone clients live in :voice_session. Interactive turns can preempt ambient work. */
internal object OrionAmbientAudioPriority {
    val interactive = MutableStateFlow(false)
    val ambient = Mutex()
    private var decoding: Long? = null

    private var interactiveLeases = 0
    private var reminder: ReminderReservation? = null

    internal class ReminderReservation(private val onPreempt: () -> Unit) : Closeable {
        private val stopped = CompletableDeferred<Unit>()

        suspend fun preemptAndWait() {
            onPreempt()
            stopped.await()
        }

        override fun close() {
            synchronized(OrionAmbientAudioPriority) {
                if (reminder !== this) return
                reminder = null
                interactive.value = interactiveLeases > 0
            }
            stopped.complete(Unit)
        }
    }

    @Synchronized fun tryReserveReminder(onPreempt: () -> Unit): ReminderReservation? {
        if (interactiveLeases > 0 || reminder != null) return null
        return ReminderReservation(onPreempt).also {
            reminder = it
            interactive.value = true
            cancelDecode()
        }
    }

    suspend fun awaitAmbientRelease() {
        ambient.withLock { /* The ambient recorder relinquishes its microphone before this returns. */ }
    }

    suspend fun beginInteractive(): Closeable {
        val reading = synchronized(this) {
            interactiveLeases++
            interactive.value = true
            cancelDecode()
            reminder
        }
        val released = java.util.concurrent.atomic.AtomicBoolean()
        val lease = Closeable {
            synchronized(this) {
                if (released.compareAndSet(false, true)) interactive.value = --interactiveLeases > 0 || reminder != null
            }
        }
        try {
            reading?.preemptAndWait()
            awaitAmbientRelease()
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
