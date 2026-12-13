package dev.lattice.edge.ime.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.lattice.edge.ime.CloudRule
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "saved_prompts")
data class SavedPromptEntity(
    @PrimaryKey val id: String,
    val title: String,
    val body: String,
    /** Comma-joined tags. */
    val tags: String = "",
    val macroPresetId: String? = null,
    /**
     * May this prompt use Open WebUI? On by default: the cloud still opens only when Open WebUI is the chosen
     * engine and "Allow cloud everywhere" or a per-app rule is on. Off means "Keep on phone" (runs locally, #102).
     */
    val allowCloud: Boolean = true,
    val pinned: Boolean = false,
    val pinnedOrder: Int = 0,
    val useCount: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long = 0,
    val sourceHash: String,
)

@Entity(tableName = "macro_presets")
data class MacroPresetEntity(@PrimaryKey val id: String, val name: String, val macros: String, val macroSetVersion: Int)

@Entity(tableName = "cloud_rules")
data class CloudRuleEntity(@PrimaryKey val id: String, val hostPackage: String, val action: String, val enabled: Boolean, val createdAt: Long)

/** The core rule for this stored row. One mapping, so the keyboard, the app and the policy cannot drift. */
fun CloudRuleEntity.toCloudRule(): CloudRule = CloudRule(hostPackage, action, enabled)

@Entity(tableName = "never_ai_packages")
data class NeverAiEntity(@PrimaryKey val hostPackage: String)

@Entity(tableName = "custom_macros")
data class CustomMacroEntity(
    @PrimaryKey val id: String,
    val name: String,
    val fragment: String,
    val gridOrder: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val sourceHash: String,
    /** 0..11 slot index on the 12-key macro pad, or null when drawer-only. */
    val gridSlot: Int? = null,
)

@Dao
interface ImeDao {
    @Query("SELECT * FROM saved_prompts WHERE (:q = '' OR title LIKE '%' || :q || '%' OR body LIKE '%' || :q || '%' OR tags LIKE '%' || :q || '%') ORDER BY pinned DESC, pinnedOrder, lastUsedAt DESC")
    fun searchPrompts(q: String): Flow<List<SavedPromptEntity>>
    @Query("SELECT * FROM saved_prompts WHERE id = :id") suspend fun promptById(id: String): SavedPromptEntity?
    @Upsert suspend fun upsertPrompt(p: SavedPromptEntity)
    @Query("DELETE FROM saved_prompts WHERE id = :id") suspend fun deletePrompt(id: String)
    @Query("UPDATE saved_prompts SET useCount = useCount + 1, lastUsedAt = :at WHERE id = :id") suspend fun markUsed(id: String, at: Long)
    @Query("SELECT COALESCE(MAX(pinnedOrder), 0) FROM saved_prompts WHERE pinned = 1") suspend fun maxPinnedOrder(): Int
    @Query("UPDATE saved_prompts SET pinned = :pinned, pinnedOrder = :pinnedOrder, updatedAt = :at WHERE id = :id")
    suspend fun setPromptPinned(id: String, pinned: Boolean, pinnedOrder: Int, at: Long)
    @Query("UPDATE saved_prompts SET pinnedOrder = :pinnedOrder, updatedAt = :at WHERE id = :id")
    suspend fun setPromptPinnedOrder(id: String, pinnedOrder: Int, at: Long)
    @Query("SELECT id FROM saved_prompts WHERE pinned = 1 ORDER BY pinnedOrder, lastUsedAt DESC")
    suspend fun pinnedPromptIdsInOrder(): List<String>

    /**
     * Moves pinned prompt [id] one place up ([delta] = -1) or down ([delta] = 1) by swapping it with
     * its neighbour in the displayed pin order, then writes 0..n-1 back to every pinned row so no two
     * pins share a pinnedOrder. One transaction: the list never shows a half-applied move.
     */
    @Transaction
    suspend fun movePinnedPrompt(id: String, delta: Int, at: Long) {
        val reordered = swapPinnedNeighbour(pinnedPromptIdsInOrder(), id, delta) ?: return
        reordered.forEachIndexed { index, pid -> setPromptPinnedOrder(pid, index, at) }
    }

    @Query("UPDATE saved_prompts SET allowCloud = :allowCloud, updatedAt = :at WHERE id = :id")
    suspend fun setPromptAllowCloud(id: String, allowCloud: Boolean, at: Long)

    @Query("SELECT * FROM macro_presets ORDER BY name, id") fun macroPresets(): Flow<List<MacroPresetEntity>>
    @Query("SELECT * FROM macro_presets WHERE id = :id") suspend fun macroPresetById(id: String): MacroPresetEntity?
    @Upsert suspend fun upsertMacroPreset(preset: MacroPresetEntity)
    @Query("DELETE FROM macro_presets WHERE id = :id") suspend fun deleteMacroPreset(id: String)

    @Query("SELECT * FROM cloud_rules") suspend fun cloudRules(): List<CloudRuleEntity>
    @Query("SELECT * FROM cloud_rules") fun cloudRulesFlow(): Flow<List<CloudRuleEntity>>
    @Upsert suspend fun upsertRule(r: CloudRuleEntity)

    @Query("SELECT hostPackage FROM never_ai_packages") suspend fun neverAi(): List<String>
    /** The same list as a flow, so a block from Settings or an agent reaches an open keyboard. */
    @Query("SELECT hostPackage FROM never_ai_packages ORDER BY hostPackage") fun neverAiFlow(): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addNeverAi(e: NeverAiEntity)
    @Query("DELETE FROM never_ai_packages WHERE hostPackage = :hostPackage") suspend fun removeNeverAi(hostPackage: String)

    @Query("SELECT * FROM custom_macros ORDER BY gridOrder, id") fun customMacros(): Flow<List<CustomMacroEntity>>
    @Query("SELECT * FROM custom_macros WHERE id = :id") suspend fun macroById(id: String): CustomMacroEntity?
    @Upsert suspend fun upsertMacro(m: CustomMacroEntity)
    @Query("DELETE FROM custom_macros WHERE id = :id") suspend fun deleteMacro(id: String)
    @Query("SELECT COALESCE(MAX(gridOrder), 0) FROM custom_macros") suspend fun maxMacroOrder(): Int
    @Query("UPDATE custom_macros SET gridOrder = :gridOrder, updatedAt = :at WHERE id = :id")
    suspend fun setMacroGridOrder(id: String, gridOrder: Int, at: Long)
    @Query("UPDATE custom_macros SET gridSlot = NULL, updatedAt = :at WHERE gridSlot = :slot")
    suspend fun clearMacroSlot(slot: Int, at: Long)
    @Query("UPDATE custom_macros SET gridSlot = :slot, updatedAt = :at WHERE id = :id")
    suspend fun setMacroSlot(id: String, slot: Int?, at: Long)

    @Transaction
    suspend fun assignMacroSlot(id: String, slot: Int?, at: Long) {
        require(slot == null || slot in 0..11) { "gridSlot must be null or in 0..11, got $slot" }
        if (slot != null) clearMacroSlot(slot, at)
        setMacroSlot(id, slot, at)
    }
}

/**
 * Returns [orderedIds] with [id] swapped with the item [delta] places away (-1 up, 1 down), or null
 * when [id] is not in the list or the move would leave it (top item up, bottom item down).
 */
fun swapPinnedNeighbour(orderedIds: List<String>, id: String, delta: Int): List<String>? {
    require(delta == -1 || delta == 1) { "delta must be -1 or 1, got $delta" }
    val from = orderedIds.indexOf(id)
    if (from < 0) return null
    val to = from + delta
    if (to !in orderedIds.indices) return null
    return orderedIds.toMutableList().also {
        it[from] = orderedIds[to]
        it[to] = id
    }
}

val IME_MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE custom_macros ADD COLUMN gridSlot INTEGER DEFAULT NULL")
    }
}

/**
 * Every ImeDatabase migration, oldest first. The builder and the migration tests
 * (src/sharedTest, dev.lattice.edge.data.schema) share this list; each version bump
 * adds its Migration here and commits the new schemas/ JSON.
 */
val IME_MIGRATIONS: Array<Migration> = arrayOf(IME_MIGRATION_1_2)

@Database(
    entities = [SavedPromptEntity::class, MacroPresetEntity::class, CloudRuleEntity::class, NeverAiEntity::class, CustomMacroEntity::class],
    version = 2, exportSchema = true,
)
abstract class ImeDatabase : RoomDatabase() {
    abstract fun dao(): ImeDao
    companion object {
        @Volatile private var instance: ImeDatabase? = null
        fun get(ctx: Context): ImeDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx.applicationContext, ImeDatabase::class.java, "lattice_ime.db")
                .addMigrations(*IME_MIGRATIONS)
                .addCallback(SavedPromptCloudUpgrade(ctx.applicationContext))
                .build().also { instance = it }
        }
    }
}

/**
 * One-time data fix, no schema change: every prompt saved before this build was stored with allowCloud = false
 * (each save path hardcoded it and no switch could turn it on), so Library prompts never reached Open WebUI.
 * On the first open after the upgrade every saved prompt is set to allow the cloud once; after that the
 * per-prompt "Keep on phone" switch is the user's. The flag lives in its own prefs file so a reinstall reruns it
 * only on an empty table.
 */
internal class SavedPromptCloudUpgrade(private val ctx: Context) : RoomDatabase.Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(DONE, false)) return
        db.execSQL("UPDATE saved_prompts SET allowCloud = 1")
        // commit(), not apply(): a lost write would rerun the flip and undo a later "Keep on phone" choice.
        prefs.edit().putBoolean(DONE, true).commit()
    }

    companion object {
        const val PREFS = "lattice_ime_db_upgrades"
        const val DONE = "saved_prompts_allow_cloud_v1"
    }
}
