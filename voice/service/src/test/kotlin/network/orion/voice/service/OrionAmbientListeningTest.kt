package network.orion.voice.service

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionAmbientListeningTest {
    @Test fun previousInteractivePermissionDoesNotAuthorizeAmbientCapture() {
        for (record in listOf(null, "", "true", "2:allowed")) {
            assertEquals(OrionAmbientListeningState.DISCLOSURE_REQUIRED,
                OrionAmbientConsent.read(record).restriction(unlocked = true, permission = true, assistant = true))
        }
    }

    @Test fun stickyRestartsStillNeedUnlockedStoragePermissionAndTheAssistantRole() {
        val allowed = OrionAmbientConsent.read(OrionAmbientConsent.ALLOWED.record)
        assertEquals(OrionAmbientListeningState.WAITING, allowed.restriction(false, true, true))
        assertEquals(OrionAmbientListeningState.MICROPHONE_PERMISSION_REQUIRED, allowed.restriction(true, false, true))
        assertEquals(OrionAmbientListeningState.ASSISTANT_REQUIRED, allowed.restriction(true, true, false))
        assertNull(allowed.restriction(true, true, true))
    }

    @Test fun persistedPauseSurvivesUntilTheUserResumes() {
        val paused = OrionAmbientConsent.read(OrionAmbientConsent.PAUSED.record)
        assertEquals(OrionAmbientListeningState.PAUSED, paused.restriction(true, true, true))
        val resumed = OrionAmbientConsent.read(OrionAmbientConsent.ALLOWED.record)
        assertNull(resumed.restriction(true, true, true))
    }

    @Test fun interactiveVoiceWaitsForMicrophoneReleaseAndPreventsNewDecode() = runBlocking {
        val priority = OrionAmbientAudioPriority
        priority.ambient.lock()
        val lease = async(start = CoroutineStart.UNDISPATCHED) { priority.beginInteractive() }
        try {
            assertTrue(priority.interactive.value)
            assertFalse(lease.isCompleted)
            assertFalse(priority.beginDecode(1L))
        } finally {
            priority.ambient.unlock()
            withTimeout(1_000) { lease.await().close() }
        }
        assertFalse(priority.interactive.value)
    }

    @Test fun interactiveVoiceCanAcquireTheMicrophoneWhileAmbientDecodeFinishes() = runBlocking {
        val priority = OrionAmbientAudioPriority
        assertTrue(priority.beginDecode(2L))
        try {
            withTimeout(1_000) { priority.beginInteractive() }.use {
                assertTrue(priority.interactive.value)
                assertTrue(priority.decodeInProgress())
                assertFalse(priority.beginDecode(3L))
            }
        } finally {
            priority.endDecode()
        }
        assertFalse(priority.interactive.value)
    }

    @Test fun aReminderCannotStartAfterAPushToTalkTurnHasReservedTheMicrophone() = runBlocking {
        val priority = OrionAmbientAudioPriority
        priority.beginInteractive().use {
            assertNull(priority.tryReserveReminder { error("No reminder owns playback") })
        }
        checkNotNull(priority.tryReserveReminder {}).close()
        assertFalse(priority.interactive.value)
    }

    @Test fun aPushToTalkTurnInterruptsTheReminderAndWaitsUntilPlaybackStops() = runBlocking {
        val priority = OrionAmbientAudioPriority
        var interrupted = false
        val reading = checkNotNull(priority.tryReserveReminder { interrupted = true })
        val voice = async(start = CoroutineStart.UNDISPATCHED) { priority.beginInteractive() }
        try {
            assertTrue(interrupted)
            assertFalse(voice.isCompleted)
            assertFalse(priority.beginDecode(4L))
            assertNull(priority.tryReserveReminder {})
        } finally { reading.close() }
        withTimeout(1_000) { voice.await() }.use { assertTrue(priority.interactive.value) }
        assertFalse(priority.interactive.value)
    }
}
