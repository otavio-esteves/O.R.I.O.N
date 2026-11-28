package network.orion.data.repository

import java.time.Instant
import network.orion.data.database.OrionDatabase

data class OrionHomeAgenda(val openTasks: Int, val nextReminder: Instant?)

fun readHomeAgenda(database: OrionDatabase, now: Instant): OrionHomeAgenda {
    // Reminders are persisted in whole milliseconds. Round up to keep the lower bound inclusive.
    val fromMillis = now.plusNanos(999_999).toEpochMilli()
    val metadata = database.records().agendaMetadata(fromMillis)
    return OrionHomeAgenda(metadata.openTasks, metadata.nextReminderAt?.let(Instant::ofEpochMilli))
}
