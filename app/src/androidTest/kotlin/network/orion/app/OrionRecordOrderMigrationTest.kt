package network.orion.app

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import network.orion.data.database.OrionDatabase
import network.orion.data.database.OrionDatabaseMigrations
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionRecordOrderMigrationTest {
    @get:Rule val migrations = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), OrionDatabase::class.java)

    @Test fun upgradePreservesRecordsAndPagesByCreationAcrossTiesAndDeletedCursors() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "orion_record_order_${UUID.randomUUID()}.db"
        val ids = (1L..103L).map { UUID(0, it).toString() }
        val tables = mapOf("orion_tasks" to "taskId", "orion_reminders" to "reminderId",
            "orion_memories" to "memoryId", "orion_timers" to "timerId")
        try {
            migrations.createDatabase(name, 14).use { db ->
                ids.forEachIndexed { index, id ->
                    // The two newest entries tie on creation. Updates and the reminder's scheduled time run in reverse.
                    val created = minOf(index + 1, 102).toLong()
                    insertLegacyRows(db, id, created)
                }
                db.execSQL("UPDATE orion_memories SET userConfirmed = 0 WHERE memoryId = ?", arrayOf(ids[2]))
            }
            migrations.runMigrationsAndValidate(name, 15, true, OrionDatabaseMigrations.MIGRATION_14_15).close()
            val db = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
            try {
                val sql = db.openHelper.writableDatabase
                fun pages(before: Long, after: String?, size: Int) = listOf(
                    db.tasks().page(before, after, size).map { it.taskId },
                    db.reminders().page(before, after, size).map { it.reminderId },
                    db.timers().page(before, after, size).map { it.timerId },
                    db.memories().page(before, after, size).map { it.memoryId },
                )
                val first = listOf(ids[101], ids[102]) + ids.take(101).asReversed()
                for (page in pages(Long.MAX_VALUE, null, 100)) assertEquals(first.take(100), page)
                assertArrayEquals(byteArrayOf(9), db.tasks().find(ids.first())!!.contentEnvelope)
                assertEquals(7L, db.reminders().find(ids.first())!!.version)
                val anchor = first[99]
                val cursorTime = db.tasks().find(anchor)!!.createdAt
                for ((table, idColumn) in tables) {
                    sql.execSQL("DELETE FROM $table WHERE $idColumn = ?", arrayOf(anchor))
                    sql.query("EXPLAIN QUERY PLAN SELECT * FROM $table WHERE createdAt <= 99 ORDER BY createdAt DESC, $idColumn ASC LIMIT 100").use {
                        assertTrue(it.moveToFirst())
                        assertTrue(it.getString(3).contains("index_${table}_createdAt_$idColumn"))
                    }
                }
                val remaining = pages(cursorTime, anchor, 100)
                assertTrue(remaining.take(3).all { it == first.drop(100) })
                assertEquals(first.drop(100).filterNot { it == ids[2] }, remaining.last())
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    private fun insertLegacyRows(db: SupportSQLiteDatabase, id: String, created: Long) {
        val updated = 1_000 - created
        db.execSQL("""INSERT INTO orion_tasks(taskId,contentEnvelope,sensitivity,createdAt,updatedAt,status,version)
            VALUES (?,X'09','PERSONAL',?,?,'OPEN',7)""", arrayOf<Any>(id, created, updated))
        db.execSQL("""INSERT INTO orion_reminders(reminderId,contentEnvelope,sensitivity,scheduledAt,zoneId,createdAt,updatedAt,status,precision,version)
            VALUES (?,X'09','PERSONAL',?,'UTC',?,?,'PENDING','UNSCHEDULED',7)""", arrayOf<Any>(id, updated, created, updated))
        db.execSQL("""INSERT INTO orion_timers(timerId,contentEnvelope,sensitivity,durationMillis,startedWallAt,deadlineWallAt,
            bootSessionId,startedElapsedRealtime,createdAt,updatedAt,status,version)
            VALUES (?,X'09','PERSONAL',1000,1,1001,1,0,?,?,'ACTIVE',7)""", arrayOf<Any>(id, created, updated))
        db.execSQL("""INSERT INTO orion_memories(memoryId,contentEnvelope,sensitivity,origin,confidence,userConfirmed,createdAt,updatedAt,status,version)
            VALUES (?,X'09','PERSONAL','USER_DECLARED',1.0,1,?,?,'ACTIVE',7)""", arrayOf<Any>(id, created, updated))
    }
}
