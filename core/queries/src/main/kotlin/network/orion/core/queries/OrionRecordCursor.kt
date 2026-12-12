package network.orion.core.queries

import java.util.UUID

/** Position in a user-visible list ordered by creation time descending, then by canonical UUID ascending. */
data class OrionRecordCursor(val createdAtMillis: Long, val id: UUID)
