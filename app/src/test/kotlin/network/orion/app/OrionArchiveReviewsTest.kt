package network.orion.app

import java.time.Instant
import java.util.UUID
import network.orion.core.orchestrator.memories.MemoryConfirmation
import network.orion.core.orchestrator.memories.MemoryOperation
import network.orion.core.orchestrator.reminders.ReminderConfirmation
import network.orion.core.orchestrator.reminders.ReminderOperation
import network.orion.core.orchestrator.tasks.TaskConfirmation
import network.orion.core.orchestrator.tasks.TaskOperation
import network.orion.core.orchestrator.timers.TimerConfirmation
import network.orion.core.orchestrator.timers.TimerOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrionArchiveReviewsTest {
    @Test fun reviewsFromAllSectionsShareCreationOrderAndTheSqliteIdTieBreak() {
        val old = Instant.EPOCH
        val recent = old.plusSeconds(1)
        val firstTie = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val lastTie = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
        val reminder = ReminderConfirmation(UUID.randomUUID(), 1, ReminderOperation.CREATE, "consulta", createdAt = old)
        val timer = TimerConfirmation(lastTie, 1, TimerOperation.CREATE, "pausa", createdAt = recent)
        val task = TaskConfirmation(firstTie, 4, TaskOperation.COMPLETE, null, createdAt = recent)
        val memory = MemoryConfirmation(UUID.randomUUID(), 1, MemoryOperation.CREATE, "texto privado", createdAt = recent.plusSeconds(1))
        val undated = MemoryConfirmation(UUID.randomUUID(), 1, MemoryOperation.DELETE, null)
        val conversation = MemoryConfirmation(UUID.randomUUID(), 1, MemoryOperation.ARCHIVE_CONVERSATION, "conversa")

        val result = orderedArchiveReviews(listOf(reminder), listOf(task), listOf(timer), listOf(undated, conversation, memory))
        assertEquals(listOf(memory.actionId, firstTie, lastTie, reminder.actionId, undated.actionId), result.map { it.actionId })
        assertEquals("Guardar memória", result.first().caption)
        assertNull(result[1].preview)
        assertEquals(4L, result[1].version)
    }
}
