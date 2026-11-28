package network.orion.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.runBlocking
import network.orion.data.database.OrionDatabase
import network.orion.data.repository.OrionHomeAgenda
import network.orion.data.repository.readHomeAgenda
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionHomeAgendaTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test fun unrecoveredRuntimeHasNoAgendaSnapshot() = runBlocking {
        assertNull(OrionFoundationRuntime(app).homeAgenda(Instant.EPOCH))
    }

    @Test fun countsOpenTasksAndFindsNextPendingReminderFromTheRequestedInstant() {
        val db = Room.inMemoryDatabaseBuilder(app, OrionDatabase::class.java).build()
        try {
            val now = Instant.ofEpochMilli(100)
            assertEquals(OrionHomeAgenda(0, null), readHomeAgenda(db, now))

            val sql = db.openHelper.writableDatabase
            for ((index, status) in listOf("OPEN", "OPEN", "COMPLETED", "CANCELLED").withIndex()) {
                sql.execSQL("""INSERT INTO orion_tasks
                    (taskId, contentEnvelope, sensitivity, createdAt, updatedAt, status, version)
                    VALUES (?, X'00', 'SECRET', 0, 0, ?, 0)""", arrayOf(index.toString(), status))
            }
            val reminders = listOf(99 to "PENDING", 100 to "PENDING", 101 to "CANCELLED",
                102 to "FIRED", 130 to "PENDING", 120 to "PENDING")
            for ((at, status) in reminders) {
                sql.execSQL("""INSERT INTO orion_reminders
                    (reminderId, contentEnvelope, sensitivity, scheduledAt, zoneId, createdAt, updatedAt, status, precision, version)
                    VALUES (?, X'00', 'SECRET', ?, 'UTC', 0, 0, ?, 'UNSCHEDULED', 0)""",
                    arrayOf<Any>(at.toString(), at, status))
            }
            assertEquals(OrionHomeAgenda(2, now), readHomeAgenda(db, now))
            assertEquals(OrionHomeAgenda(2, Instant.ofEpochMilli(120)), readHomeAgenda(db, now.plusNanos(1)))
            assertEquals(OrionHomeAgenda(2, null), readHomeAgenda(db, Instant.ofEpochMilli(131)))
        } finally {
            db.close()
        }
    }
}
