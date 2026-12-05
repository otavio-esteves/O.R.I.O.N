package network.orion.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import network.orion.core.orchestrator.memories.MemoryGateway
import network.orion.core.orchestrator.reminders.ReminderGateway
import network.orion.core.orchestrator.tasks.TaskGateway
import network.orion.core.orchestrator.timers.TimerGateway
import network.orion.data.database.OrionDatabase

/** Room emits the initial state and subsequent committed changes, including writes from voice and recovery. */
internal fun OrionDatabase.archiveChanges(vararg tables: String): Flow<Unit> =
    invalidationTracker.createFlow(*tables).map { Unit }.conflate()

private val archiveTables = mapOf("Tarefas" to "orion_tasks", "Lembretes" to "orion_reminders",
    "Timers" to "orion_timers", "Memórias" to "orion_memories", "Conversas" to "orion_memories")
private val reviewTables = (archiveTables.values + "orion_action_requests" + "orion_memory_claims").distinct().toTypedArray()

/** Activity-owned cache. Stopping observation retains the last completed read during navigation. */
internal class OrionArchiveObservation {
    private val sections = mutableMapOf<String, OrionArchivePage>()
    private val publication = Mutex()
    var page by mutableStateOf<OrionArchivePage?>(null)
        private set
    var reviews by mutableStateOf(emptyList<ArchiveReview>())
        private set
    var reviewsUnavailable by mutableStateOf(false)
        private set

    suspend fun observePages(changes: (String) -> Flow<Unit>, read: suspend (String) -> OrionArchivePage) = coroutineScope {
        archiveTables.forEach { (section, table) ->
            launch {
                val unavailable = OrionArchivePage(emptyList(), listOf(section))
                changes(table).map { readArchivePart { read(section) } ?: unavailable }.catch {
                    if (it !is Exception || it is CancellationException || it is InterruptedException) throw it
                    emit(unavailable)
                }.collect { updated ->
                    publication.withLock {
                        val fresh = sections + (section to updated)
                        val merged = withContext(Dispatchers.Default) {
                            OrionArchivePage(fresh.values.flatMap { it.records }.sortedWith(archiveOrder),
                                fresh.values.flatMap { it.unavailable }, archiveTables.keys - fresh.keys)
                        }
                        currentCoroutineContext().ensureActive()
                        sections[section] = updated
                        page = merged
                    }
                }
            }
        }
    }

    suspend fun observeReviews(changes: Flow<Unit>, read: suspend () -> List<ArchiveReview>) {
        changes.map { readArchivePart(read) }.catch {
            if (it !is Exception || it is CancellationException || it is InterruptedException) throw it
            emit(null)
        }.collect { updated ->
            currentCoroutineContext().ensureActive()
            reviews = updated.orEmpty()
            reviewsUnavailable = updated == null
        }
    }
}

private suspend fun <T> readArchivePart(read: suspend () -> T): T? = try {
    read()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (interrupted: InterruptedException) {
    Thread.currentThread().interrupt()
    throw interrupted
} catch (_: Exception) {
    null
}

@Composable
internal fun rememberOrionArchive(
    runtime: OrionFoundationRuntime,
    ready: Boolean,
    recovery: Instant?,
    visible: Boolean,
    showReviews: Boolean,
    revision: Int,
    tasks: TaskGateway,
    timers: TimerGateway,
    memories: MemoryGateway,
    reminders: ReminderGateway,
): OrionArchiveObservation {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val observed = remember(runtime, ready, recovery) { OrionArchiveObservation() }
    var visited by remember(observed) { mutableStateOf(visible) }
    LaunchedEffect(observed, visible) { if (visible) visited = true }
    LaunchedEffect(observed, lifecycle, visited, revision) {
        if (ready && visited) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            observed.observePages({ table -> runtime.archiveChanges(table) }) { section ->
                readOrionArchiveSection(section, tasks, timers, memories, reminders)
            }
        }
    }
    LaunchedEffect(observed, lifecycle, showReviews, revision) {
        if (ready && showReviews) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            observed.observeReviews(runtime.archiveChanges(*reviewTables)) {
                readArchiveReviews(tasks, timers, memories, reminders)
            }
        }
    }
    return observed
}
