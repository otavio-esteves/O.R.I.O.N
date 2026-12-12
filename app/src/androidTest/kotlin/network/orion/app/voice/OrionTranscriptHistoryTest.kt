package network.orion.app.voice

import network.orion.data.database.ORION_DATABASE_VERSION
import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import network.orion.core.health.CoreReadiness
import network.orion.core.ingress.StartupBarrier
import network.orion.core.ipc.IpcSchemaVersion
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.security.FieldKeyProvider
import network.orion.core.security.FieldKeyResult
import network.orion.core.security.OrionFieldEncryption
import network.orion.core.time.WallClock
import network.orion.data.database.ORION_TRANSCRIPT_HISTORY_SCOPE
import network.orion.data.database.OrionDatabase
import network.orion.data.database.OrionDatabaseMigrations
import network.orion.voice.ipc.OrionTranscriptArchiveResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionTranscriptHistoryTest {
    @get:Rule val migration = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), OrionDatabase::class.java)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "orion_transcript_test_${UUID.randomUUID()}.db"
    private var now = Instant.parse("2026-11-27T14:00:00Z")
    private var freeBytes = 512L * 1024 * 1024
    private var keyAvailable = true
    private val key = SecretKeySpec(ByteArray(32) { 71 }, "AES")
    private val crypto = OrionFieldEncryption(object : FieldKeyProvider {
        override fun currentKey() = if (keyAvailable) FieldKeyResult.Available(1, key) else FieldKeyResult.Unavailable
        override fun keyForVersion(version: Int) = if (version == 1) currentKey() else FieldKeyResult.Unavailable
    })
    private val barrier = StartupBarrier()
    private var database: OrionDatabase? = null

    @After fun closeFixture() {
        database?.close()
        context.deleteDatabase(name)
    }

    @Test fun upgradeFromThirteenKeepsExistingConsentAndDefaultsHistoryOff() {
        migration.createDatabase(name, 13).use {
            it.execSQL("INSERT INTO orion_sentinel_consent (id, enabled, version, evaluationFloor) VALUES (1, 1, 7, 5)")
        }
        migration.runMigrationsAndValidate(name, ORION_DATABASE_VERSION, true, *OrionDatabaseMigrations.ALL).close()
        val db = openDatabase()
        val history = history(db)
        assertEquals(7L, db.sentinel().consent()?.version)
        assertNull(db.transcriptHistory().control())
        assertEquals(0L, history.revision())
        assertTrue(history.page(null)!!.entries.isEmpty())
    }

    @Test fun unrecognizedAmbientTextIsCompleteEncryptedAndRecoveredFromDurableIngress() {
        var db = openDatabase()
        var history = history(db)
        val text = "Uma frase comum em português. ".repeat(30)
        val request = request(text, source = OrionVoiceSource.AMBIENT_QUALIFICATION)
        assertEquals(0L, history.revision())
        assertEquals(OrionTranscriptArchiveResult.DISABLED, history.archive(request, 5))
        assertTrue(history.setEnabled(true))
        val revision = history.revision()
        barrier.beginRecovery()
        assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(request, revision))
        assertTrue(history.page(null)!!.entries.isEmpty())
        val id = request.requestId.toString()
        val staged = checkNotNull(db.transcriptHistory().find(id))
        assertTrue(staged.pending)
        assertTrue(db.records().hasEncryptedRecords())
        assertFalse(staged.contentEnvelope.decodeToString().contains(text.trim().take(20)))
        val envelope = checkNotNull(db.ingress().findByKey(ORION_TRANSCRIPT_HISTORY_SCOPE, id))
        assertNotEquals(id, envelope.ingressId)
        assertFalse(envelope.payloadEnvelope.decodeToString().contains(text.trim().take(20)))

        db.close()
        db = openDatabase()
        history = history(db)
        history.drain()
        val entry = history.page(null)!!.entries.single()
        assertEquals(id, entry.id)
        assertEquals(text, entry.text)
        assertEquals(OrionVoiceSource.AMBIENT_QUALIFICATION, entry.source)
        assertEquals(request.capturedAt, entry.capturedAt)
        assertEquals(OrionTranscriptArchiveResult.DUPLICATE, history.archive(request, revision))
        assertEquals(OrionTranscriptArchiveResult.INVALID, history.archive(request("outro texto", request.requestId,
            source = request.source), revision))
        assertTrue(history.delete(request.requestId))
        assertEquals(OrionTranscriptArchiveResult.DUPLICATE, history.archive(request, revision))
        assertTrue(history.page(null)!!.entries.isEmpty())
        assertNull(db.transcriptHistory().find(id))
    }

    @Test fun disableDropsPendingTextAndInvalidatesItsRevisionWithoutDeletingSavedEntries() {
        val db = openDatabase()
        val history = history(db)
        assertTrue(history.setEnabled(true))
        val revision = history.revision()
        val saved = request("Fala já guardada")
        val waiting = request("Fala ainda na fila")
        assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(saved, revision))
        history.drain()
        assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(waiting, revision))
        assertTrue(history.setEnabled(false))
        assertEquals(0L, history.revision())
        assertNull(db.transcriptHistory().find(waiting.requestId.toString()))
        assertEquals("Fala já guardada", history.page(null)!!.entries.single().text)
        assertTrue(history.setEnabled(true))
        assertTrue(history.revision() > revision)
        assertEquals(OrionTranscriptArchiveResult.DISABLED, history.archive(request("revisão vencida"), revision))
        assertEquals(OrionTranscriptArchiveResult.INVALID, history.archive(request("parcial", final = false), history.revision()))
    }

    @Test fun deleteAllInvalidatesInflightRequestsAndFreesTheQuota() {
        val db = openDatabase()
        val history = history(db, quota = 1_000)
        assertTrue(history.setEnabled(true))
        val revision = history.revision()
        assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(request("Trecho A"), revision))
        history.drain()
        assertEquals(OrionTranscriptArchiveResult.CAPACITY_REACHED, history.archive(request("Trecho B"), revision))
        assertEquals(OrionTranscriptArchiveResult.CAPACITY_REACHED, history.issue.value)
        assertTrue(history.deleteAll())
        assertEquals(0L, db.transcriptHistory().control()?.allocatedBytes)
        assertTrue(history.page(null)!!.entries.isEmpty())
        assertEquals(OrionTranscriptArchiveResult.DISABLED, history.archive(request("Trecho atrasado"), revision))
        assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(request("Trecho C"), history.revision()))
    }

    @Test fun lackOfDiskOrKeyIsObservableAndLeavesNoTranscriptOrReference() {
        val db = openDatabase()
        val history = history(db)
        assertTrue(history.setEnabled(true))
        val revision = history.revision()
        val request = request("Texto sensível sintético")
        freeBytes = 16 * 1024 * 1024L
        assertEquals(OrionTranscriptArchiveResult.LOW_STORAGE, history.archive(request, revision))
        freeBytes = 512 * 1024 * 1024L
        keyAvailable = false
        assertEquals(OrionTranscriptArchiveResult.KEY_UNAVAILABLE, history.archive(request, revision))
        assertEquals(OrionTranscriptArchiveResult.KEY_UNAVAILABLE, history.issue.value)
        assertNull(db.transcriptHistory().find(request.requestId.toString()))
        assertNull(db.ingress().findByKey(ORION_TRANSCRIPT_HISTORY_SCOPE, request.requestId.toString()))
    }

    @Test fun pagesUseAStableIdForEqualTimesAndExpiredStagingIsRemoved() {
        val db = openDatabase()
        val history = history(db)
        assertTrue(history.setEnabled(true))
        val revision = history.revision()
        repeat(32) {
            assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(request("Trecho $it"), revision))
        }
        history.drain()
        history.drain()
        val first = history.page(null)!!
        val last = history.page(first.nextCursor!!)!!
        assertEquals(30, first.entries.size)
        assertEquals(2, last.entries.size)
        assertNull(last.nextCursor)
        assertEquals(32, (first.entries + last.entries).map { it.id }.distinct().size)
        val waiting = request("Vai expirar")
        assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(waiting, revision))
        now = now.plusSeconds(100)
        history.drain()
        assertNull(db.transcriptHistory().find(waiting.requestId.toString()))
    }

    private fun openDatabase() = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
        .also { database = it }

    private fun history(db: OrionDatabase, quota: Long = 64 * 1024 * 1024): OrionTranscriptHistory {
        assertTrue(barrier.releaseAfterRecovery(barrier.beginRecovery(), CoreReadiness.READY))
        return OrionTranscriptHistory(db, crypto, WallClock { now }, barrier,
            { if (barrier.isOpen()) CoreReadiness.READY else CoreReadiness.RECOVERING },
            { freeBytes }, byteQuota = quota)
    }

    private fun request(text: String, id: UUID = UUID.randomUUID(),
        source: OrionVoiceSource = OrionVoiceSource.PUSH_TO_TALK, final: Boolean = true) =
        VoiceUtteranceRequest(IpcSchemaVersion(1), id, UUID.randomUUID(), text, final, "pt-BR", now, source, 0, UUID.randomUUID())
}
