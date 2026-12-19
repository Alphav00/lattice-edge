package dev.lattice.edge.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.lattice.edge.net.WebSearchAccess
import kotlinx.coroutines.flow.first

/**
 * The one-time cleanup after Open WebUI and Chatterbox were removed (N1/N2). Old builds stored a server
 * address, a model, a pause flag and a few Chatterbox paths in the settings file, two API keys in the secret
 * store, and per-prompt cloud flags; nothing reads them now, and a stale secret should not sit on the phone.
 *
 * Settings that still exist keep their values: [SettingsRepository] already reads an old file cleanly (an
 * unknown model choice becomes Auto, the Chatterbox voice becomes the default on-device one, extra keys are
 * ignored). This only removes what is left over. It runs once ([DONE_KEY]) so a token the user saves later is
 * never taken for an old one.
 */
object RetiredSettings {
    /** Settings-file keys no build reads any more. */
    val PREF_KEYS: List<String> = listOf(
        "owui_base_url", "owui_model", "owui_paused", "send_phone_tools_to_owui",
        "chatterbox_base_url", "chatterbox_speech_path", "chatterbox_health_path", "chatterbox_voice_name",
    )

    /** Secrets only Open WebUI and Chatterbox used. */
    val SECRET_NAMES: List<String> = listOf("OWUI_API_KEY", "CHATTERBOX_API_KEY")

    /** SharedPreferences files only the removed features wrote. */
    val PREF_FILES: List<String> = listOf("owui_chat_links", "lattice_ime_cloud")

    const val DONE_KEY = "retired_owui_cleanup_v1"

    /**
     * The Cloudflare Access token is the one old secret that still has a use: web search sends it to the
     * user's own https search address. It stays only when such an address is saved; otherwise it served only
     * Open WebUI and Chatterbox, and goes.
     */
    fun keepAccessToken(searxngUrl: String): Boolean = WebSearchAccess.isHttpsAddress(searxngUrl)

    /** What was removed, for a debug line (counts only, never values). */
    data class Outcome(val prefKeysRemoved: Int, val secretsCleared: Int, val tokenCleared: Boolean, val alreadyDone: Boolean)

    /**
     * Runs the cleanup on [store]. [clearSecrets] removes secrets by name, [clearToken] removes the Cloudflare
     * token pair, [deleteFile] removes a SharedPreferences file by name. Each is a lambda so the logic runs
     * without the Keystore in tests.
     */
    suspend fun run(
        store: DataStore<Preferences>,
        clearSecrets: suspend (List<String>) -> Unit,
        clearToken: suspend () -> Unit,
        deleteFile: (String) -> Unit,
    ): Outcome {
        val done = booleanPreferencesKey(DONE_KEY)
        val before = store.data.first()
        if (before[done] == true) return Outcome(0, 0, tokenCleared = false, alreadyDone = true)
        val keepToken = keepAccessToken(before[stringPreferencesKey("searxng_url")].orEmpty())
        // Destructive steps first, the DONE flag last: if any step throws, the flag stays unset and the next
        // start runs the whole cleanup again (every step is safe to repeat).
        clearSecrets(SECRET_NAMES)
        if (!keepToken) clearToken()
        PREF_FILES.forEach(deleteFile)
        var removed = 0
        store.edit { prefs ->
            PREF_KEYS.forEach { name ->
                val key = prefs.asMap().keys.firstOrNull { it.name == name }
                if (key != null) { prefs.remove(key); removed++ }
            }
            prefs[done] = true
        }
        return Outcome(removed, SECRET_NAMES.size, tokenCleared = !keepToken, alreadyDone = false)
    }

    /** The app's own run: the real stores and files. */
    suspend fun run(ctx: Context, settings: SettingsRepository, secrets: SecretStore): Outcome = run(
        store = settings.store,
        clearSecrets = { secrets.clearRetired(it) },
        clearToken = { secrets.clearRetired(listOf(SecretKey.CF_CLIENT_ID.name, SecretKey.CF_CLIENT_SECRET.name)) },
        deleteFile = { ctx.deleteSharedPreferences(it) },
    )
}
