package network.orion.data.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

const val ORION_TRANSCRIPT_HISTORY_SCOPE = "orion_transcript_history_v1"

@Entity(tableName = "orion_transcript_history_control")
data class OrionTranscriptHistoryControl(
    @PrimaryKey val id: Int = 1,
    val enabledSince: Long? = null,
    val revision: Long = 0,
    val allocatedBytes: Long = 0,
)

@Entity(tableName = "orion_transcript_history", indices = [Index(value = ["pending", "capturedAt", "transcriptId"])])
class OrionArchivedTranscript(
    @PrimaryKey val transcriptId: String,
    val capturedAt: Long,
    val source: String,
    val contentEnvelope: ByteArray,
    val chargeBytes: Long,
    val pending: Boolean,
    val consentRevision: Long,
)

@Dao
interface OrionTranscriptHistoryDao {
    @Query("SELECT * FROM orion_transcript_history_control WHERE id = 1")
    fun control(): OrionTranscriptHistoryControl?

    @Upsert
    fun saveControl(control: OrionTranscriptHistoryControl)

    @Insert
    fun insert(transcript: OrionArchivedTranscript)

    @Query("SELECT * FROM orion_transcript_history WHERE transcriptId = :id")
    fun find(id: String): OrionArchivedTranscript?

    @Query("""SELECT * FROM orion_transcript_history WHERE pending = 0
        AND (:beforeTime IS NULL OR capturedAt < :beforeTime OR (capturedAt = :beforeTime AND transcriptId < :beforeId))
        ORDER BY capturedAt DESC, transcriptId DESC LIMIT :limit""")
    fun page(beforeTime: Long?, beforeId: String?, limit: Int): List<OrionArchivedTranscript>

    @Query("UPDATE orion_transcript_history SET pending = 0 WHERE transcriptId = :id AND pending = 1")
    fun publish(id: String): Int

    @Query("DELETE FROM orion_transcript_history WHERE transcriptId = :id")
    fun delete(id: String): Int

    @Query("DELETE FROM orion_transcript_history")
    fun deleteAll(): Int

    @Query("SELECT COALESCE(SUM(chargeBytes), 0) FROM orion_transcript_history WHERE pending = 1")
    fun pendingCharge(): Long

    @Query("DELETE FROM orion_transcript_history WHERE pending = 1")
    fun deletePending(): Int

    @Query("""SELECT h.transcriptId FROM orion_transcript_history h WHERE h.pending = 1 AND NOT EXISTS (
        SELECT 1 FROM orion_ingress_envelopes i WHERE i.idempotencyScope = '$ORION_TRANSCRIPT_HISTORY_SCOPE'
        AND i.idempotencyKey = h.transcriptId AND i.commandType = 'ARCHIVE' AND i.status = 'QUEUED'
        AND i.expiresAt > :now) LIMIT :limit""")
    fun abandoned(now: Long, limit: Int): List<String>

    @Query("SELECT COUNT(*) FROM orion_ingress_envelopes WHERE idempotencyScope = '$ORION_TRANSCRIPT_HISTORY_SCOPE'")
    fun receiptCount(): Int

    @Query("""DELETE FROM orion_ingress_envelopes WHERE ingressId IN (
        SELECT ingressId FROM orion_ingress_envelopes WHERE idempotencyScope = '$ORION_TRANSCRIPT_HISTORY_SCOPE'
        AND status IN ('CONSUMED', 'REJECTED', 'EXPIRED', 'FAILED') AND idempotencyRetainUntil <= :now
        ORDER BY idempotencyRetainUntil LIMIT :limit)""")
    fun pruneReceipts(now: Long, limit: Int): Int
}
