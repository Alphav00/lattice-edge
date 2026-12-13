package dev.lattice.edge.data.memory

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "memory_records",
    indices = [Index(value = ["namespace", "key", "active"], name = "idx_memory_ns_key_active_lookup")],
)
data class MemoryRecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "record_id")
    val recordId: String,
    @ColumnInfo(name = "namespace")
    val namespace: String,
    @ColumnInfo(name = "key")
    val key: String,
    @ColumnInfo(name = "value_json")
    val valueJson: String,
    @ColumnInfo(name = "version", defaultValue = "1")
    val version: Int = 1,
    @ColumnInfo(name = "active", defaultValue = "1")
    val active: Boolean = true,
    @ColumnInfo(name = "tags_json", defaultValue = "'[]'")
    val tagsJson: String = "[]",
    @ColumnInfo(name = "ttl_seconds")
    val ttlSeconds: Int? = null,
    @ColumnInfo(name = "provenance_json")
    val provenanceJson: String,
    @ColumnInfo(name = "verification_json")
    val verificationJson: String,
    @ColumnInfo(name = "created_at")
    val createdAt: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: String,
)

@Entity(tableName = "memory_staging_buffer")
data class MemoryStagingEntity(
    @PrimaryKey
    @ColumnInfo(name = "stage_id")
    val stageId: String,
    @ColumnInfo(name = "target_record_id")
    val targetRecordId: String?,
    @ColumnInfo(name = "operation")
    val operation: String,
    @ColumnInfo(name = "candidate_json")
    val candidateJson: String,
    @ColumnInfo(name = "gate_status")
    val gateStatus: String,
    @ColumnInfo(name = "error_code")
    val errorCode: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: String,
)

@Entity(tableName = "memory_audit_log")
data class MemoryAuditLogEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "seq")
    val seq: Long = 0,
    @ColumnInfo(name = "record_id")
    val recordId: String,
    @ColumnInfo(name = "operation")
    val operation: String,
    @ColumnInfo(name = "from_version")
    val fromVersion: Int,
    @ColumnInfo(name = "to_version")
    val toVersion: Int,
    @ColumnInfo(name = "state_sha256_12")
    val stateSha25612: String,
    @ColumnInfo(name = "actor_role")
    val actorRole: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "error_code")
    val errorCode: String?,
    @ColumnInfo(name = "timestamp")
    val timestamp: String,
)

@Entity(tableName = "memory_bundle_versions")
data class MemoryBundleVersionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "bundle_version")
    val bundleVersion: Long = 0,
    @ColumnInfo(name = "schema_version")
    val schemaVersion: String,
    @ColumnInfo(name = "bundle_sha256")
    val bundleSha256: String,
    @ColumnInfo(name = "record_count")
    val recordCount: Int,
    @ColumnInfo(name = "snapshot_json")
    val snapshotJson: String,
    @ColumnInfo(name = "created_at")
    val createdAt: String,
)

@Dao
interface MemoryRecordDao {
    @Query("SELECT * FROM memory_records WHERE record_id = :recordId")
    suspend fun getById(recordId: String): MemoryRecordEntity?

    @Query("SELECT * FROM memory_records WHERE namespace = :namespace AND key = :key AND active = 1 LIMIT 1")
    suspend fun getActiveByNamespaceKey(namespace: String, key: String): MemoryRecordEntity?

    @Query("SELECT * FROM memory_records WHERE active = 1 ORDER BY namespace ASC, key ASC, record_id ASC")
    suspend fun listActive(): List<MemoryRecordEntity>

    @Query("SELECT * FROM memory_records ORDER BY namespace ASC, key ASC, record_id ASC")
    suspend fun listAll(): List<MemoryRecordEntity>

    @Query("SELECT * FROM memory_records WHERE active = 1 ORDER BY namespace ASC, key ASC, record_id ASC")
    fun observeActive(): Flow<List<MemoryRecordEntity>>

    /** Every row, tombstones included; the Deleted list filters it (no schema change, a read query only). */
    @Query("SELECT * FROM memory_records ORDER BY namespace ASC, key ASC, record_id ASC")
    fun observeAll(): Flow<List<MemoryRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: MemoryRecordEntity)

    /** Replaces the row with the same record_id; returns the number of rows changed (0 or 1). */
    @Update
    suspend fun update(entity: MemoryRecordEntity): Int

    /**
     * Optimistic-concurrency write: replaces every mutable column only while the stored version is
     * still [expectedVersion]. Returns the number of rows changed; 0 means the record is gone or
     * another writer committed first. The repository calls it inside its commit transaction.
     */
    @Query(
        "UPDATE memory_records SET namespace = :namespace, `key` = :key, value_json = :valueJson, " +
            "version = :newVersion, active = :active, tags_json = :tagsJson, ttl_seconds = :ttlSeconds, " +
            "provenance_json = :provenanceJson, verification_json = :verificationJson, updated_at = :updatedAt " +
            "WHERE record_id = :recordId AND version = :expectedVersion",
    )
    suspend fun updateIfVersion(
        recordId: String,
        expectedVersion: Int,
        namespace: String,
        key: String,
        valueJson: String,
        newVersion: Int,
        active: Boolean,
        tagsJson: String,
        ttlSeconds: Int?,
        provenanceJson: String,
        verificationJson: String,
        updatedAt: String,
    ): Int

    /** Clears the active flag only (used inside a rollback before the snapshot rows are rewritten). */
    @Query("UPDATE memory_records SET active = 0 WHERE record_id = :recordId")
    suspend fun deactivate(recordId: String): Int

    @Query("SELECT * FROM memory_records WHERE active = 0 ORDER BY record_id ASC")
    suspend fun listTombstones(): List<MemoryRecordEntity>

    /** Deletes the listed rows if they are still tombstones. Callers pass at most 500 ids per call. */
    @Query("DELETE FROM memory_records WHERE active = 0 AND record_id IN (:recordIds)")
    suspend fun deleteTombstonesByIds(recordIds: List<String>): Int

    /**
     * Deletes the listed rows whatever their state. Only the repository's purge calls it, inside a
     * transaction, after it has checked that each row is a tombstone or has expired. At most 500 ids.
     */
    @Query("DELETE FROM memory_records WHERE record_id IN (:recordIds)")
    suspend fun deleteByIds(recordIds: List<String>): Int
}

@Dao
interface MemoryStagingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MemoryStagingEntity)

    @Query("SELECT * FROM memory_staging_buffer WHERE stage_id = :stageId")
    suspend fun getById(stageId: String): MemoryStagingEntity?

    @Query("UPDATE memory_staging_buffer SET gate_status = :status, error_code = :errorCode WHERE stage_id = :stageId")
    suspend fun updateGateStatus(stageId: String, status: String, errorCode: String?)

    @Query("SELECT * FROM memory_staging_buffer WHERE gate_status = 'QUARANTINED' ORDER BY created_at DESC")
    suspend fun listQuarantined(): List<MemoryStagingEntity>
}

@Dao
interface MemoryAuditLogDao {
    @Insert
    suspend fun append(entry: MemoryAuditLogEntity): Long

    @Query("SELECT * FROM memory_audit_log ORDER BY seq ASC")
    suspend fun listAll(): List<MemoryAuditLogEntity>

    @Query("SELECT * FROM memory_audit_log WHERE record_id = :recordId ORDER BY seq DESC LIMIT 1")
    suspend fun latestForRecord(recordId: String): MemoryAuditLogEntity?

    /** Every audit row for one record, newest first (the History list on the Record screen). */
    @Query("SELECT * FROM memory_audit_log WHERE record_id = :recordId ORDER BY seq DESC")
    suspend fun listForRecord(recordId: String): List<MemoryAuditLogEntity>
}

@Dao
interface MemoryBundleVersionDao {
    @Insert
    suspend fun insert(entity: MemoryBundleVersionEntity): Long

    @Query("SELECT * FROM memory_bundle_versions WHERE bundle_version = :bundleVersion")
    suspend fun getByVersion(bundleVersion: Long): MemoryBundleVersionEntity?

    @Query("SELECT * FROM memory_bundle_versions ORDER BY bundle_version DESC LIMIT 1")
    suspend fun latest(): MemoryBundleVersionEntity?

    @Query("SELECT * FROM memory_bundle_versions ORDER BY bundle_version DESC")
    suspend fun listAll(): List<MemoryBundleVersionEntity>
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `memory_records` (
                `record_id` TEXT NOT NULL,
                `namespace` TEXT NOT NULL,
                `key` TEXT NOT NULL,
                `value_json` TEXT NOT NULL,
                `version` INTEGER NOT NULL DEFAULT 1,
                `active` INTEGER NOT NULL DEFAULT 1,
                `tags_json` TEXT NOT NULL DEFAULT '[]',
                `ttl_seconds` INTEGER,
                `provenance_json` TEXT NOT NULL,
                `verification_json` TEXT NOT NULL,
                `created_at` TEXT NOT NULL,
                `updated_at` TEXT NOT NULL,
                PRIMARY KEY(`record_id`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `idx_memory_ns_key_active_lookup` ON `memory_records` (`namespace`, `key`, `active`)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `memory_staging_buffer` (
                `stage_id` TEXT NOT NULL,
                `target_record_id` TEXT,
                `operation` TEXT NOT NULL,
                `candidate_json` TEXT NOT NULL,
                `gate_status` TEXT NOT NULL,
                `error_code` TEXT,
                `created_at` TEXT NOT NULL,
                PRIMARY KEY(`stage_id`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `memory_audit_log` (
                `seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `record_id` TEXT NOT NULL,
                `operation` TEXT NOT NULL,
                `from_version` INTEGER NOT NULL,
                `to_version` INTEGER NOT NULL,
                `state_sha256_12` TEXT NOT NULL,
                `actor_role` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `error_code` TEXT,
                `timestamp` TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `memory_bundle_versions` (
                `bundle_version` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `schema_version` TEXT NOT NULL,
                `bundle_sha256` TEXT NOT NULL,
                `record_count` INTEGER NOT NULL,
                `snapshot_json` TEXT NOT NULL,
                `created_at` TEXT NOT NULL
            )
            """.trimIndent(),
        )
        createMemoryTriggers(db)
    }
}

/** Names of the triggers that keep at most one active row per (namespace, key) in memory_records. */
const val TRIGGER_MEMORY_NS_KEY_ACTIVE_INSERT = "trg_memory_ns_key_active_insert"
const val TRIGGER_MEMORY_NS_KEY_ACTIVE_UPDATE = "trg_memory_ns_key_active_update"

/** Name of the trigger that removes the full copies when a record is deleted for good. */
const val TRIGGER_MEMORY_DELETE_COPIES = "trg_memory_delete_copies"

/**
 * Creates the memory triggers if they are missing: the two (namespace, key, active) uniqueness
 * triggers, and the delete cascade that removes the full copies of a purged record.
 *
 * A purge is a DELETE on memory_records. The cascade removes that record's staging rows, which
 * hold a full copy of the value, and every bundle snapshot, because an old snapshot can hold the
 * value from before the record was deleted. It runs for every hard delete, including the retention
 * hard purge, so no DELETE path can leave a copy of that record behind. A quarantined staging row with
 * no target record (a failed import keeps the whole imported payload) belongs to no record, so a
 * purge cannot reach it.
 *
 * Because of IF NOT EXISTS, a later change to the trigger SQL never reaches an upgraded device on
 * its own: the migration that changes it must DROP TRIGGER first and then call this function.
 * Called from MIGRATION_3_4 (upgrades) and from AppDatabase.CALLBACK on create and on every open
 * (fresh installs, where Room builds the tables from the entities and runs no migration). Room's
 * schema validation does not cover triggers, so this function is their only source.
 */
fun createMemoryTriggers(db: SupportSQLiteDatabase) {
    db.execSQL(
        """
        CREATE TRIGGER IF NOT EXISTS `$TRIGGER_MEMORY_NS_KEY_ACTIVE_INSERT`
        BEFORE INSERT ON `memory_records`
        WHEN NEW.active = 1 AND EXISTS (
            SELECT 1 FROM `memory_records`
            WHERE `namespace` = NEW.namespace AND `key` = NEW.key AND `active` = 1
        )
        BEGIN
            SELECT RAISE(ABORT, 'ERR_DUPLICATE_RECORD_KEY');
        END
        """.trimIndent(),
    )
    db.execSQL(
        """
        CREATE TRIGGER IF NOT EXISTS `$TRIGGER_MEMORY_NS_KEY_ACTIVE_UPDATE`
        BEFORE UPDATE ON `memory_records`
        WHEN NEW.active = 1 AND EXISTS (
            SELECT 1 FROM `memory_records`
            WHERE `namespace` = NEW.namespace AND `key` = NEW.key AND `active` = 1 AND `record_id` != NEW.record_id
        )
        BEGIN
            SELECT RAISE(ABORT, 'ERR_DUPLICATE_RECORD_KEY');
        END
        """.trimIndent(),
    )
    db.execSQL(
        """
        CREATE TRIGGER IF NOT EXISTS `$TRIGGER_MEMORY_DELETE_COPIES`
        AFTER DELETE ON `memory_records`
        BEGIN
            DELETE FROM `memory_staging_buffer` WHERE `target_record_id` = OLD.`record_id`;
            DELETE FROM `memory_bundle_versions`;
        END
        """.trimIndent(),
    )
}
