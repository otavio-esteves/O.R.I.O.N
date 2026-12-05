package network.orion.data.database

import androidx.room.Dao
import androidx.room.Query

/** Read-only MAIN metadata projection. Mutable writes remain in the owned adapter. */
@Dao
abstract class OrionMemoryDao {
    @Query("""SELECT * FROM orion_memories WHERE origin = 'USER_DECLARED' AND userConfirmed = 1 AND sensitivity IN ('PERSONAL', 'SENSITIVE')
        AND createdAt <= :before
        AND (:afterId IS NULL OR createdAt < :before OR memoryId > :afterId)
        ORDER BY createdAt DESC, memoryId ASC LIMIT :limit""")
    abstract fun page(before: Long, afterId: String?, limit: Int): List<MemoryEntity>
    @Query("""SELECT * FROM orion_memories WHERE type = 'CONVERSATIONAL' AND sensitivity = 'SENSITIVE'
        AND origin = 'SYSTEM_DERIVED' AND status = 'ACTIVE'
        ORDER BY createdAt DESC, memoryId LIMIT :limit""")
    abstract fun conversationArchives(limit: Int): List<MemoryEntity>

    @Query("SELECT * FROM orion_memories WHERE memoryId = :id")
    abstract fun find(id: String): MemoryEntity?
    @Query("SELECT (SELECT count(*) FROM orion_memories) + (SELECT count(*) FROM orion_audit WHERE eventCode = 'MEMORY_FORGOTTEN')")
    abstract fun retainedMemoryCount(): Int

    @Query("SELECT count(*) FROM orion_audit WHERE aggregateId = :id AND eventCode = 'MEMORY_FORGOTTEN'")
    abstract fun forgotten(id: String): Int

    @Query("SELECT count(*) FROM orion_audit WHERE aggregateId = :id AND aggregateVersion = :version AND eventCode = 'MEMORY_FORGOTTEN'")
    abstract fun deletionCommitted(id: String, version: Long): Int

    @Query("SELECT * FROM orion_action_requests WHERE skill = 'memory.create' AND idempotencyScope = 'memory.create' ORDER BY actionId LIMIT 10001")
    abstract fun creationActions(): List<ActionRequestEntity>

    @Query("SELECT count(*) FROM orion_action_requests WHERE skill = 'memory.create' AND idempotencyScope = 'memory.create'")
    abstract fun retainedCreationActionCount(): Int

    @Query("SELECT count(*) FROM orion_action_requests WHERE skill = 'memory.create' AND idempotencyScope = 'memory.create' AND status IN ('PENDING','NEEDS_CONFIRMATION','CONFIRMED')")
    abstract fun pendingCreationActionCount(): Int

    @Query("SELECT max(actionId) FROM orion_action_requests WHERE skill IN ('memory.create','memory.correct','conversation.archive') AND idempotencyScope = skill")
    abstract fun lastContentActionId(): String?

    @Query("""SELECT * FROM orion_action_requests WHERE skill IN ('memory.create','memory.correct','conversation.archive') AND idempotencyScope = skill
        AND actionId > :after AND actionId <= :through ORDER BY actionId LIMIT :limit""")
    abstract fun contentActionPage(after: String, through: String, limit: Int): List<ActionRequestEntity>

    @Query("SELECT * FROM orion_ingress_envelopes WHERE idempotencyScope = 'orion_ui_memory_v1' ORDER BY ingressId LIMIT 10001")
    abstract fun memoryIngress(): List<IngressEnvelopeEntity>

    @Query("SELECT max(ingressId) FROM orion_ingress_envelopes WHERE idempotencyScope = 'orion_ui_memory_v1'")
    abstract fun lastMemoryIngressId(): String?

    @Query("""SELECT * FROM orion_ingress_envelopes WHERE idempotencyScope = 'orion_ui_memory_v1'
        AND ingressId > :after AND ingressId <= :through ORDER BY ingressId LIMIT :limit""")
    abstract fun memoryIngressPage(after: String, through: String, limit: Int): List<IngressEnvelopeEntity>

    /** Terminal payload retention erasure only; state/hash/key/audit material stays unchanged. */
    @Query("""UPDATE orion_action_requests SET argumentsEnvelope = X'', targetEnvelope = X''
        WHERE actionId = :id AND version = :version AND skill IN ('memory.create','memory.correct','conversation.archive')
        AND idempotencyScope = skill AND status IN ('SUCCEEDED','FAILED','CANCELLED')""")
    abstract fun eraseTerminalContentAction(id: String, version: Long): Int

    @Query("""UPDATE orion_ingress_envelopes SET payloadEnvelope = X''
        WHERE ingressId = :id AND version = :version AND idempotencyScope = 'orion_ui_memory_v1'
        AND status IN ('CONSUMED','REJECTED','EXPIRED','FAILED')""")
    abstract fun eraseTerminalIngress(id: String, version: Long): Int
}
