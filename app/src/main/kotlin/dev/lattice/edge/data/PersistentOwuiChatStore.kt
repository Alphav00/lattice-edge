package dev.lattice.edge.data

import android.content.Context
import dev.lattice.edge.engine.OwuiChatLink
import dev.lattice.edge.engine.OwuiChatStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class StoredChatLink(
    val chatId: String,
    val lastAssistantId: String? = null,
)

/**
 * Persistent [OwuiChatStore] backed by SharedPreferences so session -> OWUI chat mappings
 * survive process restarts without altering the Room database schema.
 */
class PersistentOwuiChatStore(ctx: Context) : OwuiChatStore {
    private val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override suspend fun get(sessionId: String): OwuiChatLink? = withContext(Dispatchers.IO) {
        val raw = prefs.getString(sessionId, null) ?: return@withContext null
        runCatching {
            val decoded = json.decodeFromString(StoredChatLink.serializer(), raw)
            OwuiChatLink(decoded.chatId, decoded.lastAssistantId)
        }.getOrNull()
    }

    override suspend fun put(sessionId: String, link: OwuiChatLink) {
        withContext(Dispatchers.IO) {
            val encoded = json.encodeToString(
                StoredChatLink.serializer(),
                StoredChatLink(link.chatId, link.lastAssistantId),
            )
            prefs.edit().putString(sessionId, encoded).apply()
        }
    }

    override suspend fun delete(sessionId: String) {
        withContext(Dispatchers.IO) {
            prefs.edit().remove(sessionId).apply()
        }
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            prefs.edit().clear().apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "owui_chat_links"
    }
}
