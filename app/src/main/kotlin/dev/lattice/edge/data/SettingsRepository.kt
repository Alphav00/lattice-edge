package dev.lattice.edge.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.RouteMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsStore by preferencesDataStore(name = "settings")

enum class Backend { CPU, GPU, NPU }

/** System = follow dark mode; Obsidian = dark tokens; Plaza = light tokens. */
enum class ThemeMode { SYSTEM, OBSIDIAN, PLAZA }

/** Non-secret settings. Secrets live in [SecretStore]. */
data class AppSettings(
    val owuiBaseUrl: String = DEFAULT_OWUI_BASE_URL,
    /** Default OWUI model id used when Auto routes to OWUI. */
    val owuiModel: String = "",
    val routeMode: RouteMode = RouteMode.AUTO,
    val privateMode: Boolean = false,
    val toolsEnabled: Boolean = true,
    val backend: Backend = Backend.GPU,
    val modelUrl: String = "",
    val serviceEnabled: Boolean = false,
    val choice: ModelChoice = ModelChoice.Auto,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    companion object {
        /** Chi's OWUI host (public, behind Cloudflare Access). Not a secret; editable in Settings. */
        const val DEFAULT_OWUI_BASE_URL = "https://webui.pathofphi.com"
    }
}

class SettingsRepository(private val ctx: Context) {
    private object K {
        val baseUrl = stringPreferencesKey("owui_base_url")
        val model = stringPreferencesKey("owui_model")
        val mode = stringPreferencesKey("route_mode")
        val private = booleanPreferencesKey("private_mode")
        val tools = booleanPreferencesKey("tools_enabled")
        val backend = stringPreferencesKey("backend")
        val modelUrl = stringPreferencesKey("model_url")
        val service = booleanPreferencesKey("service_enabled")
        val choice = stringPreferencesKey("model_choice")
        val theme = stringPreferencesKey("theme_mode")
    }

    val flow: Flow<AppSettings> = ctx.settingsStore.data.map { it.toSettings() }

    suspend fun snapshot(): AppSettings = flow.first()

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            owuiBaseUrl = this[K.baseUrl] ?: d.owuiBaseUrl,
            owuiModel = this[K.model] ?: d.owuiModel,
            routeMode = this[K.mode]?.let { runCatching { RouteMode.valueOf(it) }.getOrNull() } ?: d.routeMode,
            privateMode = this[K.private] ?: d.privateMode,
            toolsEnabled = this[K.tools] ?: d.toolsEnabled,
            backend = this[K.backend]?.let { runCatching { Backend.valueOf(it) }.getOrNull() } ?: d.backend,
            modelUrl = this[K.modelUrl] ?: d.modelUrl,
            serviceEnabled = this[K.service] ?: d.serviceEnabled,
            choice = ModelChoice.decode(this[K.choice]),
            themeMode = this[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
        )
    }

    suspend fun setOwuiBaseUrl(v: String) = ctx.settingsStore.edit { it[K.baseUrl] = v.trim() }
    suspend fun setOwuiModel(v: String) = ctx.settingsStore.edit { it[K.model] = v }
    suspend fun setRouteMode(v: RouteMode) = ctx.settingsStore.edit { it[K.mode] = v.name }
    suspend fun setPrivate(v: Boolean) = ctx.settingsStore.edit { it[K.private] = v }
    suspend fun setToolsEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.tools] = v }
    suspend fun setBackend(v: Backend) = ctx.settingsStore.edit { it[K.backend] = v.name }
    suspend fun setModelUrl(v: String) = ctx.settingsStore.edit { it[K.modelUrl] = v.trim() }
    suspend fun setThemeMode(v: ThemeMode) = ctx.settingsStore.edit { it[K.theme] = v.name }
    suspend fun setServiceEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.service] = v }
    suspend fun setChoice(v: ModelChoice) = ctx.settingsStore.edit {
        it[K.choice] = v.encode()
        if (v is ModelChoice.Remote) it[K.model] = v.modelId
    }
}
