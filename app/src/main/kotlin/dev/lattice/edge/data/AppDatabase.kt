package dev.lattice.edge.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.lattice.edge.data.memory.MIGRATION_3_4
import dev.lattice.edge.data.memory.MemoryAuditLogDao
import dev.lattice.edge.data.memory.MemoryAuditLogEntity
import dev.lattice.edge.data.memory.MemoryBundleVersionDao
import dev.lattice.edge.data.memory.MemoryBundleVersionEntity
import dev.lattice.edge.data.memory.MemoryRecordDao
import dev.lattice.edge.data.memory.MemoryRecordEntity
import dev.lattice.edge.data.memory.MemoryStagingDao
import dev.lattice.edge.data.memory.MemoryStagingEntity
import dev.lattice.edge.data.memory.createMemoryTriggers
import kotlinx.coroutines.flow.Flow

/**
 * One chat session. Fallback fields are per-chat overrides; null means "use the app default".
 * Session 1 holds every message from before sessions existed (see [MIGRATION_1_2]).
 */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val fallbackEnabled: Boolean? = null,
    /** EngineId name, or null = no pin override. "AUTO" = explicitly no pin. */
    val pin: String? = null,
    val waitSeconds: Int? = null,
    /** Dreaming (phase 3) never reads this chat when set. */
    @ColumnInfo(defaultValue = "0") val noDream: Boolean = false,
)

/** Session row plus its message count, for the switcher. */
data class SessionSummary(
    val id: Long,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int,
)

/** One row per message. Every engine shares a session's history. */
@Entity(tableName = "messages", indices = [Index("sessionId")])
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val content: String,
    /** EngineId name of the engine that actually answered (assistant rows only). */
    val engine: String? = null,
    /** EngineId name of the first engine that failed before [engine] answered. */
    val fallbackFrom: String? = null,
    val routeReason: String? = null,
    /** Error rows are shown but never sent back to a model as history. */
    val isError: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "1") val sessionId: Long = 1,
    val reasoning: String? = null,
    val toolCallsJson: String? = null,
    /**
     * Written while Private mode was on (v7). Dreaming leaves such rows and their reactions out. Rows from
     * before v7 are 0 here whatever they were, so dreaming also ignores every row older than the v7 cutoff.
     */
    @ColumnInfo(name = "private", defaultValue = "0") val isPrivate: Boolean = false,
)

/**
 * One scratch pad note. The model writes them with the remember tool ([NoteSource.TOOL]); Chi pins
 * replies ([NoteSource.PIN]) and writes or edits them in Memory > Scratch pad ([NoteSource.USER]).
 * Notes that existed before v6 are tool notes and not private (MIGRATION_5_6 defaults).
 */
@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** Who wrote it: a [NoteSource] wire value. */
    @ColumnInfo(defaultValue = "'tool'") val source: String = NoteSource.TOOL,
    /** Private notes reach a model only when it runs on this phone (recall leaves them out for a tool that leaves the phone). */
    @ColumnInfo(name = "private", defaultValue = "0") val isPrivate: Boolean = false,
    /** The reply a pin copied; no foreign key, so clearing the chat keeps the note. */
    val sourceMessageId: Long? = null,
    /** JSON array of the note ids a merge came from (dreaming, phase 3); null for any other note. */
    val derivedFrom: String? = null,
    /** Last edit time; null when never edited. */
    val updatedAt: Long? = null,
    /** Tombstone time: a deleted note stays until purged and can be restored. Null when live. */
    val deletedAt: Long? = null,
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE sessionId = :session ORDER BY id")
    fun observeSession(session: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM (SELECT * FROM messages WHERE sessionId = :session AND isError = 0 ORDER BY id DESC LIMIT :limit) ORDER BY id")
    suspend fun recentForHistory(session: Long, limit: Int): List<MessageEntity>

    @Insert
    suspend fun insert(m: MessageEntity): Long

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: Long): MessageEntity?

    /** The largest message id, 0 when there are none: the dream cutoff watermark (SettingsRepository.ensureDreamCutoff). */
    @Query("SELECT COALESCE(MAX(id), 0) FROM messages")
    suspend fun maxId(): Long

    /** The newest [limit] messages after the dream cutoff, for the dream gather. */
    @Query("SELECT * FROM messages WHERE id > :cutoff ORDER BY id DESC LIMIT :limit")
    suspend fun afterId(cutoff: Long, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<MessageEntity>

    @Query("UPDATE messages SET routeReason = :reason WHERE id = :id")
    suspend fun setRouteReason(id: Long, reason: String)

    /** All of a session's rows in id order, errors included (what the chat shows; for edit and delete). */
    @Query("SELECT * FROM messages WHERE sessionId = :session ORDER BY id")
    suspend fun sessionRows(session: Long): List<MessageEntity>

    @Query("DELETE FROM message_reactions WHERE messageId IN (:ids)")
    suspend fun deleteReactionsFor(ids: List<Long>)

    @Query("DELETE FROM messages WHERE id IN (:ids)")
    suspend fun deleteRows(ids: List<Long>)

    /** Deletes these messages and their reactions in one transaction (regenerate, edit, delete). */
    @Transaction
    suspend fun deleteMessages(ids: List<Long>) {
        if (ids.isEmpty()) return
        deleteReactionsFor(ids)
        deleteRows(ids)
    }

    @Query("DELETE FROM message_reactions WHERE messageId IN (SELECT id FROM messages WHERE sessionId = :session)")
    suspend fun clearSessionReactions(session: Long)

    @Query("DELETE FROM messages WHERE sessionId = :session")
    suspend fun clearSessionMessages(session: Long)

    /**
     * Deletes the session's messages and their reactions in one transaction. The foreign key would
     * cascade on its own; the explicit delete keeps that true even with foreign keys off.
     */
    @Transaction
    suspend fun clearSession(session: Long) {
        clearSessionReactions(session)
        clearSessionMessages(session)
    }
}

@Dao
interface SessionDao {
    @Query(
        "SELECT s.id, s.title, s.updatedAt, (SELECT COUNT(*) FROM messages m WHERE m.sessionId = s.id) AS messageCount " +
            "FROM sessions s ORDER BY s.updatedAt DESC",
    )
    fun observeSummaries(): Flow<List<SessionSummary>>

    @Query("SELECT * FROM sessions WHERE id = :id")
    fun observe(id: Long): Flow<SessionEntity?>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun get(id: Long): SessionEntity?

    @Query("SELECT id FROM sessions ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestId(): Long?

    @Insert
    suspend fun insert(s: SessionEntity): Long

    @Update
    suspend fun update(s: SessionEntity)

    @Query("UPDATE sessions SET updatedAt = :at WHERE id = :id")
    suspend fun touch(id: Long, at: Long = System.currentTimeMillis())

    /** Chats Chi left out of dreaming. */
    @Query("SELECT id FROM sessions WHERE noDream = 1")
    suspend fun noDreamIds(): List<Long>

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface NoteDao {
    @Insert
    suspend fun insert(n: NoteEntity): Long

    /** Live notes containing [q], newest first; private ones only when [includePrivate]. Never tombstones. */
    @Query(
        "SELECT * FROM notes WHERE deletedAt IS NULL AND (:includePrivate = 1 OR `private` = 0) " +
            "AND text LIKE '%' || :q || '%' ORDER BY id DESC LIMIT :limit",
    )
    suspend fun search(q: String, limit: Int, includePrivate: Boolean): List<NoteEntity>

    /** The newest live notes; private ones only when [includePrivate]. Never tombstones. */
    @Query("SELECT * FROM notes WHERE deletedAt IS NULL AND (:includePrivate = 1 OR `private` = 0) ORDER BY id DESC LIMIT :limit")
    suspend fun latest(limit: Int, includePrivate: Boolean): List<NoteEntity>

    /** Every live note, newest first, for Memory > Scratch pad. */
    @Query("SELECT * FROM notes WHERE deletedAt IS NULL ORDER BY createdAt DESC, id DESC")
    fun observeLive(): Flow<List<NoteEntity>>

    /** Tombstoned notes, most recently deleted first (the Deleted filter). */
    @Query("SELECT * FROM notes WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC, id DESC")
    fun observeDeleted(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun get(id: Long): NoteEntity?

    /** Text of every live private note, for the local-only masking set (ChatMemory). */
    /** Every note, tombstones included (the dream gather masks deleted private notes too). */
    @Query("SELECT * FROM notes ORDER BY id")
    suspend fun all(): List<NoteEntity>

    @Query("SELECT text FROM notes WHERE deletedAt IS NULL AND `private` = 1")
    suspend fun livePrivateTexts(): List<String>

    /** How many live notes of [source] hold [text] for message [messageId] (the Pin de-dup). */
    @Query("SELECT COUNT(*) FROM notes WHERE deletedAt IS NULL AND source = :source AND sourceMessageId = :messageId AND text = :text")
    suspend fun countLive(source: String, messageId: Long, text: String): Int

    /** Chi's edit of a live note. Returns the rows changed (0 when it is gone or deleted). */
    @Query("UPDATE notes SET text = :text, `private` = :isPrivate, updatedAt = :at WHERE id = :id AND deletedAt IS NULL")
    suspend fun edit(id: Long, text: String, isPrivate: Boolean, at: Long): Int

    @Query("UPDATE notes SET deletedAt = :at WHERE id = :id AND deletedAt IS NULL")
    suspend fun softDelete(id: Long, at: Long): Int

    @Query("UPDATE notes SET deletedAt = NULL WHERE id = :id AND deletedAt IS NOT NULL")
    suspend fun restore(id: Long): Int
}

/**
 * v1 -> v2: adds sessions. Every existing message moves into session 1 ("First chat"), so no
 * history is lost; the session table and column are added, nothing is dropped.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `fallbackEnabled` INTEGER, `pin` TEXT, `waitSeconds` INTEGER)",
        )
        val now = System.currentTimeMillis()
        db.execSQL("INSERT INTO `sessions` (`id`, `title`, `createdAt`, `updatedAt`) VALUES (1, 'First chat', $now, $now)")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `sessionId` INTEGER NOT NULL DEFAULT 1")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)")
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `reasoning` TEXT")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `toolCallsJson` TEXT")
    }
}

/**
 * Every AppDatabase migration, oldest first. The app builder and the migration tests
 * (src/sharedTest, dev.lattice.edge.data.schema) both use this list, so a new migration added
 * here is tested by `all_migrations_reach_latest` without a new test. scripts/check-room-schemas.py
 * fails CI if a version step has no Migration in this list.
 */
val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)

@Database(
    entities = [
        MessageEntity::class,
        NoteEntity::class,
        SessionEntity::class,
        MemoryRecordEntity::class,
        MemoryStagingEntity::class,
        MemoryAuditLogEntity::class,
        MemoryBundleVersionEntity::class,
        MessageReactionEntity::class,
        MemoryProposalEntity::class,
        DreamRunEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun noteDao(): NoteDao
    abstract fun sessionDao(): SessionDao
    abstract fun memoryRecordDao(): MemoryRecordDao
    abstract fun memoryStagingDao(): MemoryStagingDao
    abstract fun memoryAuditLogDao(): MemoryAuditLogDao
    abstract fun memoryBundleVersionDao(): MemoryBundleVersionDao
    abstract fun messageReactionDao(): MessageReactionDao
    abstract fun memoryProposalDao(): MemoryProposalDao
    abstract fun dreamRunDao(): DreamRunDao

    companion object {
        /**
         * Shared open callback. Room creates tables from the entities on a fresh install and never
         * runs MIGRATION_3_4 there, and Room's schema validation ignores triggers, so the memory
         * uniqueness triggers are (re)created here with IF NOT EXISTS on every open: fresh
         * installs, upgraded installs and a database that lost them all end up with both.
         * The migration tests open their fresh-create database with this same callback.
         */
        val CALLBACK: RoomDatabase.Callback = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                createMemoryTriggers(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                createMemoryTriggers(db)
            }
        }

        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx, AppDatabase::class.java, "lattice-edge.db")
                .addMigrations(*ALL_MIGRATIONS)
                .addCallback(CALLBACK)
                .build()
    }
}
