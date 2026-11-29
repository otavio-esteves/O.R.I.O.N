package network.orion.app.voice

import android.content.Context
import android.os.Bundle
import android.os.Process
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import network.orion.data.database.OrionDatabase
import network.orion.voice.ipc.OrionTranscriptArchiveResult
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionTranscriptHistoryProcessTest {
    @Test fun committedStagingSurvivesProcessDeath() {
        val arguments = InstrumentationRegistry.getArguments()
        val stage = arguments.getString("orion_transcript_recovery_stage")
        assumeTrue(stage in setOf("prepare", "verify", "cleanup"))
        val fixture = UUID.fromString(checkNotNull(arguments.getString("orion_transcript_recovery_id")))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "orion_transcript_recovery_$fixture.db"
        if (stage == "cleanup") {
            context.deleteDatabase(name)
            return
        }
        val db = Room.databaseBuilder(context, OrionDatabase::class.java, name).build()
        try {
            val clock = WallClock { Instant.parse("2026-11-27T18:00:00Z") }
            val key = SecretKeySpec(ByteArray(32) { 37 }, "AES")
            val encryption = OrionFieldEncryption(object : FieldKeyProvider {
                override fun currentKey() = FieldKeyResult.Available(1, key)
                override fun keyForVersion(version: Int) = currentKey()
            })
            val barrier = StartupBarrier()
            assertTrue(barrier.releaseAfterRecovery(barrier.beginRecovery(), CoreReadiness.READY))
            val history = OrionTranscriptHistory(db, encryption, clock, barrier,
                { if (barrier.isOpen()) CoreReadiness.READY else CoreReadiness.RECOVERING },
                { 512L * 1024 * 1024 })
            val text = "Transcrição sintética para recuperação."
            if (stage == "prepare") {
                assertTrue(history.setEnabled(true))
                barrier.beginRecovery()
                val request = VoiceUtteranceRequest(IpcSchemaVersion(1), fixture, fixture, text, true,
                    "pt-BR", clock.wallNow(), OrionVoiceSource.PUSH_TO_TALK, 0, fixture)
                assertEquals(OrionTranscriptArchiveResult.QUEUED, history.archive(request, history.revision()))
                assertTrue(history.page(null)!!.entries.isEmpty())
                InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                    putString("orion_transcript_checkpoint_pid", Process.myPid().toString())
                })
                CountDownLatch(1).await(90, TimeUnit.SECONDS)
                fail("Host must stop the process after the committed staging checkpoint.")
            } else {
                val old = checkNotNull(arguments.getString("orion_transcript_previous_pid")).toInt()
                assertNotEquals(old, Process.myPid())
                assertTrue(checkNotNull(db.transcriptHistory().find(fixture.toString())).pending)
                history.drain()
                assertEquals(text, history.page(null)!!.entries.single().text)
            }
        } finally {
            db.close()
            if (stage == "verify") context.deleteDatabase(name)
        }
    }
}
