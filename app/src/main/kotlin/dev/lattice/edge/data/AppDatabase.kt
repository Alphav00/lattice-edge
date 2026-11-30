package dev.lattice.edge.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** One row per message of the single conversation shared by all engines. */
@Entity(tableName = "messages")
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
)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages ORDER BY id")
    fun observeAll(): Flow<List<MessageEntity>>

    @Query("SELECT * FROM (SELECT * FROM messages WHERE isError = 0 ORDER BY id DESC LIMIT :limit) ORDER BY id")
    suspend fun recentForHistory(limit: Int): List<MessageEntity>

    @Insert
    suspend fun insert(m: MessageEntity): Long
}

@Dao
interface NoteDao {
    @Insert
    suspend fun insert(n: NoteEntity): Long

    @Query("SELECT * FROM notes WHERE text LIKE '%' || :q || '%' ORDER BY id DESC LIMIT :limit")
    suspend fun search(q: String, limit: Int): List<NoteEntity>

    @Query("SELECT * FROM notes ORDER BY id DESC LIMIT :limit")
    suspend fun latest(limit: Int): List<NoteEntity>
}

@Database(entities = [MessageEntity::class, NoteEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun noteDao(): NoteDao

    companion object {
        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx, AppDatabase::class.java, "lattice-edge.db").build()
    }
}
