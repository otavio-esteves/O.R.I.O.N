package network.orion.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import network.orion.data.database.OrionDatabase
import network.orion.feature.home.OrionHomeEntry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionArchiveObservationTest {
    @Test fun committedWritesRefreshTheirSectionAndResumeKeepsThePreviousPageUntilTheReadCompletes() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, OrionDatabase::class.java).build()
        val observed = OrionArchiveObservation()
        val reads = mutableMapOf<String, Int>()
        val releaseMemory = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        var resuming = false
        var failTasks = false
        fun watch() = launch {
            observed.observePages({ table -> db.archiveChanges(table) }) { section ->
                reads[section] = reads.getOrDefault(section, 0) + 1
                if (section == "Memórias") releaseMemory.await()
                if (resuming) resumed.await()
                val records = if (section == "Tarefas") {
                    if (failTasks) throw java.io.IOException()
                    db.openHelper.readableDatabase.query("SELECT taskId FROM orion_tasks ORDER BY createdAt DESC").use { row ->
                        buildList {
                            while (row.moveToNext()) {
                                val id = row.getString(0)
                                add(OrionArchiveRecord(OrionHomeEntry(id, section, id, "Tarefa", Instant.EPOCH)))
                            }
                        }
                    }
                } else emptyList()
                OrionArchivePage(records, emptyList())
            }
        }
        fun insert(id: String) = db.runInTransaction {
            db.openHelper.writableDatabase.execSQL("""INSERT INTO orion_tasks
                (taskId, contentEnvelope, sensitivity, createdAt, updatedAt, status, version)
                VALUES (?, X'00', 'PERSONAL', 0, 0, 'OPEN', 0)""", arrayOf(id))
        }
        suspend fun awaitState(predicate: () -> Boolean) = withTimeout(8_000) {
            while (!predicate()) delay(10)
        }
        var job = watch()
        try {
            assertNull(observed.page)
            awaitState { observed.page?.isLoaded("Tarefas") == true }
            assertFalse(checkNotNull(observed.page).isLoaded("Tudo"))
            assertFalse(checkNotNull(observed.page).isLoaded("Memórias"))
            releaseMemory.complete(Unit)
            awaitState { observed.page?.isLoaded("Tudo") == true }
            val initialReads = reads.toMap()
            insert("primeira")
            awaitState { observed.page?.records?.singleOrNull()?.entry?.id == "primeira" }
            assertEquals(initialReads + ("Tarefas" to initialReads.getValue("Tarefas") + 1), reads)
            failTasks = true
            insert("segunda")
            awaitState { observed.page?.unavailable == listOf("Tarefas") }
            failTasks = false
            insert("terceira")
            awaitState { observed.page?.records?.size == 3 }
            assertTrue(checkNotNull(observed.page).unavailable.isEmpty())
            job.cancelAndJoin()
            val previous = observed.page
            val readsBeforeResume = reads.getValue("Tarefas")
            insert("quarta")
            resuming = true
            job = watch()
            awaitState { reads.getValue("Tarefas") > readsBeforeResume }
            assertSame(previous, observed.page)
            resumed.complete(Unit)
            awaitState { observed.page?.records?.size == 4 }
        } finally {
            job.cancelAndJoin()
            db.close()
        }
    }
}
