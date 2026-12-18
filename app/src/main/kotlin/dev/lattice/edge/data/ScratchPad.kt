package dev.lattice.edge.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.screen.LocalOnlyRows
import kotlinx.coroutines.flow.Flow

/** Who wrote a scratch pad note ([NoteEntity.source]). Unknown values show as [TOOL]. */
object NoteSource {
    /** The model, through the remember tool. Every note from before v6 is one. */
    const val TOOL = "tool"

    /** Chi pinned a reply (the Pin reaction effect). */
    const val PIN = "pin"

    /** Chi wrote or added it in Memory > Scratch pad. */
    const val USER = "user"

    /** A dreaming tidy-up (phase 3). */
    const val DREAM = "dream"

    /** The word a row shows for [source]. */
    fun label(source: String): String = when (source) {
        PIN -> "pin"
        USER -> "Chi"
        DREAM -> "dream"
        else -> "tool"
    }
}

/**
 * v5 -> v6: the scratch pad columns on notes. Existing rows become tool notes (`source` 'tool') that
 * are not private (`private` 0), never edited and not deleted. The SQL matches [NoteEntity].
 */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `notes` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'tool'")
        db.execSQL("ALTER TABLE `notes` ADD COLUMN `private` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `notes` ADD COLUMN `sourceMessageId` INTEGER")
        db.execSQL("ALTER TABLE `notes` ADD COLUMN `derivedFrom` TEXT")
        db.execSQL("ALTER TABLE `notes` ADD COLUMN `updatedAt` INTEGER")
        db.execSQL("ALTER TABLE `notes` ADD COLUMN `deletedAt` INTEGER")
    }
}

/**
 * Memory > Scratch pad and the Pin effect, over the notes table. Deletes are tombstones
 * ([NoteEntity.deletedAt]) that Restore brings back. The Debug panel gets outcomes only, never note text.
 */
class ScratchPad(
    private val dao: NoteDao,
    /** Private mode right now: notes written while it is on are private. */
    private val privateMode: suspend () -> Boolean = { false },
    private val debugLog: DebugLog? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** The chat row a pin copies, so the note inherits its privacy; null when unknown. */
    private val sourceMessage: suspend (Long) -> MessageEntity? = { null },
) {
    fun observeLive(): Flow<List<NoteEntity>> = dao.observeLive()

    fun observeDeleted(): Flow<List<NoteEntity>> = dao.observeDeleted()

    /**
     * Pin effect: stores [replyText] exactly as given (the reply as it was when Chi tapped), source
     * [NoteSource.PIN], with [messageId]. Private when Private mode is on now, when the reply was
     * written in Private mode (messages.private), or when the reply is marked on-device only
     * ([LocalOnlyRows]): notes have no on-device-only column, and a private note keeps web and MCP tools off for that turn.
     * Returns the note id, or
     * null when the reply is blank or a live pin of this reply with the same text already exists
     * (Pin removed and added again, or chosen again in the meaning sheet).
     */
    suspend fun pin(messageId: Long, replyText: String): Long? {
        if (replyText.isBlank()) {
            debugLog?.add("scratch", detail = "pin skipped: empty reply")
            return null
        }
        if (dao.countLive(NoteSource.PIN, messageId, replyText) > 0) {
            debugLog?.add("scratch", detail = "pin skipped: already pinned")
            return null
        }
        val id = dao.insert(
            NoteEntity(
                text = replyText,
                createdAt = clock(),
                source = NoteSource.PIN,
                isPrivate = privateMode() || inheritsPrivacy(messageId),
                sourceMessageId = messageId,
            ),
        )
        debugLog?.add("scratch", detail = "pinned 1 reply")
        return id
    }

    private suspend fun inheritsPrivacy(messageId: Long): Boolean {
        val m = sourceMessage(messageId) ?: return false
        return m.isPrivate || LocalOnlyRows.isMarked(m.routeReason)
    }

    /** A note Chi typed in the scratch pad. Null when [text] is blank. */
    suspend fun add(text: String, isPrivate: Boolean): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val id = dao.insert(NoteEntity(text = trimmed, createdAt = clock(), source = NoteSource.USER, isPrivate = isPrivate))
        debugLog?.add("scratch", detail = "added 1 note")
        return id
    }

    /** Chi's edit; the source stays. False when the note is gone, deleted, or [text] is blank. */
    suspend fun edit(id: Long, text: String, isPrivate: Boolean): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val ok = dao.edit(id, trimmed, isPrivate, clock()) > 0
        debugLog?.add("scratch", detail = if (ok) "edited 1 note" else "edit refused")
        return ok
    }

    /** Moves the note to Deleted (a tombstone); [restore] brings it back. */
    suspend fun delete(id: Long): Boolean {
        val ok = dao.softDelete(id, clock()) > 0
        debugLog?.add("scratch", detail = if (ok) "deleted 1 note" else "delete refused")
        return ok
    }

    suspend fun restore(id: Long): Boolean {
        val ok = dao.restore(id) > 0
        debugLog?.add("scratch", detail = if (ok) "restored 1 note" else "restore refused")
        return ok
    }
}
