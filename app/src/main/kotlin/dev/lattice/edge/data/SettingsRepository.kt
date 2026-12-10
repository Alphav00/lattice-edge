package dev.lattice.edge.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.engine.GemmaBackend
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.engine.SpeculativeMode
import dev.lattice.edge.memory.ReactionContextMode
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.tts.ChatterboxConfig
import dev.lattice.edge.tts.ChatterboxSettings
import dev.lattice.edge.tts.TtsEngineChoice
import dev.lattice.edge.tts.TtsPrefs
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.widget.LatticeWidget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.settingsStore by preferencesDataStore(name = "settings")

/** System = follow dark mode; INSTRUMENT_DARK / INSTRUMENT_LIGHT = Tactile Instrument tokens. */
enum class ThemeMode {
    SYSTEM,
    INSTRUMENT_DARK,
    INSTRUMENT_LIGHT,
    /** Aero 2000: the Y2K scene-culture dark theme (gunmetal, aqua, bevelled panels, prismatic edges). */
    AERO_2000,
    @Deprecated("Migrated to INSTRUMENT_DARK", ReplaceWith("INSTRUMENT_DARK"))
    OBSIDIAN,
    @Deprecated("Migrated to INSTRUMENT_LIGHT", ReplaceWith("INSTRUMENT_LIGHT"))
    PLAZA,
    @Deprecated("Migrateito INSTRUMENT_LIGHT", ReplaceWith("INSTRUMENT_LIGHT"))
    HORUS,
    @Deprecated("Migrated to INSTRUMENT_DARK", ReplaceWith("INSTRUMENT_DARK"))
    HORUS_DARK;

    fun canonical(): ThemeMode = when (this) {
        SYSTEM -> SYSTEM
        INSTRUMENT_DARK, OBSIDIAN, HORUS_DARK -> INSTRUMENT_DARK
        INSTRUMENT_LIGHT, PLAZA, HORUS -> INSTRUMENT_LIGHT
        AERO_2000 -> AERO_2000
    }

    companion object {
        fun fromStored(raw: String?): ThemeMode = when (raw) {
            "INSTRUMENT_DARK", "OBSIDIAN", "HORUS_DARK" -> INSTRUMENT_DARK
            "INSTRUMENT_LIGHT", "PLAZA", "HORUS" -> INSTRUMENT_LIGHT
            "AERO_2000" -> AERO_2000
            else -> SYSTEM
        }
    }
}

/** Non-secret settings. Secrets live in [SecretStore]. */
data class AppSettings(
    val owuiBaseUrl: String = DEFAULT_OWUI_BASE_URL,
    /** Default OWUI model id used when Auto routes to OWUI. */
    val owuiModel: String = "",
    val routeMode: RouteMode = RouteMode.AUTO,
    val privateMode: Boolean = false,
    val toolsEnabled: Boolean = true,
    val backend: GemmaBackend = GemmaBackend.DEFAULT,
    /** Gemma speculative decoding (#148); opt-in in Settings, default OFF until the phone gate passes. */
    val gemmaSpeculative: SpeculativeMode = SpeculativeMode.DEFAULT,
    val modelUrl: String = "",
    val ggufModelPath: String = "",
    /** Active .litertlm file for the LiteRT-LM engine (#113); "" = legacy models/gemma.litertlm if present. */
    val litertlmModelPath: String = "",
    val serviceEnabled: Boolean = false,
    val choice: ModelChoice = ModelChoice.Auto,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** App-wide fallback defaults; a chat can override each one. */
    val fallbackEnabled: Boolean = true,
    /** Pinned engine, or null for Auto (router decides). */
    val fallbackPin: EngineId? = null,
    val fallbackWaitSeconds: Int = 20,
    /** Chat session shown in Chat and used by notification replies. 0 = none yet. */
    val currentSessionId: Long = 0,
    val systemPrompt: String = "",
    /**
     * The identity line on-device engines (Nano, Gemma, GGUF) use when no SYSTEM message replaces it.
     * Blank means no identity line. Never sent to Open WebUI.
     */
    val identityLine: String = LocalPrompt.DEFAULT_IDENTITY,
    val agentsMd: String = "",
    val sendPhoneToolsToOwui: Boolean = false,
    /** Memory Store records (namespace `user` and `user.*`) go into chat turns; `local-only` ones are not sent to Open WebUI. */
    val memoryInChat: Boolean = true,
    /**
     * Val reads the visible text of the app in front when asked (#123). Off by default; needs the screen guard
     * (Accessibility). Cloud use is a separate per-app SCREEN rule, never this switch.
     */
    val screenContextEnabled: Boolean = false,
    /** User-edited deny list for screen text, one package or `prefix.*` per line; null = [dev.lattice.edge.screen.ScreenDenyList.DEFAULT]. */
    val screenDenyList: String? = null,
    /** "Tell the model about reactions" (emoji lexicon and the reaction on the last reply); applies while [memoryInChat] is on. */
    val reactionContext: ReactionContextMode = ReactionContextMode.DEFAULT,
    /** App-wide sampling defaults (#52); empty = each engine's own defaults. */
    val genDefaults: GenerationOptions = GenerationOptions(),
    /** Per-chat sampling overrides by session id; a set field wins over [genDefaults]. */
    val chatGenOptions: Map<Long, GenerationOptions> = emptyMap(),
    /** "<name> everywhere": the avatar overlay over other apps. Opt-in: off until the user turns it on in Status (and grants draw-over-apps). */
    val avatarOverlay: Boolean = false,
    /** Edge the avatar bubble docks on: "LEFT" or "RIGHT" (see DockEdge.fromStored). */
    val avatarEdge: String = "RIGHT",
    /** Bubble height as a fraction of the usable screen height, 0..1. */
    val avatarY: Float = 0.38f,
    /** Visual mode for the floating companion avatar (HexCore, Orb, or custom 8-row Sprite). */
    val avatarMode: AvatarMode = AvatarMode.DEFAULT,
    /** The companion's display name (#108), already normalized: never blank (see CompanionName). */
    val companionName: String = CompanionName.HEXCORE_DEFAULT,
    /** Avatar bubble diameter in dp, EdgeDock.MIN_BUBBLE_DP..MAX_BUBBLE_DP in BUBBLE_STEP_DP steps. */
    val avatarSizeDp: Int = EdgeDock.BUBBLE_DP,
    /** Read each finished reply aloud (#112). Off by default everywhere (D1). */
    val ttsAutoSpeak: Boolean = false,
    /**
     * Voice provider. Nothing saved is the neural voice (#125 D2/D3), which routing replaces with
     * SYSTEM while no neural model is present or it failed; a saved SYSTEM stays SYSTEM.
     */
    val ttsProvider: TtsProvider = TtsProvider.DEFAULT,
    /** Speech rate, TtsPrefs.MIN_RATE..MAX_RATE; 1 = normal. */
    val ttsRate: Float = 1f,
    /** Engine voice name; "" = the engine's default voice. */
    val ttsVoice: String = "",
    /** Android TTS engine package (#127); "" = the system default engine. */
    val ttsEngine: String = "",
    /** Chatterbox server (#114), behind Cloudflare Access; https only. */
    val chatterboxBaseUrl: String = ChatterboxConfig.DEFAULT_BASE_URL,
    /** Synthesis path, OpenAI-style body (D1). */
    val chatterboxSpeechPath: String = ChatterboxConfig.DEFAULT_SPEECH_PATH,
    val chatterboxHealthPath: String = ChatterboxConfig.DEFAULT_HEALTH_PATH,
    /** Chatterbox voice by name (D3); "" = the server's default voice. */
    val chatterboxVoiceName: String = "",
) {
    /** The voice settings as one value for the speech controller. */
    val tts: TtsPrefs get() = TtsPrefs(ttsAutoSpeak, ttsProvider, ttsRate, ttsVoice, ttsEngine)

    /** The Chatterbox server settings as one value. */
    val chatterbox: ChatterboxSettings
        get() = ChatterboxSettings(chatterboxBaseUrl, chatterboxSpeechPath, chatterboxHealthPath, chatterboxVoiceName)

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
        val ggufModelPath = stringPreferencesKey("gguf_model_path")
        val litertlmModelPath = stringPreferencesKey("litertlm_model_path")
        val service = booleanPreferencesKey("service_enabled")
        val choice = stringPreferencesKey("model_choice")
        val theme = stringPreferencesKey("theme_mode")
        val fbOn = booleanPreferencesKey("fallback_enabled")
        val fbPin = stringPreferencesKey("fallback_pin")
        val fbWait = intPreferencesKey("fallback_wait_s")
        val session = longPreferencesKey("current_session")
        val systemPrompt = stringPreferencesKey("system_prompt")
        val identityLine = stringPreferencesKey("identity_line")
        val agentsMd = stringPreferencesKey("agents_md")
        val sendPhoneTools = booleanPreferencesKey("send_phone_tools_to_owui")
        val memoryInChat = booleanPreferencesKey("memory_in_chat")
        val screenContext = booleanPreferencesKey("screen_context_enabled")
        val screenDeny = stringPreferencesKey("screen_context_deny_list")
        val reactionContext = stringPreferencesKey("reaction_context")
        /** Emoji key -> times Chi skipped the first-use sheet (JSON object). Not in the Memory Store. */
        val reactionAsks = stringPreferencesKey("reaction_asks")
        val reactionDefaultsSeeded = booleanPreferencesKey("reaction_defaults_seeded")
        val genDefaults = stringPreferencesKey("gen_options_default")
        val chatGen = stringPreferencesKey("gen_options_per_chat")
        val avatarOverlay = booleanPreferencesKey("avatar_overlay")
        val avatarEdge = stringPreferencesKey("avatar_edge")
        val avatarY = floatPreferencesKey("avatar_y")
        val avatarMode = stringPreferencesKey("avatar_mode")
        val companionName = stringPreferencesKey("companion_name")
        val avatarSize = intPreferencesKey("avatar_size_dp")
        val ttsAutoSpeak = booleanPreferencesKey("tts_auto_speak")
        val ttsProvider = stringPreferencesKey("tts_provider")
        val ttsRate = floatPreferencesKey("tts_rate")
        val ttsVoice = stringPreferencesKey("tts_voice")
        val ttsEngine = stringPreferencesKey("tts_engine")
        val gemmaSpeculative = stringPreferencesKey("gemma_speculative")
        val gemmaNpuFailed = stringPreferencesKey("gemma_npu_failed_key")
        val cbBaseUrl = stringPreferencesKey("chatterbox_base_url")
        val cbSpeechPath = stringPreferencesKey("chatterbox_speech_path")
        val cbHealthPath = stringPreferencesKey("chatterbox_health_path")
        val cbVoice = stringPreferencesKey("chatterbox_voice_name")
    }

    val flow: Flow<AppSettings> = ctx.settingsStore.data.map { it.toSettings() }

    suspend fun snapshot(): AppSettings = flow.first()

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        val resolvedAvatarMode = AvatarMode.fromStored(this[K.avatarMode])
        val tts = TtsPrefs.decode(this[K.ttsAutoSpeak], this[K.ttsProvider], this[K.ttsRate], this[K.ttsVoice], this[K.ttsEngine])
        val cb = ChatterboxSettings.decode(this[K.cbBaseUrl], this[K.cbSpeechPath], this[K.cbHealthPath], this[K.cbVoice])
        return AppSettings(
            owuiBaseUrl = this[K.baseUrl] ?: d.owuiBaseUrl,
            owuiModel = this[K.model] ?: d.owuiModel,
            routeMode = this[K.mode]?.let { runCatching { RouteMode.valueOf(it) }.getOrNull() } ?: d.routeMode,
            privateMode = this[K.private] ?: d.privateMode,
            toolsEnabled = this[K.tools] ?: d.toolsEnabled,
            backend = GemmaBackend.fromStored(this[K.backend]),
            gemmaSpeculative = SpeculativeMode.fromStored(this[K.gemmaSpeculative]),
            modelUrl = this[K.modelUrl] ?: d.modelUrl,
            ggufModelPath = this[K.ggufModelPath] ?: d.ggufModelPath,
            litertlmModelPath = this[K.litertlmModelPath] ?: d.litertlmModelPath,
            serviceEnabled = this[K.service] ?: d.serviceEnabled,
            choice = ModelChoice.decode(this[K.choice]),
            themeMode = ThemeMode.fromStored(this[K.theme]),
            fallbackEnabled = this[K.fbOn] ?: d.fallbackEnabled,
            fallbackPin = this[K.fbPin]?.let { runCatching { EngineId.valueOf(it) }.getOrNull() },
            fallbackWaitSeconds: = this[K.fbWait] ?: d.fallbackWaitSeconds,
            currentSessionId = this[K.session] ?: d.currentSessionId,
            systemPrompt = this[K.systemPrompt] ?: d.systemPrompt,
            identityLine = this[K.identityLine] ?: d.identityLine,
            agentsMd = this[K.agentsMd] ?: d.agentsMd,
            sendPhoneToolsToOwui = this[K.sendPhoneTools] ?: d.sendPhoneToolsToOwui,
            memoryInChat = this[K.memoryInChat] ?: d.memoryInChat,
            screenContextEnabled = this[K.screenContext] ?: d.screenContextEnabled,
            screenDenyList = this[K.screenDeny],
            reactionContext = ReactionContextMode.fromStored(this[K.reactionContext]),
            genDefaults = GenerationOptions.decode(this[K.genDefaults]),
            chatGenOptions = GenerationOptions.decodeMap(this[K.chatGen]),
            avatarOverlay = this[K.avatarOverlay] ?: d.avatarOverlay,
            avatarEdge = if (this[K.avatarEdge] == "LEFT") "LEFT" else "RIGHT",
            avatarY = this[K.avatarY]?.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: d.avatarY,
            avatarMode = resolvedAvatarMode,
            companionName = CompanionName.resolve(this[K.companionName], isHexCore = resolvedAvatarMode == AvatarMode.HEXCORE),
            avatarSizeDp = EdgeDock.bubbleDp(this[K.avatarSize]),
            ttsAutoSpeak = tts.autoSpeak,
            ttsProvider = tts.provider,
            ttsRate = tts.rate,
            ttsVoice = tts.voice,
            ttsEngine = tts.engine,
            chatterboxBaseUrl = cb.baseUrl,
            chatterboxSpeechPath = cb.speechPath,
            chatterboxHealthPath = cb.healthPath,
            chatterboxVoiceName = cb.voiceName,
        )
    }

    suspend fun setOwuiBaseUrl(v: String) = ctx.settingsStore.edit { it[K.baseUrl] = v.trim() }
    suspend fun setOwuiModel(v: String) = ctx.settingsStore.edit { it[K.model] = v }
    suspend fun setRouteMode(v: RouteMode) = ctx.settingsStore.edit { it[K.mode] = v.name }
    suspend fun setPrivate(v: Boolean) = ctx.settingsStore.edit { it[K.private] = v }
    suspend fun setToolsEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.tools] = v }
    /** Choosing NPU also forgets a remembered NPU failure (#146), so the next load tries NPU again. */
    suspend fun setBackend(v: GemmaBackend) = ctx.settingsStore.edit {
        it[K.backend] = v.name
        if (v == GemmaBackend.NPU) it.remove(K.gemmaNpuFailed)
    }
    suspend fun setGemmaSpeculative(v: SpeculativeMode) = ctx.settingsStore.edit { it[K.gemmaSpeculative] = v.name }
    suspend fun setModelUrl(v: String) = ctx.settingsStore.edit { it[K.modelUrl] = v.trim() }
    suspend fun setGgufModelPath(v: String) = ctx.settingsStore.edit { it[K.ggufModelPath] = v.trim() }
    suspend fun setLitertlmModelPath(v: String) = ctx.settingsStore.edit { it[K.litertlmModelPath] = v.trim() }
    suspend fun setThemeMode(v: ThemeMode) {
        ctx.settingsStore.edit { it[K.theme] = v.canonical().name }
        LatticeWidget.refresh(ctx)
    }
    suspend fun setServiceEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.service] = v }
    suspend fun setFallbackEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.fbOn] = v }
    suspend fun setFallbackPin(v: EngineId?) = ctx.settingsStore.edit { if (v == null) it.remove(K.fbPin) else it[K.fbPin] = v.name }
    suspend fun setFallbackWaitSeconds(v: Int) = ctx.settingsStore.edit { it[K.fbWait] = v.coerceIn(1, 600) }
    suspend fun setCurrentSession(id: Long) = ctx.settingsStore.edit { it[K.session] = id }
    suspend fun setSystemPrompt(v: String) = ctx.settingsStore.edit { it[K.systemPrompt] = v }
    suspend fun setIdentityLine(v: String) = ctx.settingsStore.edit { it[K.identityLine] = v }
    suspend fun setAgentsMd(v: String) = ctx.settingsStore.edit { it[K.agentsMd] = v }
    suspend fun setSendPhoneToolsToOwui(v: Boolean) = ctx.settingsStore.edit { it[K.sendPhoneTools] = v }
    suspend fun setMemoryInChat(v: Boolean) = ctx.settingsStore.edit { it[K.memoryInChat] = v }
    suspend fun setScreenContextEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.screenContext] = v }
    /** Null puts back the built-in deny list. */
    suspend fun setScreenDenyList(v: String?) = ctx.settingsStore.edit { if (v == null) it.remove(K.screenDeny) else it[K.screenDeny] = v }
    suspend fun setReactionContext(v: ReactionContextMode) = ctx.settingsStore.edit { it[K.reactionContext] = v.name }

    /** Times Chi skipped the meaning sheet, by normalised emoji. */
    suspend fun reactionAsks(): Map<String, Int> = decodeAsks(ctx.settingsStore.data.first()[K.reactionAsks])

    /** Counts one more skip for [key]. */
    suspend fun bumpReactionAsk(key: String) {
        ctx.settingsStore.edit {
            val m = decodeAsks(it[K.reactionAsks]).toMutableMap()
            m[key] = (m[key] ?: 0) + 1
            it[K.reactionAsks] = Json.encodeToString(m)
        }
    }

    /** Forgets the skips for [key] (its meaning is saved now). */
    suspend fun clearReactionAsk(key: String) {
        ctx.settingsStore.edit {
            val m = decodeAsks(it[K.reactionAsks]).toMutableMap()
            if (m.remove(key) != null) it[K.reactionAsks] = Json.encodeToString(m)
        }
    }

    /** True once the five default lexicon entries were written (they are seeded once, so a deleted default stays deleted). */
    suspend fun reactionDefaultsSeeded(): Boolean = ctx.settingsStore.data.first()m,¹É•…Ñ¥½¹•™…Õ±ÑÍM••‘•‘t€ôôÑÉÕ”(€€€ÍÕÍÁ•¹™Õ¸Í•ÑI•…Ñ¥½¹•™…Õ±ÑÍM••‘•¡Øè	½½±•…¸€ôÑÉÕ”¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹É•…Ñ¥½¹•™…Õ±ÑÍM••‘•‘t€ôØô((€€€ÁÉ¥Ù…Ñ”™Õ¸‘•½‘•Í­Ì¡É…ÜèMÑÉ¥¹œü¤è5…ÀñMÑÉ¥¹œ°%¹Ğø€ô(€€€€€€€É…Üü¹±•ĞìÉÕ¹…Ñ¡¥¹œì)Í½¸¹‘•½‘•É½µMÑÉ¥¹œñ5…ÀñMÑÉ¥¹œ°%¹Ğøø¡¥Ğ¤ô¹•Ñ=É9Õ±° ¤ô¹½ÉµÁÑä ¤((€€€ÍÕÍÁ•¹™Õ¸Í•ÑÙ…Ñ…É=Ù•É±…ä¡Øè	½½±•…¸¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹…Ù…Ñ…É=Ù•É±…åt€ôØô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑÙ…Ñ…É½¬¡•‘”èMÑÉ¥¹œ°äè±½…Ğ¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€¥Ñm,¹…Ù…Ñ…É‘•t€ô¥˜€¡•‘”€ôô€‰1Pˆ¤€‰1Pˆ•±Í”€‰I%!Pˆ(€€€€€€€¥Ñm,¹…Ù…Ñ…Éet€ô¥˜€¡ä¹¥Í9…8 ¤¤€À¸Ìá˜•±Í”ä¹½•É•%¸ Á˜°€Å˜¤(€€€ô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑÙ…Ñ…É5½‘”¡ØèÙ…Ñ…É5½‘”¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹…Ù…Ñ…É5½‘•t€ôØ¹¹…µ”ô(€€€€¼¨¨MÑ½É•ÌÑ¡”¹½Éµ…±¥é•¹…µ”ì‰±…¹¬½Èµ½‘”‘•™…Õ±Ğ±•…ÉÌÑ¡”­•äÍ¼Ñ¡”…Ñ¥Ù”µ½‘”‘•™…Õ±Ğ…ÁÁ±¥•Ì¸€¨¼(€€€ÍÕÍÁ•¹™Õ¸Í•Ñ½µÁ…¹¥½¹9…µ”¡ØèMÑÉ¥¹œ¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€Ù…°¥Í!•á½É”€ôÙ…Ñ…É5½‘”¹™É½µMÑ½É•¡¥Ñm,¹…Ù…Ñ…É5½‘•t¤€ôôÙ…Ñ…É5½‘”¹!a=I(€€€€€€€Ù…°‘•™…Õ±Ñ9…µ”€ô½µÁ…¹¥½¹9…µ”¹‘•™…Õ±Ñ½È¡¥Í!•á½É”¤(€€€€€€€¥˜€¡Ø¹¥Í	±…¹¬ ¤¤ì(€€€€€€€€€€€¥Ğ¹É•µ½Ù”¡,¹½µÁ…¹¥½¹9…µ”¤(€€€€€€€ô•±Í”ì(€€€€€€€€€€€Ù…°¹…µ”€ô½µÁ…¹¥½¹9…µ”¹¹½Éµ…±¥é”¡Ø¤(€€€€€€€€€€€¥˜€¡¹…µ”€ôô‘•™…Õ±Ñ9…µ”¤¥Ğ¹É•µ½Ù”¡,¹½µÁ…¹¥½¹9…µ”¤•±Í”¥Ñm,¹½µÁ…¹¥½¹9…µ•t€ô¹…µ”(€€€€€€€ô(€€€ô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑÙ…Ñ…ÉM¥é•À¡Øè%¹Ğ¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹…Ù…Ñ…ÉM¥é•t€ô‘•½¬¹‰Õ‰‰±•À¡Ø¤ô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑQÑÍÕÑ½MÁ•…¬¡Øè	½½±•…¸¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹ÑÑÍÕÑ½MÁ•…­t€ôØô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑQÑÍAÉ½Ù¥‘•È¡ØèQÑÍAÉ½Ù¥‘•È¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹ÑÑÍAÉ½Ù¥‘•Ét€ôØ¹¹…µ”ô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑQÑÍI…Ñ”¡Øè±½…Ğ¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹ÑÑÍI…Ñ•t€ôQÑÍAÉ•™Ì¹±…µÁI…Ñ”¡Ø¤ô(€€€ÍÕÍÁ•¹™Õ¸Í•ÑQÑÍY½¥”¡ØèMÑÉ¥¹œ¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹ÑÑÍY½¥•t€ôØ¹ÑÉ¥´ ¤ô(€€€€¼¨¨(€€€€€¨Ù½¥”‰•±½¹ÌÑ¼½¹”•¹¥¹”°Í¼¡…¹¥¹œÑ¡”•¹¥¹”½•Ì‰…¬Ñ¼¥ÑÌ‘•™…Õ±ĞÙ½¥”¸Q¡”Ù½¥”(€€€€€¨¥Ì­•ÁĞİ¡•¸Ñ¡”•¹¥¹”‘½•Ì¹½ĞÉ•…±±ä¡…¹”°™½È•á…µÁ±”€‰MåÍÑ•´‘•™…Õ±ĞˆÁ¥­•İ¡¥±”Ñ¡”(€€€€€¨Í…Ù•Á…­…”¥ÌÑ¡”ÍåÍÑ•´‘•™…Õ±Ğ•¹¥¹”€¡mÍåÍÑ•µ•™…Õ±Ñt°€ˆˆİ¡•¸Õ¹­¹½İ¸¤¸(€€€€€¨¼(€€€ÍÕÍÁ•¹™Õ¸Í•ÑQÑÍ¹¥¹”¡ØèMÑÉ¥¹œ°ÍåÍÑ•µ•™…Õ±ĞèMÑÉ¥¹œ€ô€ˆˆ¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€Ù…°Á­œ€ôØ¹ÑÉ¥´ ¤(€€€€€€€¥˜€ …QÑÍ¹¥¹•¡½¥”¹Í…µ•¹¥¹”¡Á­œ°¥Ñm,¹ÑÑÍ¹¥¹•t°ÍåÍÑ•µ•™…Õ±Ğ¤¤¥Ğ¹É•µ½Ù”¡,¹ÑÑÍY½¥”¤(€€€€€€€¥Ñm,¹ÑÑÍ¹¥¹•t€ôÁ­œ(€€€ô((€€€€¼¨¨•µµ„Ì9AT™…¥±ÕÉ”­•ä€ ŒÄĞØìÍ•”•µµ…9ÁÔ¹™…¥±ÕÉ•-•ä¤°½È¹Õ±°İ¡•¸9AT¡…Ì¹½Ğ™…¥±•¸€¨¼(€€€ÍÕÍÁ•¹™Õ¸•µµ…9ÁÕ…¥±•‘-•ä ¤èMÑÉ¥¹œü€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹‘…Ñ„¹™¥ÉÍĞ ¥m,¹•µµ…9ÁÕ…¥±•‘tü¹Ñ…­•%˜ì¥Ğ¹¥Í9½Ñ	±…¹¬ ¤ô(€€€€¼¨¨MÑ½É•ÌÑ¡”9AT™…¥±ÕÉ”­•äì¹Õ±°±•…ÉÌ¥Ğ¸€¨¼(€€€ÍÕÍÁ•¹™Õ¸Í•Ñ•µµ…9ÁÕ…¥±•‘-•ä¡ØèMÑÉ¥¹œü¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€¥˜€¡Ø¹¥Í9Õ±±=É	±…¹¬ ¤¤¥Ğ¹É•µ½Ù”¡,¹•µµ…9ÁÕ…¥±•¤•±Í”¥Ñm,¹•µµ…9ÁÕ…¥±•‘t€ôØ(€€€ô(€€€€¼¨¨M…Ù•ÌÑ¡”¡…ÑÑ•É‰½àÍ•ÉÙ•ÈÍ•ÑÑ¥¹Ì…Ğ½¹”°¹½Éµ…±¥é•€¡‰±…¹¬™¥•±‘Ì¼‰…¬Ñ¼Ñ¡”‘•™…Õ±ÑÌ¤¸€¨¼(€€€ÍÕÍÁ•¹™Õ¸Í•Ñ¡…ÑÑ•É‰½à¡Øè¡…ÑÑ•É‰½áM•ÑÑ¥¹Ì¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€Ù…°¸€ô¡…ÑÑ•É‰½áM•ÑÑ¥¹Ì¹‘•½‘”¡Ø¹‰…Í•UÉ°°Ø¹ÍÁ••¡A…Ñ °Ø¹¡•…±Ñ¡A…Ñ °Ø¹Ù½¥•9…µ”¤(€€€€€€€¥Ñm,¹‰	…Í•UÉ±t€ô¸¹‰…Í•UÉ°(€€€€€€€¥Ñm,¹‰MÁ••¡A…Ñ¡t€ô¸¹ÍÁ••¡A…Ñ (€€€€€€€¥Ñm,¹‰!•…±Ñ¡A…Ñ¡t€ô¸¹¡•…±Ñ¡A…Ñ (€€€€€€€¥Ñm,¹‰Y½¥•t€ô¸¹Ù½¥•9…µ”(€€€ô(€€€ÍÕÍÁ•¹™Õ¸Í•Ñ•¹•™…Õ±ÑÌ¡Øè•¹•É…Ñ¥½¹=ÁÑ¥½¹Ì¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì¥Ñm,¹•¹•™…Õ±ÑÍt€ôØ¹±…µÁ• ¤¹•¹½‘” ¤ô((€€€€¼¨¨M•ÑÌ€¡½Èİ¥Ñ ¹Õ±°€¼…±°µ‘•™…Õ±ĞÙ…±Õ•Ì°±•…ÉÌ¤Ñ¡”Í…µÁ±¥¹œ½Ù•ÉÉ¥‘”™½È¡…ĞmÍ•ÍÍ¥½¹%‘t¸€¨¼(€€€ÍÕÍÁ•¹™Õ¸Í•Ñ¡…Ñ•¹=ÁÑ¥½¹Ì¡Í•ÍÍ¥½¹%è1½¹œ°Øè•¹•É…Ñ¥½¹=ÁÑ¥½¹Ìü¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€Ù…°´€ô•¹•É…Ñ¥½¹=ÁÑ¥½¹Ì¹‘•½‘•5…À¡¥Ñm,¹¡…Ñ•¹t¤¹Ñ½5ÕÑ…‰±•5…À ¤(€€€€€€€¥˜€¡Ø€ôô¹Õ±°ñğØ¹¥Í•™…Õ±Ğ¤´¹É•µ½Ù”¡Í•ÍÍ¥½¹%¤•±Í”µmÍ•ÍÍ¥½¹%‘t€ôØ¹±…µÁ• ¤(€€€€€€€¥Ñm,¹¡…Ñ•¹t€ô•¹•É…Ñ¥½¹=ÁÑ¥½¹Ì¹•¹½‘•5…À¡´¤(€€€ô((€€€ÍÕÍÁ•¹™Õ¸Í•Ñ¡½¥”¡Øè5½‘•±¡½¥”¤€ôÑà¹Í•ÑÑ¥¹ÍMÑ½É”¹•‘¥Ğì(€€€€€€€¥Ñm,¹¡½¥•t€ôØ¹•¹½‘” ¤(€€€€€€€¥˜€¡Ø¥Ì5½‘•±¡½¥”¹I•µ½Ñ”¤¥Ñm,¹µ½‘•±t€ôØ¹µ½‘•±%(€€€ô)ô(