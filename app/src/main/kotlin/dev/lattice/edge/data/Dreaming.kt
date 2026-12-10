package dev.lattice.edge.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * One thing a dream pass suggests, waiting for Chi (phase 3). [kind] is a ProposalKind and [status] a
 * ProposalStatus (strings, in :core dream). [targetKey] names the emoji, the note ids or the page it is about.
 * [payloadJson] holds what would be written, [evidenceJson] the message, reaction and note ids behind it.
 * [identityHash] is ProposalIdentity.identityHash: the same idea proposed twice has the same hash.
 * No foreign key to [DreamRunEntity]: removing old runs deletes their decided proposals in
 * [DreamRunDao.purgeBefore], and a pending one outlives its run.
 */
@Entity(
    tableName = "memory_proposals",
    indices = [Index("identityHash"), Index(value = ["kind", "targetKey"])],
)
data class MemoryProposalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: Long,
    val kind: String,
    val targetKey: String,
    val payloadJson: String,
    val evidenceJson: String,
    val identityHash: String,
    val status: String,
    val createdAt: Long,
    val decidedAt: Long? = null,
    /** The Memory Store record or note the accepted proposal wrote, for undo. */
    val appliedRecordId: String? = null,
)

/**
 * One dream pass, written even when it was cancelled. The prompt text is stored as it was sent (already
 * filtered and masked) and the raw model output with local-only values masked, so Chi can see exactly
 * what left the phone. Counts are numbers only: [inputCounts] and [discardedJson] never hold line text.
 */
@Entity(tableName = "dream_runs")
data class DreamRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    /** A DreamTrigger: NIGHTLY or MANUAL. */
    val triggerKind: String,
    /** Which engine ran: an EngineId name. */
    val engine: String,
    /** The charging and idle conditions were met when the run started. */
    val constraintsMet: Boolean,
    val promptTextSent: String,
    val rawOutputMasked: String,
    val inputCounts: String,
    val proposalsMade: Int,
    val discardedJson: String,
    /** A DreamOutcome. */
    val outcome: String,
    val errorText: String? = null,
)

@Dao
interface MemoryProposalDao {
    @Insert
    suspend fun insert(p: MemoryProposalEntity): Long

    @Query("SELECT * FROM memory_proposals WHERE id = :id")
    suspend fun get(id: Long): MemoryProposalEntity?

    @Query("SELECT * FROM memory_proposals WHERE status = :status ORDER BY createdAt DESC, id DESC")
    fun observeByStatus(status: String): Flow<List<MemoryProposalEntity>>

    @Query("SELECT * FROM memory_proposals WHERE runId = :runId ORDER BY id")
    suspend fun forRun(runId: Long): List<MemoryProposalEntity>

    /** Earlier proposals of [kind] about [targetKey], for the rejection rule. */
    @Query("SELECT * FROM memory_proposals WHERE kind = :kind AND targetKey = :targetKey ORDER BY id DESC")
    suspend fun forTarget(kind: String, targetKey: String): List<MemoryProposalEntity>

    @Query("SELECT * FROM memory_proposals WHERE identityHash = :hash ORDER BY id DESC")
    suspend fun forIdentity(hash: String): List<MemoryProposalEntity>

    @Query("UPDATE memory_proposals SET payloadJson = :payloadJson WHERE id = :id")
    suspend fun setPayload(id: Long, payloadJson: String): Int

    /** Note ids (targetKey) already offered for the wiki. */
    @Query("SELECT targetKey FROM memory_proposals WHERE kind = 'PROMOTE_TO_WIKI'")
    suspend fun promotedTargets(): List<String>

    /** Records Chi's decision. Returns the rows changed. */
    @Query("UPDATE memory_proposals SET status = :status, decidedAt = :at, appliedRecordId = :appliedRecordId WHERE id = :id")
    suspend fun decide(id: Long, status: String, at: Long, appliedRecordId: String?): Int
}

@Dao
interface DreamRunDao {
    @Insert
    suspend fun insert(r: DreamRunEntity): Long

    @Update
    suspend fun update(r: DreamRunEntity)

    @Query("SELECT * FROM dream_runs WHERE id = :id")
    suspend fun get(id: Long): DreamRunEntity?

    @Query("SELECT * FROM dream_runs ORDER BY startedAt DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DreamRunEntity>>

    @Query("SELECT * FROM dream_runs ORDER BY startedAt DESC, id DESC LIMIT 1")
    suspend fun latest(): DreamRunEntity?

    /** When the last COMPLETED run ended, for the missed-run counter; null when none. */
    @Query("SELECT MAX(endedAt) FROM dream_runs WHERE outcome = 'COMPLETED'")
    fun observeLastCompletedAt(): Flow<Long?>

    @Query("SELECT MAX(endedAt) FROM dream_runs WHERE outcome = 'COMPLETED'")
    suspend fun lastCompletedAt(): Long?

    /** Proposals of runs started before [cutoff] that are no longer waiting. A pending proposal stays. */
    @Query(
        "DELETE FROM memory_proposals WHERE status != 'PENDING' " +
            "AND runId IN (SELECT id FROM dream_runs WHERE startedAt < :cutoff)",
    )
    suspend fun deleteDecidedProposalsBefore(cutoff: Long): Int

    @Query("DELETE FROM dream_runs WHERE startedAt < :cutoff AND id NOT IN (SELECT runId FROM memory_proposals)")
    suspend fun deleteRunsWithoutProposalsBefore(cutoff: Long): Int

    /** Journal retention: run at the start of each pass. */
    @Transaction
    suspend fun purgeBefore(cutoff: Long) {
        deleteDecidedProposalsBefore(cutoff)
        deleteRunsWithoutProposalsBefore(cutoff)
    }

    /** Tidy-ups of a run that never ended were never applied: they are discarded, not shown for review. */
    @Query(
        "UPDATE memory_proposals SET status = 'DISCARDED', decidedAt = :now WHERE status = 'PENDING' " +
            "AND kind IN ('NOTE_MERGE', 'NOTE_DROP') AND runId IN (SELECT id FROM dream_runs WHERE endedAt IS NULL)",
    )
    suspend fun discardOrphanTidyUps(now: Long): Int

    @Query("UPDATE dream_runs SET outcome = 'FAILED', errorText = :reason, endedAt = :now WHERE endedAt IS NULL")
    suspend fun failOpenRuns(now: Long, reason: String): Int

    /** A run row without an end belongs to a process that died; only one run is ever live (the lease). */
    @Transaction
    suspend fun closeInterrupted(now: Long, reason: String) {
        discardOrphanTidyUps(now)
        failOpenRuns(now, reason)
    }
}

/**
 * v6 -> v7 (dreaming, phase 3): the proposals and run journal tables, `messages.private` (Private mode when
 * the row was written; every older row is 0, which is why dreaming also ignores rows before the cutoff) and
 * `sessions.noDream`. Nothing is dropped. The SQL matches [MemoryProposalEntity], [DreamRunEntity],
 * [MessageEntity] and [SessionEntity].
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `private` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `sessions` ADD COLUMN `noDream` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `memory_proposals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `runId` INTEGER NOT NULL, " +
                "`kind` TEXT NOT NULL, `targetKey` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `evidenceJson` TEXT NOT NULL, " +
                "`identityHash` TEXT NOT NULL, `status` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `decidedAt` INTEGER, `appliedRecordId` TEXT)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_proposals_identityHash` ON `memory_proposals` (`identityHash`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_proposals_kind_targetKey` ON `memory_proposals` (`kind`, `targetKey`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `dream_runs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `startedAt` INTEGER NOT NULL, " +
                "`endedAt` INTEGER, `triggerKind` TEXT NOT NULL, `engine` TEXT NOT NULL, `constraintsMet` INTEGER NOT NULL, " +
                "`promptTextSent` TEXT NOT NULL, `rawOutputMasked` TEXT NOT NULL, `inputCounts` TEXT NOT NULL, `proposalsMade` INTEGER NOT NULL, " +
                "`discardedJson` TEXT NOT NULL, `outcome` TEXT NOT NULL, `errorText` TEXT)",
        )
    }
}
