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
import dev.lattice.edge.avatar.CompanionSounds
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.RoamTrail
import dev.lattice.edge.dream.DreamMode
import dev.lattice.edge.dream.DreamSettings
import dev.lattice.edge.engine.GemmaBackend
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.engine.SpeculativeMode
import dev.lattice.edge.mcp.McpServerConfig
import dev.lattice.edge.memory.ReactionContextMode
import dev.lattice.edge.model.ChatPreset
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
    /** HellScape: the infernal dark theme (charred cinder, ember, sulfur, jagged panels, burning edges). */
    HELLSCAPE,
    /** Cold Occult: cold blue-black console shell with ember only on active signals. */
    COLD_OCCULT,
    @Deprecated("Migrated to INSTRUMENT_DARK", ReplaceWith("INSTRUMENT_DARK"))
    OBSIDIAN,
    @Deprecated("Migrated to INSTRUMENT_LIGHT", ReplaceWith("INSTRUMENT_LIGHT"))
    PLAZA,
    @Deprecated("Migrated to INSTRUMENT_LIGHT", ReplaceWith("INSTRUMENT_LIGHT"))
    HORUS,
    @Deprecated("Migrated to INSTRUMENT_DARK", ReplaceWith("INSTRUMENT_DARK"))
    HORUS_DARK;

    fun canonical(): ThemeMode = when (this) {
        SYSTEM -> SYSTEM
        INSTRUMENT_DARK, OBSIDIAN, HORUS_DARK -> INSTRUMENT_DARK
        INSTRUMENT_LIGHT, PLAZA, HORUS -> INSTRUMENT_LIGHT
        AERO_2000 -> AERO_2000
        HELLSCAPE -> HELLSCAPE
        COLD_OCCULT -> COLD_OCCULT
    }

    companion object {
        fun fromStored(raw: String?): ThemeMode = when (raw) {
            "INSTRUMENT_DARK", "OBSIDIAN", "HORUS_DARK" -> INSTRUMENT_DARK
            "INSTRUMENT_LIGHT", "PLAZA", "HORUS" -> INSTRUMENT_LIGHT
            "AERO_2000" -> AERO_2000
            "HELLSCAPE" -> HELLSCAPE
            "COLD_OCCULT" -> COLD_OCCULT
            else -> SYSTEM
        }
    }
}

/** Seconds an engine may stay silent before the next one is tried, until the user changes it. */
const val DEFAULT_FALLBACK_WAIT_S = 20

/** Non-secret settings. Secrets live in [SecretStore]. */
data class AppSettings(
    val owuiBaseUrl: String = DEFAULT_OWUI_BASE_URL,
    /** Default OWUI model id used when Auto routes to OWUI. */
    val owuiModel: String = "",
    /**
     * Open WebUI paused: no route, probe or model list uses it, and errors never ask to connect it.
     * On by default while the home server is paused (Chi, 2026-12-17); turn off in Settings > Models.
     */
    val owuiPaused: Boolean = true,
    val routeMode: RouteMode = RouteMode.AUTO,
    val privateMode: Boolean = false,
    /**
     * Lets a system agent call the strike-back AppFunctions (docs/REVERSE_RED_TEAM.md).
     * Off by default: the calls throw until the user turns it on in Settings > Consent.
     */
    val appFunctionsEnabled: Boolean = false,
    val toolsEnabled: Boolean = true,
    /**
     * S2: the user's own SearXNG address for web_search (empty = web_search is not offered). https only.
     * The saved Cloudflare Access token goes with it only when it shares the Open WebUI address's domain.
     */
    val searxngUrl: String = "",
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
    val fallbackWaitSeconds: Int = DEFAULT_FALLBACK_WAIT_S,
    /** Measured first-token and load times per engine (#274, [dev.lattice.edge.router.FirstTokenTimes]); numbers only. */
    val ttftSamples: String = "",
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
    /** User-added MCP servers (Connections), as JSON; their secrets stay in SecretStore. */
    val mcpServers: List<McpServerConfig> = emptyList(),
    /** Debug stream: send the activity log to one MCP Write tool. Off by default. */
    val debugShareOn: Boolean = false,
    /** Server id chosen for the debug stream; "" = none. */
    val debugShareServerId: String = "",
    /** Server tool name chosen for the debug stream; "" = none. */
    val debugShareTool: String = "",
    /** Memory Store records (namespace `user` and `user.*`) go into chat turns; `local-only` ones are not sent to Open WebUI. */
    val memoryInChat: Boolean = true,
    /**
     * Val reads the visible text of the app in front when asked (#123). Off by default; needs the screen guard
     * (Accessibility). Cloud use is a separate per-app SCREEN rule, never this switch.
     */
    val screenContextEnabled: Boolean = false,
    /** HexCore may type into another app's form, after the user approves each form's plan (off until turned on). */
    val formFillAllowed: Boolean = false,
    /** Hex Pilot spike: HexCore may tap a named button in Settings, Clock or Messages after the user asks. Off by default. */
    val pilotAllowed: Boolean = false,
    /** User-edited deny list for screen text, one package or `prefix.*` per line; null = [dev.lattice.edge.screen.ScreenDenyList.DEFAULT]. */
    val screenDenyList: String? = null,
    /** "Tell the model about reactions" (emoji lexicon and the reaction on the last reply); applies while [memoryInChat] is on. */
    val reactionContext: ReactionContextMode = ReactionContextMode.DEFAULT,
    /** App-wide sampling defaults (#52); empty = each engine's own defaults. */
    val genDefaults: GenerationOptions = GenerationOptions(),
    /** Per-chat sampling overrides by session id; a set field wins over [genDefaults]. */
    val chatGenOptions: Map<Long, GenerationOptions> = emptyMap(),
    /** Built-in instruction preset switched on for a chat (the Decide pill), by session id; none = plain chat. */
    val chatPresets: Map<Long, ChatPreset> = emptyMap(),
    /** "<name> everywhere": the avatar overlay over other apps. Opt-in: off until the user turns it on in Status (and grants draw-over-apps). */
    val avatarOverlay: Boolean = false,
    /** "Roam on screen": the bubble wanders inside the safe area by itself. Off by default. */
    val avatarRoam: Boolean = false,
    /** Bounded roam trail as safe-box fractions; empty when Roam is off or forgotten. */
    val avatarRoamTrail: String = "",
    /** "Companion sounds": short earcons on pose changes, taps, and panel open. On by default (Chi 2026-12-18: Hex should be heard). */
    val companionSounds: Boolean = CompanionSounds.DEFAULT_ENABLED,
    /** Hex Lab: one saved style per theme (edge shape, glow, Hex colours and motion); absent = theme default. */
    val hexStyles: Map<ThemeMode, HexStyle> = emptyMap(),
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
    /**
     * The Hub listens while it is on screen and sends what is said to the main chat (Chi 2026-12-13). Nothing
     * listens until the mic permission is granted from the Hub; this is the Hub's Mute switch after that.
     */
    val hubListen: Boolean = true,
    /** Read each reply aloud, sentence by sentence as it is written (#112, #126). Off by default everywhere (D1). */
    val ttsAutoSpeak: Boolean = false,
    /** Voice provider; a remote one (Chatterbox) falls back to the neural voice, then SYSTEM, in private mode, offline or for an on-device-only reply (D3). */
    val ttsProvider: TtsProvider = TtsProvider.SYSTEM,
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
        val searxngUrl = stringPreferencesKey("searxng_url")
        val model = stringPreferencesKey("owui_model")
        val owuiPaused = booleanPreferencesKey("owui_paused")
        val mode = stringPreferencesKey("route_mode")
        val private = booleanPreferencesKey("private_mode")
        val appFunctions = booleanPreferencesKey("app_functions_enabled")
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
        val ttftSamples = stringPreferencesKey("ttft_samples")
        val pilot = booleanPreferencesKey("pilot_allowed")
        val session = longPreferencesKey("current_session")
        val systemPrompt = stringPreferencesKey("system_prompt")
        val identityLine = stringPreferencesKey("identity_line")
        val agentsMd = stringPreferencesKey("agents_md")
        val sendPhoneTools = booleanPreferencesKey("send_phone_tools_to_owui")
        val memoryInChat = booleanPreferencesKey("memory_in_chat")
        val screenContext = booleanPreferencesKey("screen_context_enabled")
        val formFill = booleanPreferencesKey("form_fill_allowed")
        val screenDeny = stringPreferencesKey("screen_context_deny_list")
        val reactionContext = stringPreferencesKey("reaction_context")
        /** Emoji key -> times Chi skipped the first-use sheet (JSON object). Not in the Memory Store. */
        val reactionAsks = stringPreferencesKey("reaction_asks")
        val reactionDefaultsSeeded = booleanPreferencesKey("reaction_defaults_seeded")
        val dreamCutoff = longPreferencesKey("dream_cutoff_message_id")
        val dreamSettings = stringPreferencesKey("dream_settings")
        val genDefaults = stringPreferencesKey("gen_options_default")
        val chatGen = stringPreferencesKey("gen_options_per_chat")
        val chatPreset = stringPreferencesKey("chat_preset_per_chat")
        val avatarOverlay = booleanPreferencesKey("avatar_overlay")
        val avatarRoam = booleanPreferencesKey("avatar_roam")
        val avatarRoamTrail = stringPreferencesKey("avatar_roam_trail")
        val companionSounds = booleanPreferencesKey("companion_sounds")
        val hexStyles = stringPreferencesKey("hex_styles")
        val avatarEdge = stringPreferencesKey("avatar_edge")
        val avatarY = floatPreferencesKey("avatar_y")
        val avatarMode = stringPreferencesKey("avatar_mode")
        val companionName = stringPreferencesKey("companion_name")
        val avatarSize = intPreferencesKey("avatar_size_dp")
        val hubListen = booleanPreferencesKey("hub_listen")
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
        val mcpServers = stringPreferencesKey("mcp_servers")
        val debugShareOn = booleanPreferencesKey("debug_share_on")
        val debugShareServer = stringPreferencesKey("debug_share_server_id")
        val debugShareTool = stringPreferencesKey("debug_share_tool")
    }

    val flow: Flow<AppSettings> = ctx.settingsStore.data.map { it.toSettings() }

    suspend fun snapshot(): AppSettings = flow.first()

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        val resolvedAvatarMode = AvatarMode.fromStored(this[K.avatarMode])
        val tts = TtsPrefs.decode(this[K.ttsAutoSpeak], this[K.ttsProvider], this[K.ttsRate], this[K.ttsVoice], this[K.ttsEngine])
        val cb = ChatterboxSettings.decode(this[K.cbBaseUrl], this[K.cbSpeechPath], this[K.cbHealthPath], this[K.cbVoice])
        val roamOn = this[K.avatarRoam] ?: d.avatarRoam
        return AppSettings(
            owuiBaseUrl = this[K.baseUrl] ?: d.owuiBaseUrl,
            searxngUrl = this[K.searxngUrl] ?: d.searxngUrl,
            owuiModel = this[K.model] ?: d.owuiModel,
            owuiPaused = this[K.owuiPaused] ?: d.owuiPaused,
            routeMode = this[K.mode]?.let { runCatching { RouteMode.valueOf(it) }.getOrNull() } ?: d.routeMode,
            privateMode = this[K.private] ?: d.privateMode,
            appFunctionsEnabled = this[K.appFunctions] ?: d.appFunctionsEnabled,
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
            fallbackWaitSeconds = this[K.fbWait] ?: d.fallbackWaitSeconds,
            ttftSamples = this[K.ttftSamples] ?: d.ttftSamples,
            currentSessionId = this[K.session] ?: d.currentSessionId,
            systemPrompt = this[K.systemPrompt] ?: d.systemPrompt,
            identityLine = this[K.identityLine] ?: d.identityLine,
            agentsMd = this[K.agentsMd] ?: d.agentsMd,
            sendPhoneToolsToOwui = this[K.sendPhoneTools] ?: d.sendPhoneToolsToOwui,
            mcpServers = decodeMcpServers(this[K.mcpServers]),
            debugShareOn = this[K.debugShareOn] ?: d.debugShareOn,
            debugShareServerId = this[K.debugShareServer] ?: d.debugShareServerId,
            debugShareTool = this[K.debugShareTool] ?: d.debugShareTool,
            memoryInChat = this[K.memoryInChat] ?: d.memoryInChat,
            screenContextEnabled = this[K.screenContext] ?: d.screenContextEnabled,
            formFillAllowed = this[K.formFill] ?: d.formFillAllowed,
            pilotAllowed = this[K.pilot] ?: d.pilotAllowed,
            screenDenyList = this[K.screenDeny],
            reactionContext = ReactionContextMode.fromStored(this[K.reactionContext]),
            genDefaults = GenerationOptions.decode(this[K.genDefaults]),
            chatGenOptions = GenerationOptions.decodeMap(this[K.chatGen]),
            chatPresets = ChatPreset.decodeMap(this[K.chatPreset]),
            avatarOverlay = this[K.avatarOverlay] ?: d.avatarOverlay,
            avatarRoam = roamOn,
            avatarRoamTrail = if (roamOn) RoamTrail.decode(this[K.avatarRoamTrail]).encode() else "",
            companionSounds = this[K.companionSounds] ?: d.companionSounds,
            hexStyles = HexStyle.decodeMap(this[K.hexStyles]),
            avatarEdge = if (this[K.avatarEdge] == "LEFT") "LEFT" else "RIGHT",
            avatarY = this[K.avatarY]?.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: d.avatarY,
            avatarMode = resolvedAvatarMode,
            companionName = CompanionName.resolve(this[K.companionName], isHexCore = resolvedAvatarMode == AvatarMode.HEXCORE),
            avatarSizeDp = EdgeDock.bubbleDp(this[K.avatarSize]),
            hubListen = this[K.hubListen] ?: d.hubListen,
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
    suspend fun setSearxngUrl(v: String) = ctx.settingsStore.edit { it[K.searxngUrl] = v.trim() }
    suspend fun setOwuiModel(v: String) = ctx.settingsStore.edit { it[K.model] = v }
    suspend fun setOwuiPaused(v: Boolean) = ctx.settingsStore.edit { it[K.owuiPaused] = v }
    suspend fun setRouteMode(v: RouteMode) = ctx.settingsStore.edit { it[K.mode] = v.name }
    suspend fun setPrivate(v: Boolean) = ctx.settingsStore.edit { it[K.private] = v }
    suspend fun setAppFunctionsEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.appFunctions] = v }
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
    suspend fun setTtftSamples(v: String) = ctx.settingsStore.edit { it[K.ttftSamples] = v.take(2_000) }
    suspend fun setFallbackWaitSeconds(v: Int) = ctx.settingsStore.edit { it[K.fbWait] = v.coerceIn(1, 600) }
    suspend fun setCurrentSession(id: Long) = ctx.settingsStore.edit { it[K.session] = id }
    suspend fun setSystemPrompt(v: String) = ctx.settingsStore.edit { it[K.systemPrompt] = v }
    suspend fun setIdentityLine(v: String) = ctx.settingsStore.edit { it[K.identityLine] = v }
    suspend fun setAgentsMd(v: String) = ctx.settingsStore.edit { it[K.agentsMd] = v }
    suspend fun setSendPhoneToolsToOwui(v: Boolean) = ctx.settingsStore.edit { it[K.sendPhoneTools] = v }
    /** Connections: [v] replaces the saved MCP server list. Secrets never go in here. */
    suspend fun setMcpServers(v: List<McpServerConfig>) = ctx.settingsStore.edit { it[K.mcpServers] = Json.encodeToString(v) }

    private fun decodeMcpServers(raw: String?): List<McpServerConfig> =
        McpServerConfig.decodeList(raw)

    /** Debug stream switch, target server id and server tool name (empty strings clear the pick). */
    suspend fun setDebugShare(on: Boolean, serverId: String, tool: String) = ctx.settingsStore.edit {
        it[K.debugShareOn] = on
        it[K.debugShareServer] = serverId
        it[K.debugShareTool] = tool
    }
    suspend fun setMemoryInChat(v: Boolean) = ctx.settingsStore.edit { it[K.memoryInChat] = v }
    suspend fun setScreenContextEnabled(v: Boolean) = ctx.settingsStore.edit { it[K.screenContext] = v }
    suspend fun setPilotAllowed(v: Boolean) = ctx.settingsStore.edit { it[K.pilot] = v }
    suspend fun setFormFillAllowed(v: Boolean) = ctx.settingsStore.edit { it[K.formFill] = v }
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
    suspend fun reactionDefaultsSeeded(): Boolean = ctx.settingsStore.data.first()[K.reactionDefaultsSeeded] == true
    suspend fun setReactionDefaultsSeeded(v: Boolean = true) = ctx.settingsStore.edit { it[K.reactionDefaultsSeeded] = v }

    /**
     * The dream cutoff watermark (Chi's decision 1: history from before v7 is never dreamed on). Every
     * message whose id is at or below it is pre-v7 and left out of a dream (DreamGatherInput.cutoffMessageId).
     * MIGRATION_6_7 had already run on phones when this was added, so the app writes it once, at the
     * first start after the upgrade, from [maxMessageId] at that moment. It is never moved after that.
     * Conservative: rows written between the migration and that first start count as history too.
     * Null until written.
     */
    suspend fun dreamCutoffMessageId(): Long? = ctx.settingsStore.data.first()[K.dreamCutoff]

    /** Writes the watermark from [maxMessageId] when it is absent and returns the stored value. */
    suspend fun ensureDreamCutoff(maxMessageId: suspend () -> Long): Long {
        var out = 0L
        ctx.settingsStore.edit {
            out = it[K.dreamCutoff] ?: maxMessageId().coerceAtLeast(0L).also { v -> it[K.dreamCutoff] = v }
        }
        return out
    }

    /** Settings > Learning (dreaming), decoded with defaults; a bad stored value reads as the defaults. */
    val dreamFlow: Flow<DreamSettings> = ctx.settingsStore.data.map { DreamSettings.decode(it[K.dreamSettings]) }

    suspend fun dreamSettings(): DreamSettings = dreamFlow.first()

    /**
     * Stores [v] clamped. Switching Dreaming to NIGHTLY starts the missed-run counter at [now]; leaving
     * NIGHTLY clears it.
     */
    suspend fun setDreamSettings(v: DreamSettings, now: Long = System.currentTimeMillis()) = ctx.settingsStore.edit {
        val old = DreamSettings.decode(it[K.dreamSettings])
        val since = when {
            v.mode != DreamMode.NIGHTLY -> 0L
            old.mode != DreamMode.NIGHTLY || old.nightlySince <= 0L -> now
            else -> old.nightlySince
        }
        it[K.dreamSettings] = v.copy(nightlySince = since).encode()
    }

    /** Removes the watermark. Tests only: the app never moves it once written. */
    internal suspend fun clearDreamCutoffForTest() = ctx.settingsStore.edit { it.remove(K.dreamCutoff) }

    private fun decodeAsks(raw: String?): Map<String, Int> =
        raw?.let { runCatching { Json.decodeFromString<Map<String, Int>>(it) }.getOrNull() }.orEmpty()

    suspend fun setAvatarOverlay(v: Boolean) = ctx.settingsStore.edit { it[K.avatarOverlay] = v }
    /** "Roam on screen": the roaming clock follows this switch while the bubble is shown. Turning it off clears the trail. */
    suspend fun setAvatarRoam(v: Boolean) = ctx.settingsStore.edit {
        it[K.avatarRoam] = v
        if (!v) it.remove(K.avatarRoamTrail)
    }

    /** Stores a bounded trail; malformed or out-of-range points are dropped and clamped. */
    suspend fun setAvatarRoamTrail(raw: String) = ctx.settingsStore.edit {
        val canonical = RoamTrail.decode(raw).encode()
        if (canonical.isEmpty()) it.remove(K.avatarRoamTrail) else it[K.avatarRoamTrail] = canonical
    }

    /** The "Forget trail" control. */
    suspend fun clearAvatarRoamTrail() = ctx.settingsStore.edit { it.remove(K.avatarRoamTrail) }
    /** "Companion sounds": short earcons for the companion overlay and the Hub's Hex. On by default. */
    suspend fun setCompanionSounds(v: Boolean) = ctx.settingsStore.edit { it[K.companionSounds] = v }
    /** Hex Lab's Save and Reset: a default style removes the theme's entry, so the theme draws as before. */
    suspend fun setHexStyle(theme: ThemeMode, style: HexStyle) = ctx.settingsStore.edit {
        val map = HexStyle.decodeMap(it[K.hexStyles]).toMutableMap()
        val clean = style.clamped()
        if (clean.isDefault) map.remove(theme.canonical()) else map[theme.canonical()] = clean
        val raw = HexStyle.encodeMap(map)
        if (raw.isEmpty()) it.remove(K.hexStyles) else it[K.hexStyles] = raw
    }
    suspend fun setHubListen(v: Boolean) = ctx.settingsStore.edit { it[K.hubListen] = v }
    suspend fun setAvatarDock(edge: String, y: Float) = ctx.settingsStore.edit {
        it[K.avatarEdge] = if (edge == "LEFT") "LEFT" else "RIGHT"
        it[K.avatarY] = if (y.isNaN()) 0.38f else y.coerceIn(0f, 1f)
    }
    suspend fun setAvatarMode(v: AvatarMode) = ctx.settingsStore.edit { it[K.avatarMode] = v.name }
    /** Stores the normalized name; blank or mode default clears the key so the active mode default applies. */
    suspend fun setCompanionName(v: String) = ctx.settingsStore.edit {
        val isHexCore = AvatarMode.fromStored(it[K.avatarMode]) == AvatarMode.HEXCORE
        val defaultName = CompanionName.defaultFor(isHexCore)
        if (v.isBlank()) {
            it.remove(K.companionName)
        } else {
            val name = CompanionName.normalize(v)
            if (name == defaultName) it.remove(K.companionName) else it[K.companionName] = name
        }
    }
    suspend fun setAvatarSizeDp(v: Int) = ctx.settingsStore.edit { it[K.avatarSize] = EdgeDock.bubbleDp(v) }
    suspend fun setTtsAutoSpeak(v: Boolean) = ctx.settingsStore.edit { it[K.ttsAutoSpeak] = v }
    suspend fun setTtsProvider(v: TtsProvider) = ctx.settingsStore.edit { it[K.ttsProvider] = v.name }
    suspend fun setTtsRate(v: Float) = ctx.settingsStore.edit { it[K.ttsRate] = TtsPrefs.clampRate(v) }
    suspend fun setTtsVoice(v: String) = ctx.settingsStore.edit { it[K.ttsVoice] = v.trim() }
    /**
     * A voice belongs to one engine, so changing the engine goes back to its default voice. The voice
     * is kept when the engine does not really change, for example "System default" picked while the
     * saved package is the system default engine ([systemDefault], "" when unknown).
     */
    suspend fun setTtsEngine(v: String, systemDefault: String = "") = ctx.settingsStore.edit {
        val pkg = v.trim()
        if (!TtsEngineChoice.sameEngine(pkg, it[K.ttsEngine], systemDefault)) it.remove(K.ttsVoice)
        it[K.ttsEngine] = pkg
    }

    /** Gemma's NPU failure key (#146; see GemmaNpu.failureKey), or null when NPU has not failed. */
    suspend fun gemmaNpuFailedKey(): String? = ctx.settingsStore.data.first()[K.gemmaNpuFailed]?.takeIf { it.isNotBlank() }
    /** Stores the NPU failure key; null clears it. */
    suspend fun setGemmaNpuFailedKey(v: String?) = ctx.settingsStore.edit {
        if (v.isNullOrBlank()) it.remove(K.gemmaNpuFailed) else it[K.gemmaNpuFailed] = v
    }
    /** Saves the Chatterbox server settings at once, normalized (blank fields go back to the defaults). */
    suspend fun setChatterbox(v: ChatterboxSettings) = ctx.settingsStore.edit {
        val n = ChatterboxSettings.decode(v.baseUrl, v.speechPath, v.healthPath, v.voiceName)
        it[K.cbBaseUrl] = n.baseUrl
        it[K.cbSpeechPath] = n.speechPath
        it[K.cbHealthPath] = n.healthPath
        it[K.cbVoice] = n.voiceName
    }
    suspend fun setGenDefaults(v: GenerationOptions) = ctx.settingsStore.edit { it[K.genDefaults] = v.clamped().encode() }

    /** Sets (or with null / all-default values, clears) the sampling override for chat [sessionId]. */
    suspend fun setChatGenOptions(sessionId: Long, v: GenerationOptions?) = ctx.settingsStore.edit {
        val m = GenerationOptions.decodeMap(it[K.chatGen]).toMutableMap()
        if (v == null || v.isDefault) m.remove(sessionId) else m[sessionId] = v.clamped()
        it[K.chatGen] = GenerationOptions.encodeMap(m)
    }

    /** Switches [preset] on for chat [sessionId], or off with null. */
    suspend fun setChatPreset(sessionId: Long, preset: ChatPreset?) = ctx.settingsStore.edit {
        val m = ChatPreset.decodeMap(it[K.chatPreset]).toMutableMap()
        if (preset == null) m.remove(sessionId) else m[sessionId] = preset
        if (m.isEmpty()) it.remove(K.chatPreset) else it[K.chatPreset] = ChatPreset.encodeMap(m)
    }

    suspend fun setChoice(v: ModelChoice) = ctx.settingsStore.edit {
        it[K.choice] = v.encode()
        if (v is ModelChoice.Remote) it[K.model] = v.modelId
    }
}
