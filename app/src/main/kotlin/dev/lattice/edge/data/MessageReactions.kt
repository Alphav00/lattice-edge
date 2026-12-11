package dev.lattice.edge.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * One emoji reaction on one message (assistant replies in phase 1). [emoji] is stored as tapped
 * (NFC); lexicon lookups and use counts go through EmojiKey.normalize. Deleting the message deletes
 * its reactions (ON DELETE CASCADE; Room turns PRAGMA foreign_keys on for a database with foreign keys).
 */
@Entity(
    tableName = "message_reactions",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["messageId", "emoji"], unique = true), Index("messageId")],
)
data class MessageReactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long,
    val emoji: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/** An emoji and how many reactions use it (raw, as stored). */
data class EmojiCount(val emoji: String, val uses: Int)

@Dao
interface MessageReactionDao {
    /** Every reaction in [session], oldest first, for the chips under each reply. */
    @Query(
        "SELECT r.* FROM message_reactions r INNER JOIN messages m ON m.id = r.messageId " +
            "WHERE m.sessionId = :session ORDER BY r.createdAt, r.id",
    )
    fun observeSession(session: Long): Flow<List<MessageReactionEntity>>

    @Query("SELECT * FROM message_reactions WHERE messageId = :messageId ORDER BY createdAt, id")
    suspend fun forMessage(messageId: Long): List<MessageReactionEntity>

    /** Reactions on the newest assistant row of [session] (an error row has none, so nothing is said). */
    @Query(
        "SELECT emoji FROM message_reactions WHERE messageId = " +
            "(SELECT id FROM messages WHERE sessionId = :session AND role = 'ASSISTANT' ORDER BY id DESC LIMIT 1) " +
            "ORDER BY createdAt, id",
    )
    suspend fun onLastAssistant(session: Long): List<String>

    /** Reactions on assistant replies after the dream cutoff: the only reactions a dream counts. */
    @Query(
        "SELECT r.* FROM message_reactions r INNER JOIN messages m ON m.id = r.messageId " +
            "WHERE m.role = 'ASSISTANT' AND m.id > :cutoff ORDER BY r.id",
    )
    suspend fun onAssistantAfter(cutoff: Long): List<MessageReactionEntity>

    @Query("SELECT emoji, COUNT(*) AS uses FROM message_reactions GROUP BY emoji")
    suspend fun counts(): List<EmojiCount>

    @Query("SELECT emoji, COUNT(*) AS uses FROM message_reactions GROUP BY emoji")
    fun observeCounts(): Flow<List<EmojiCount>>

    /** -1 when (messageId, emoji) is already there. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(r: MessageReactionEntity): Long

    @Query("DELETE FROM message_reactions WHERE id = :id")
    suspend fun delete(id: Long)
}

/** v4 -> v5: adds message_reactions. Nothing else changes; the SQL matches [MessageReactionEntity]. */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `message_reactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`messageId` INTEGER NOT NULL, `emoji` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_message_reactions_messageId_emoji` " +
                "ON `message_reactions` (`messageId`, `emoji`)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_reactions_messageId` ON `message_reactions` (`messageId`)")
    }
}
