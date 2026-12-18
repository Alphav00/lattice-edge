package dev.lattice.edge.data

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.secretStore by preferencesDataStore(name = "secrets")

/**
 * CF_CLIENT_ID / CF_CLIENT_SECRET are the Cloudflare Access service token for the user's own search server
 * (Settings > Tools > Web search). Nothing else uses it.
 */
enum class SecretKey { CF_CLIENT_ID, CF_CLIENT_SECRET }

/**
 * Secrets in a Preferences DataStore, each value sealed with Tink AES256-GCM.
 * The Tink keyset is itself wrapped by an Android Keystore master key, so the ciphertext
 * on disk is useless without this device's Keystore. Values are never logged.
 */
class SecretStore(private val ctx: Context) {

    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(ctx, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    /** Which secrets are currently saved (names only, for the Settings UI). */
    val saved: Flow<Set<SecretKey>> = ctx.secretStore.data.map { prefs ->
        SecretKey.entries.filter { !prefs[stringPreferencesKey(it.name)].isNullOrEmpty() }.toSet()
    }

    suspend fun put(key: SecretKey, value: String) = withContext(Dispatchers.IO) {
        val ct = aead.encrypt(value.toByteArray(Charsets.UTF_8), key.name.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(ct, Base64.NO_WRAP)
        ctx.secretStore.edit { it[stringPreferencesKey(key.name)] = encoded }
    }

    suspend fun clear(key: SecretKey) {
        ctx.secretStore.edit { it.remove(stringPreferencesKey(key.name)) }
    }

    /** Removes secrets that earlier builds stored under [names] (the N1/N2 cleanup). A name that is not stored is ignored. */
    suspend fun clearRetired(names: Collection<String>) {
        ctx.secretStore.edit { prefs -> names.forEach { prefs.remove(stringPreferencesKey(it)) } }
    }

    /** Returns "" when missing or undecryptable (e.g. Keystore key lost after a restore). */
    suspend fun get(key: SecretKey): String = withContext(Dispatchers.IO) {
        val encoded = ctx.secretStore.data.first()[stringPreferencesKey(key.name)] ?: return@withContext ""
        runCatching {
            String(aead.decrypt(Base64.decode(encoded, Base64.NO_WRAP), key.name.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    /** Saves a named secret (for example an MCP server token), sealed like the fixed keys. */
    suspend fun putNamed(name: String, value: String) = withContext(Dispatchers.IO) {
        val k = namedKey(name)
        val ct = aead.encrypt(value.toByteArray(Charsets.UTF_8), k.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(ct, Base64.NO_WRAP)
        ctx.secretStore.edit { it[stringPreferencesKey(k)] = encoded }
    }

    suspend fun clearNamed(name: String) {
        ctx.secretStore.edit { it.remove(stringPreferencesKey(namedKey(name))) }
    }

    /** Returns "" when missing or undecryptable. */
    suspend fun getNamed(name: String): String = withContext(Dispatchers.IO) {
        val k = namedKey(name)
        val encoded = ctx.secretStore.data.first()[stringPreferencesKey(k)] ?: return@withContext ""
        runCatching {
            String(aead.decrypt(Base64.decode(encoded, Base64.NO_WRAP), k.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun namedKey(name: String): String = "named:$name"

    private companion object {
        const val KEYSET_NAME = "lattice_edge_keyset"
        const val KEYSET_PREFS = "lattice_edge_keyset_prefs"
        const val MASTER_KEY_URI = "android-keystore://lattice_edge_master_key"
    }
}
