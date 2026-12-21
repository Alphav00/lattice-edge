package dev.lattice.edge.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.chat.StreamingReply
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.HexGlow
import dev.lattice.edge.data.HexStyle
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.data.SessionSummary
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.NanoStatus
import dev.lattice.edge.ime.ImeState
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.ime.views.DrawerActions
import dev.lattice.edge.ime.views.KeyboardActions
import dev.lattice.edge.ime.views.KeyboardRoot
import dev.lattice.edge.mcp.McpAuth
import dev.lattice.edge.mcp.McpRegistry
import dev.lattice.edge.mcp.McpServerConfig
import dev.lattice.edge.mcp.McpStatus
import dev.lattice.edge.mcp.QualifiedMcpTool
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.overlay.AvatarBubble
import dev.lattice.edge.overlay.AvatarPanel
import dev.lattice.edge.overlay.PanelState
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.tts.NeuralStatus
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.ui.components.LocalSectionsOpen
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import dev.lattice.edge.voice.HubListener
import dev.lattice.edge.voice.HubVoice
import org.junit.Rule
import org.junit.Test

/** Screenshots of every screen, Instrument dark and Instrument light, at 412x915 dp (rendered at 3x). */
class ScreenShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 1236, screenHeight = 2745, density = Density.XXHIGH, xdpi = 480, ydpi = 480),
        maxPercentDifference = 0.1,
    )

    private fun both(name: String, content: @Composable () -> Unit) {
        for ((suffix, mode) in listOf("dark" to ThemeMode.INSTRUMENT_DARK, "light" to ThemeMode.INSTRUMENT_LIGHT)) {
            paparazzi.snapshot("${name}_$suffix") { CompositionLocalProvider(NO_LAUNCHER) { LatticeEdgeTheme(mode) { content() } } }
        }
    }

    /** Static HellScape render: LocalInspectionMode keeps the background tesseract still, as under reduced motion. */
    private fun hellscape(name: String, content: @Composable () -> Unit) {
        paparazzi.snapshot("${name}_hellscape") {
            CompositionLocalProvider(LocalInspectionMode provides true, NO_LAUNCHER) {
                LatticeEdgeTheme(ThemeMode.HELLSCAPE) { content() }
            }
        }
    }

    /** Static Cold Occult render: LocalInspectionMode keeps animations still, as under reduced motion. */
    private fun coldOccult(name: String, content: @Composable () -> Unit) {
        paparazzi.snapshot("${name}_cold_occult") {
            CompositionLocalProvider(LocalInspectionMode provides true, NO_LAUNCHER) {
                LatticeEdgeTheme(ThemeMode.COLD_OCCULT) { content() }
            }
        }
    }

    private fun imeKeyboard(tone: Tone, structuredJson: Boolean, privateMode: Boolean = false): @Composable () -> Unit = {
        val state = ImeState().apply {
            sensitive = false
            drawerOpen = false
            this.tone = tone
            this.structuredJson = structuredJson
            this.privateMode = privateMode
        }
        val actions = object : KeyboardActions {
            override fun onSwitchIme() {}
            override val showSwitchKey: Boolean = false
            override fun onRefine(a: RefineAction) {}
            override fun drawer(): DrawerActions = error("Snapshot preview only")
        }
        KeyboardRoot(state, actions)
    }

    /** Past the end of any tab: the scroll stops at the end, so the last cards of the tab show. */
    private val scrollToEnd = 1_000_000

    private val sessionList = listOf(
        SessionSummary(3, "Pasta night timers", 1_764_500_000_000, 8),
        SessionSummary(2, "Cloudflare Access service tokens", 1_764_400_000_000, 14),
        SessionSummary(1, "First chat", 1_764_000_000_000, 52),
    )
    private val sessionsUi = ChatSessionsUi(SessionEntity(3, "Pasta night timers"), sessionList, FallbackUi())

    @Composable
    private fun chat(
        messages: List<MessageEntity>, streaming: StreamingReply? = null, private: Boolean = false, mode: RouteMode = RouteMode.AUTO,
        choice: ModelChoice = ModelChoice.Auto, sessions: ChatSessionsUi = sessionsUi, overlay: ChatOverlay = ChatOverlay.NONE, copied: Boolean = false,
        gen: ChatGenUi? = null, edits: Boolean = false,
    ) = AppFrame(TAB_CHAT, {}) {
        ChatContent(
            messages, streaming, mode, private, choice, {}, {}, {}, {}, sessions, ChatSessionActions(),
            initialOverlay = overlay, initialCopied = copied, gen = gen,
            onRegenerate = if (edits) ({ _ -> }) else null,
            onEditMessage = if (edits) ({ _, _ -> }) else null,
            onDeleteMessage = if (edits) ({ _ -> }) else null,
        )
    }

    /** UI.2: each row's More key (Regenerate on the newest reply only, Edit on the user's messages, Delete on all). */
    @Test fun chatRowActions() = both("chat_row_actions") {
        chat(
            listOf(
                MessageEntity(1, Role.USER.name, "Set a 10 minute timer for the pasta"),
                MessageEntity(2, Role.ASSISTANT.name, "Timer set for 10 minutes. I'll ping you when the water should come off.", engine = "GEMMA"),
                MessageEntity(3, Role.USER.name, "What's 18% of 64?"),
                MessageEntity(4, Role.ASSISTANT.name, "11.52", engine = "GEMMA", routeReason = "on-device; memory: 2; summarised: 12"),
            ),
            edits = true,
        )
    }

    @Test fun chatSessions() = both("chat_sessions") { chat(emptyList(), overlay = ChatOverlay.SESSIONS) }

    /** The Chat settings sheet for a chat with its own fallback rule and thinking turned off. */
    @Test fun chatFallbackOverride() = both("chat_fallback_override") {
        chat(
            emptyList(), overlay = ChatOverlay.DECK,
            sessions = sessionsUi.copy(current = SessionEntity(3, "Pasta night timers", fallbackEnabled = false, pin = "GEMMA", waitSeconds = 20)),
            gen = ChatGenUi(chat = GenerationOptions(thinking = false), defaults = GenerationOptions(), onSave = {}),
        )
    }

    /** The Chat settings sheet for a chat that follows the app defaults. */
    @Test fun chatSettingsSheet() = both("chat_settings_sheet") {
        chat(emptyList(), overlay = ChatOverlay.DECK, gen = ChatGenUi(chat = null, defaults = GenerationOptions(), onSave = {}))
    }

    @Test fun chatCopied() = both("chat_copied") {
        chat(
            listOf(
                MessageEntity(1, Role.USER.name, "Give me the curl for the health check"),
                MessageEntity(2, Role.ASSISTANT.name, "curl -H \"CF-Access-Client-Id: ...\" https://webui.example/api/models", engine = "GEMMA"),
            ),
            copied = true,
        )
    }

    @Test fun settingsFallback() = both("settings_fallback") {
        AppFrame(TAB_SETTINGS, {}) {
            CompositionLocalProvider(LocalSectionsOpen provides true) {
                SettingsContent(
                    SettingsUi(
                        settings = AppSettings(fallbackEnabled = true, fallbackPin = EngineId.NANO, fallbackWaitSeconds = 30), modelFileMb = 2600, gemmaState = "Ready on GPU", nano = NanoStatus.Available,
                        litertlmFile = "gemma-4-E2B-it.litertlm", litertlmFiles = listOf("gemma-4-E2B-it.litertlm", "qwen3-0.6b.litertlm"),
                    ),
                    // The Fallback card is near the end of the Models tab; a value past the end stops at the end.
                    SettingsActions(), scroll = ScrollState(scrollToEnd), initialTab = SettingsTab.MODELS,
                )
            }
        }
    }

    private val portalTools: List<QualifiedMcpTool> = buildList {
        add(showToolFixture("searxng__search", "Search the web.", """{"query":"<string>"}""", read = true))
        add(showToolFixture("fetch__fetch", "Fetch a page as text.", """{"url":"<string>"}""", read = true))
        for (i in 1..20) add(showToolFixture("site__page_$i", "Read page $i from the site.", "{}", read = true))
        add(showToolFixture("transfer__upload", "Upload a file to the portal.", """{"name":"<string>"}""", read = false))
    }

    private val portalState = McpRegistry.ServerState(
        config = McpServerConfig(
            "portal", "Lattice portal", "https://lattice.pathofphi.com/mcp",
            auth = McpAuth.CfAccess("mcp_portal_cf_id", "mcp_portal_cf_secret"), readOn = true, writeOn = false,
        ),
        status = McpStatus.CONNECTED, tools = portalTools, slug = "lattice_portal",
    )

    private val unreachableState = McpRegistry.ServerState(
        config = McpServerConfig("mine", "My server", "https://mcp.example.com/mcp", readOn = true, writeOn = false),
        status = McpStatus.UNREACHABLE, message = "timeout", slug = "my_server",
    )

    /** §5 mockup: the Connections list with one connected server and one that cannot be reached. */
    @Test fun connectionsList() = both("connections_list") {
        AppFrame(TAB_SETTINGS, {}) {
            ConnectionsContent(ConnectionsUi(servers = listOf(portalState, unreachableState)), ConnectionsActions())
        }
    }

    /** §5 mockup: Add server with Cloudflare sign-in, secret fields masked, test passed. */
    @Test fun connectionsAddServer() = both("connections_add_server") {
        AppFrame(TAB_SETTINGS, {}) {
            AddServerContent(
                AddServerUi(
                    name = "My server", url = "https://portal.example.com/mcp", authMode = AuthMode.CLOUDFLARE,
                    clientId = "demo-client-id", clientSecret = "demo-client-secret",
                    status = TestStatus.Done(true, "Connected · 23 tools"),
                ),
                AddServerActions(),
            )
        }
    }

    /** §5 mockup: Show tools, READ and WRITE (asks you first). */
    @Test fun connectionsShowTools() = both("connections_show_tools") {
        AppFrame(TAB_SETTINGS, {}) {
            ShowToolsContent(ShowToolsUi.of(portalState.copy(tools = portalTools.take(2) + portalTools.last())), ShowToolsActions())
        }
    }

    /** §5 mockup: the MCP write-tool confirmation (ConfirmationBroker request with a heading). */
    @Test fun writeConfirmation() = both("write_confirmation") {
        val cs = MaterialTheme.colorScheme
        Box(Modifier.fillMaxSize().background(cs.surface).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxSize().border(1.dp, cs.outlineVariant, RectangleShape)
                    .background(cs.surfaceContainerHigh).padding(24.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text("Run a write tool?", style = MaterialTheme.typography.headlineSmall, color = cs.onSurface)
                WriteToolConfirmContent(
                    targetLabel = "Lattice portal → transfer__upload",
                    argumentsText = """{"name":"notes.md"}""",
                    summary = "Run transfer__upload on Lattice portal",
                    modifier = Modifier.padding(top = 16.dp),
                )
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Bottom) {
                    TextButton(onClick = {}) { Text("Cancel") }
                    TextButton(onClick = {}) { Text("Run once") }
                }
            }
        }
    }

    @Test fun chatEmpty() = both("chat_empty") { chat(emptyList()) }

    @Test fun chatEmptyPrivate() = both("chat_empty_private") { chat(emptyList(), private = true, mode = RouteMode.LOCAL) }

    @Test fun chatConversation() = both("chat_conversation") {
        chat(
            listOf(
                MessageEntity(1, Role.USER.name, "Set a 10 minute timer for the pasta"),
                MessageEntity(2, Role.ASSISTANT.name, "Timer set for 10 minutes. I'll ping you when the water should come off.", engine = "GEMMA"),
                MessageEntity(3, Role.USER.name, "Summarize the Cloudflare Access docs on service tokens"),
                MessageEntity(4, Role.ASSISTANT.name, "Send two headers, CF-Access-Client-Id and CF-Access-Client-Secret.", engine = "GEMMA"),
                MessageEntity(5, Role.USER.name, "What's 18% of 64?"),
                MessageEntity(6, Role.ASSISTANT.name, "11.52", engine = "GEMMA", fallbackFrom = "NANO", routeReason = "short plain chat: on-device; switched: Gemini Nano failed: no reply within 20 s"),
                MessageEntity(7, Role.USER.name, "Read my notes back"),
                MessageEntity(8, Role.ASSISTANT.name, "No engine could answer: Gemma model file missing and the no other model is ready.", isError = true),
            ),
            streaming = StreamingReply(text = "Your notes: locker 214,", engine = EngineId.NANO),
            choice = ModelChoice.Auto,
        )
    }

    @Test fun chatStreaming() = both("chat_streaming") {
        chat(
            listOf(
                MessageEntity(1, Role.USER.name, "Read my notes back"),
                MessageEntity(2, Role.ASSISTANT.name, "No engine could answer: the Gemma model file is missing and the no other model is ready.", isError = true),
                MessageEntity(3, Role.USER.name, "Try again, short version"),
            ),
            streaming = StreamingReply(text = "Your notes: locker 214,", engine = EngineId.NANO),
            private = true, mode = RouteMode.LOCAL,
        )
    }

    /** First run: Settings opens on the Privacy tab (private mode, memory, screen text and tools). */
    @Test fun settingsFirstRun() = both("settings_first_run") {
        AppFrame(TAB_SETTINGS, {}) { SettingsContent(SettingsUi(nano = NanoStatus.Downloadable), SettingsActions()) }
    }

    @Test fun settingsDownloading() = both("settings_downloading") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(
                    settings = AppSettings(modelUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it/resolve/main/gemma-4-E2B-it.litertlm"),
                    download = DownloadUi(true, 0.62f, "Downloading 1612 MB of 2600 MB (62%)"),
                    nano = NanoStatus.Downloading,
                ),
                SettingsActions(), initialTab = SettingsTab.MODELS,
            )
        }
    }

    @Test fun settingsReady() = both("settings_ready") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(modelFileMb = 2600, gemmaState = "Ready on GPU", importStatus = "Imported 2600 MB", nano = NanoStatus.Available),
                SettingsActions(), initialTab = SettingsTab.MODELS,
            )
        }
    }

    @Test fun settingsImportFailed() = both("settings_import_failed") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(importStatus = "Import failed: not a .litertlm file", download = DownloadUi(false, null, "Download failed: HTTP 403", failed = true), nano = NanoStatus.Unsupported),
                SettingsActions(), initialTab = SettingsTab.MODELS,
            )
        }
    }

    @Test fun settingsConnection() = both("settings_connection") {
        AppFrame(TAB_SETTINGS, {}) {
            CompositionLocalProvider(LocalSectionsOpen provides true) {
                SettingsContent(
                    SettingsUi(
                        savedSecrets = setOf(SecretKey.CF_CLIENT_ID, SecretKey.CF_CLIENT_SECRET),
                        testResult = "Saved", modelFileMb = 2600, gemmaState = "Ready on GPU", nano = NanoStatus.Available,
                    ),
                    SettingsActions(),
                    // The Home server card follows the Gemma and Nano cards on the Models tab.
                    scroll = ScrollState(1650), initialTab = SettingsTab.MODELS,
                )
            }
        }
    }

    @Test fun statusChecking() = both("status_checking") {
        AppFrame(TAB_STATUS, {}) { StatusContent(false, emptyMap(), "Not loaded", true, null, {}, {}) }
    }

    @Test fun statusLive() = both("status_live") {
        AppFrame(TAB_STATUS, {}) {
            StatusContent(
                running = true, engines = mapOf(EngineId.NANO to false, EngineId.GEMMA to true),
                gemmaState = "Ready on GPU", online = true,
                decision = RouteDecision(listOf(EngineId.GEMMA, EngineId.NANO), "tools needed: LiteRT-LM", needsTools = true, atMillis = 0),
                onService = {}, onRefresh = {}, needs = sampleNeeds, phone = samplePhone,
                litertlmFile = "gemma-4-E2B-it.litertlm",
            )
        }
    }

    /** Status with nothing to fix: the calm Needs you line, This phone and every model ready. */
    @Test fun statusAllGood() = both("status_all_good") {
        AppFrame(TAB_STATUS, {}) {
            StatusContent(
                running = true, engines = mapOf(EngineId.NANO to true, EngineId.GEMMA to true, EngineId.GGUF to true),
                gemmaState = "Ready on GPU", online = true, decision = null, onService = {}, onRefresh = {},
                phone = samplePhone, litertlmFile = "gemma-4-E2B-it.litertlm",
            )
        }
    }

    /** #125: the Voice card with the neural voice chosen, after its model failed to load (system voice speaks). */
    @Test fun settingsNeuralFailed() = both("settings_neural_failed") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(
                    settings = AppSettings(ttsProvider = TtsProvider.NEURAL),
                    modelFileMb = 2600, gemmaState = "Ready on GPU", nano = NanoStatus.Available,
                    ttsProviders = setOf(TtsProvider.SYSTEM),
                    neuralStatus = NeuralStatus.Failed("load failed: UnsatisfiedLinkError"),
                ),
                SettingsActions(), initialTab = SettingsTab.VOICE,
            )
        }
    }

    /** The System tab: assistant row (already default), limits readout, prompt alignment, theme and battery. */
    @Test fun settingsSystem() = both("settings_system") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(settings = AppSettings(fallbackWaitSeconds = 30), nano = NanoStatus.Available, assistantHeld = true),
                SettingsActions(), initialTab = SettingsTab.SYSTEM,
            )
        }
    }

    /** §5 mockup: the Assistant row, not yet the default, with Make default. */
    @Test fun settingsAssistant() = both("settings_assistant") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(settings = AppSettings(fallbackWaitSeconds = 30), nano = NanoStatus.Available, assistantHeld = false),
                SettingsActions(), initialTab = SettingsTab.SYSTEM,
            )
        }
    }

    /** #108: a renamed companion and a non-default bubble size, in Settings > Voice (card open). */
    @Test fun settingsCompanionNamed() = both("settings_companion_named") {
        AppFrame(TAB_SETTINGS, {}) {
            CompositionLocalProvider(LocalSectionsOpen provides true) {
                Column(Modifier.padding(InstrumentSpacing.lg)) {
                    CompanionCard(
                        AvatarOverlayUi(
                            on = true, granted = true, serviceRunning = true, hasAtlas = false, note = null,
                            phoneGranted = true, guardOn = false, onToggle = {}, onPhone = {}, onGuard = {},
                            onGrant = {}, onImport = {}, onReset = {}, name = "Clip", sizeDp = 88,
                        ),
                    )
                }
            }
        }
    }

    /** Offline with no model ready: Needs you lists the problems, each with its fix button. */
    @Test fun statusNeedsModel() = both("status_needs_model") {
        AppFrame(TAB_STATUS, {}) {
            StatusContent(
                false, mapOf(EngineId.NANO to false, EngineId.GEMMA to false), "Not loaded", false, null, {}, {},
                needs = statusNeeds(localModelReady = false, micAllowed = false, keyboardOn = false, assistantRunning = false, notificationsAllowed = true),
                phone = samplePhone.copy(thermalStatus = 3, charging = true),
            )
        }
    }

    /** The event log opened, with no events yet. */
    @Test fun statusDebug() = both("status_debug") {
        AppFrame(TAB_STATUS, {}) {
            StatusContent(false, emptyMap(), "Not loaded", true, null, {}, {}, logOpen = true)
        }
    }

    /** The Companion card while its state has not loaded: closed, it says so in one line. */
    @Test fun settingsCompanionEmpty() = both("settings_companion_empty") {
        AppFrame(TAB_SETTINGS, {}) {
            Column(Modifier.padding(InstrumentSpacing.lg)) { CompanionCard(null) }
        }
    }

    @Test fun avatarCompanionNamed() = both("avatar_companion_named") {
        // LocalInspectionMode keeps the HexCore avatar still (no heat shimmer / wave phase), so the
        // snapshot is deterministic across runs.
        CompositionLocalProvider(LocalInspectionMode provides true) {
            Column {
                AvatarBubble("Clip", AvatarPose.IDLE, 0, null, 88.dp)
                AvatarPanel(
                    "Clip", AvatarPose.TALK, 0, null, PanelState(answer = "Here is what I found."), maxHeight = 480.dp,
                    onInput = {}, onAsk = {}, onCancel = {}, onCopy = {}, onOpenApp = {}, onHide = {}, onClose = {},
                )
            }
        }
    }

    private val hubUi = HubUi(
        sessions = 3, prompts = 12, memories = 142,
        engines = mapOf(EngineId.NANO to true, EngineId.GEMMA to true, EngineId.GGUF to false),
        privateMode = false, routeMode = RouteMode.AUTO, keyboardEnabled = true,
        decision = RouteDecision(listOf(EngineId.GEMMA, EngineId.NANO), "default order", needsTools = false, atMillis = 0),
        online = true, litertlmFile = "gemma-3n-E2B-it.litertlm", ttsEngine = "Google TTS", memoryInChat = false,
    )

    /** The Hub (Y2K scene hub) on the two Instrument themes. */
    @Test fun hub() = both("hub") {
        AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) }
    }

    /** The Hub in Aero 2000: gunmetal gradients, bevelled corners, holographic strip, prismatic glimmer. */
    @Test fun hubAero() = paparazzi.snapshot("hub_aero") {
        LatticeEdgeTheme(ThemeMode.AERO_2000) { AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) } }
    }

    /** Aero 2000 fallback state: the first engine failed, Gemma answered (dot then diamond). */
    @Test fun hubAeroFallback() = paparazzi.snapshot("hub_aero_fallback") {
        LatticeEdgeTheme(ThemeMode.AERO_2000) {
            AppFrame(TAB_HUB, {}) {
                HubContent(
                    hubUi.copy(
                        routeMode = RouteMode.AUTO,
                        decision = RouteDecision(listOf(EngineId.GGUF, EngineId.GEMMA), "on-device first", needsTools = false, atMillis = 0),
                        fellBack = true,
                    ),
                    onOpen = {}, timeOf = { "09:52" },
                )
            }
        }
    }

    /** First launch: nothing read yet, no model, no reply. */
    @Test fun hubEmpty() = both("hub_empty") {
        AppFrame(TAB_HUB, {}) { HubContent(HubUi(), onOpen = {}, timeOf = { "" }) }
    }

    /** Aero 2000 mid-reply: Telemetry reads LIVE with this turn's first token; the core's mood ring is on-device flow. */
    @Test fun hubAeroStreaming() = paparazzi.snapshot("hub_aero_streaming") {
        LatticeEdgeTheme(ThemeMode.AERO_2000) {
            AppFrame(TAB_HUB, {}) {
                HubContent(hubUi.copy(telemetry = HubTelemetry(firstTokenMs = 380, streaming = true, trimmed = 2)), onOpen = {}, timeOf = { "09:41" })
            }
        }
    }

    /** Narrow phone (360 dp): tiles keep clear of the core and of each other. */
    @Test fun hubAeroNarrow() = paparazzi.snapshot("hub_aero_narrow") {
        LatticeEdgeTheme(ThemeMode.AERO_2000) {
            Box(Modifier.width(360.dp)) { AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) } }
        }
    }

    /** Aero 2000 on an existing screen: Status, to see Panel and the dock restyled. */
    @Test fun statusAero() = paparazzi.snapshot("status_aero") {
        LatticeEdgeTheme(ThemeMode.AERO_2000) {
            AppFrame(TAB_STATUS, {}) {
                StatusContent(
                    running = true, engines = mapOf(EngineId.NANO to false, EngineId.GEMMA to true),
                    gemmaState = "Ready on GPU", online = true,
                    decision = RouteDecision(listOf(EngineId.GEMMA, EngineId.NANO), "tools needed: LiteRT-LM", needsTools = true, atMillis = 0),
                    onService = {}, onRefresh = {}, needs = sampleNeeds, phone = samplePhone, litertlmFile = "gemma-4-E2B-it.litertlm",
                )
            }
        }
    }

    /** #200 (CHI-91): RefineHud Tone Adjustment chip in neutral vs. active Formal tone. */
    @Test fun imeRefineHudTone() = both("ime_refine_hud_tone", imeKeyboard(tone = Tone.FORMAL, structuredJson = false))

    /** #200 (CHI-91): RefineHud Tone chip + active JSON structured-output toggle. */
    @Test fun imeRefineHudToneJson() = both("ime_refine_hud_tone_json", imeKeyboard(tone = Tone.DIRECT, structuredJson = true))

    /** HellScape on the Hub: charred tiles, burning panel edge and ember-edged dock. */
    @Test fun hubHellscape() = hellscape("hub") {
        AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) }
    }

    /** HellScape on a narrow phone (360 dp): tiles keep clear of the core and of each other. */
    @Test fun hubHellscapeNarrow() = hellscape("hub_narrow") {
        Box(Modifier.width(360.dp)) { AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) } }
    }

    /** Hub voice mode in standby (mic off): the docked HexCore with pHi's status light in the strip below. */
    private val hubVoice = HubVoiceUi(
        name = "pHi", avatarMode = AvatarMode.HEXCORE, pose = AvatarPose.STANDBY,
        pause = HubVoice.Pause.NO_PERMISSION, hearing = HubListener.Hearing.OFF, speaking = false, lastHeard = null,
        mic = { 0f }, speaker = { 0f }, onAllow = {}, onMute = {}, onStopSpeaking = {},
    )

    @Test fun hubVoice() = both("hub_voice") {
        AppFrame(TAB_HUB, {}) { HubContent(hubUi.copy(companionName = "pHi", voice = hubVoice), onOpen = {}, timeOf = { "09:41" }) }
    }

    @Test fun hubVoiceHellscape() = hellscape("hub_voice") {
        AppFrame(TAB_HUB, {}) { HubContent(hubUi.copy(companionName = "pHi", voice = hubVoice), onOpen = {}, timeOf = { "09:41" }) }
    }

    /** HellScape Chat: glass bubbles, the composer, live status strip and failed reply. */
    @Test fun chatHellscape() = hellscape("chat") {
        chat(
            listOf(
                MessageEntity(1, Role.USER.name, "Set a 10 minute timer for the pasta"),
                MessageEntity(2, Role.ASSISTANT.name, "Timer set for 10 minutes. I'll ping you when the water should come off.", engine = "GEMMA"),
                MessageEntity(3, Role.USER.name, "Summarize the Cloudflare Access docs on service tokens"),
                MessageEntity(4, Role.ASSISTANT.name, "Send two headers, CF-Access-Client-Id and CF-Access-Client-Secret.", engine = "GEMMA"),
                MessageEntity(5, Role.USER.name, "What's 18% of 64?"),
                MessageEntity(6, Role.ASSISTANT.name, "11.52", engine = "GEMMA", fallbackFrom = "NANO", routeReason = "short plain chat: on-device; switched: Gemini Nano failed: no reply within 20 s"),
                MessageEntity(7, Role.USER.name, "Read my notes back"),
                MessageEntity(8, Role.ASSISTANT.name, "No engine could answer: Gemma model file missing and the no other model is ready.", isError = true),
            ),
            streaming = StreamingReply(text = "Your notes: locker 214,", engine = EngineId.NANO),
            choice = ModelChoice.Auto,
        )
    }

    /** HellScape Settings: the System tab with its cards collapsed (Theme reads the current theme). */
    @Test fun settingsHellscape() = hellscape("settings_theme") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(settings = AppSettings(fallbackWaitSeconds = 30, themeMode = ThemeMode.HELLSCAPE), nano = NanoStatus.Available, assistantHeld = true),
                SettingsActions(), initialTab = SettingsTab.SYSTEM,
            )
        }
    }

    /** HellScape Status: burning panels, cut tabs and the ember primary actions. */
    @Test fun statusHellscape() = hellscape("status_live") {
        AppFrame(TAB_STATUS, {}) {
            StatusContent(
                running = true, engines = mapOf(EngineId.NANO to false, EngineId.GEMMA to true),
                gemmaState = "Ready on GPU", online = true,
                decision = RouteDecision(listOf(EngineId.GEMMA, EngineId.NANO), "tools needed: LiteRT-LM", needsTools = true, atMillis = 0),
                onService = {}, onRefresh = {}, needs = sampleNeeds, phone = samplePhone, litertlmFile = "gemma-4-E2B-it.litertlm",
            )
        }
    }

    /** HellScape keyboard: cut macro tiles and chips over a charred base. */
    @Test fun imeHellscape() = hellscape("ime_keyboard", imeKeyboard(tone = Tone.FORMAL, structuredJson = false))
    // ---------------------------------------------------------------------------------------------
    // Cold Occult: cold blue-black console shell, ember only on active signals / primary action.
    // ---------------------------------------------------------------------------------------------

    /** Cold Occult Hub: hairline gradient panels, cold orbit rings, ember only on active route/core. */
    @Test fun hubColdOccult() = coldOccult("hub") {
        AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) }
    }

    /** Cold Occult Hub at 360dp: labels and tiles stay readable and touch targets stay 48dp. */
    @Test fun hubColdOccultNarrow() = coldOccult("hub_narrow") {
        Box(Modifier.width(360.dp)) { AppFrame(TAB_HUB, {}) { HubContent(hubUi, onOpen = {}, timeOf = { "09:41" }) } }
    }

    /** Cold Occult Chat: panel bubbles, dark composer well, square send action and status strip. */
    @Test fun chatColdOccult() = coldOccult("chat") {
        chat(
            listOf(
                MessageEntity(1, Role.USER.name, "Set a 10 minute timer for the pasta"),
                MessageEntity(2, Role.ASSISTANT.name, "Timer set for 10 minutes. I'll ping you when the water should come off.", engine = "GEMMA"),
                MessageEntity(3, Role.USER.name, "Summarize the Cloudflare Access docs on service tokens"),
                MessageEntity(4, Role.ASSISTANT.name, "Send two headers, CF-Access-Client-Id and CF-Access-Client-Secret.", engine = "GEMMA"),
                MessageEntity(5, Role.USER.name, "What's 18% of 64?"),
                MessageEntity(6, Role.ASSISTANT.name, "11.52", engine = "GEMMA", fallbackFrom = "NANO", routeReason = "short plain chat: on-device; switched: Gemini Nano failed: no reply within 20 s"),
                MessageEntity(7, Role.USER.name, "Read my notes back"),
                MessageEntity(8, Role.ASSISTANT.name, "No engine could answer: Gemma model file missing and the no other model is ready.", isError = true),
            ),
            streaming = StreamingReply(text = "Your notes: locker 214,", engine = EngineId.NANO),
            choice = ModelChoice.Auto,
        )
    }

    /** Cold Occult Settings: the System tab with its cards collapsed (Theme reads the current theme). */
    @Test fun settingsColdOccult() = coldOccult("settings_theme") {
        AppFrame(TAB_SETTINGS, {}) {
            SettingsContent(
                SettingsUi(settings = AppSettings(fallbackWaitSeconds = 30, themeMode = ThemeMode.COLD_OCCULT), nano = NanoStatus.Available, assistantHeld = true),
                SettingsActions(), initialTab = SettingsTab.SYSTEM,
            )
        }
    }

    /** Cold Occult Status: hairline panels, cold tabs, square slider and ember primary actions. */
    @Test fun statusColdOccult() = coldOccult("status_live") {
        AppFrame(TAB_STATUS, {}) {
            StatusContent(
                running = true, engines = mapOf(EngineId.NANO to false, EngineId.GEMMA to true),
                gemmaState = "Ready on GPU", online = true,
                decision = RouteDecision(listOf(EngineId.GEMMA, EngineId.NANO), "tools needed: LiteRT-LM", needsTools = true, atMillis = 0),
                onService = {}, onRefresh = {}, needs = sampleNeeds, phone = samplePhone, litertlmFile = "gemma-4-E2B-it.litertlm",
            )
        }
    }

    /** Cold Occult keyboard: cut tile shape, cold chips, ember only on the active primary action. */
    @Test fun imeColdOccult() = coldOccult("ime_keyboard", imeKeyboard(tone = Tone.FORMAL, structuredJson = false))

    /** Hex Lab (U5) on its defaults in HellScape: preview, colour dots, motion, edge shape and glow. */
    @Test fun hexLabHellscape() = hellscape("hex_lab") {
        HexLabContent(ThemeMode.HELLSCAPE, HexStyle.DEFAULT, onSave = {}, onClose = {})
    }

    /** Hex Lab in Cold Occult: the preview note says Hex flies only in HellScape. */
    @Test fun hexLabColdOccult() = coldOccult("hex_lab") {
        HexLabContent(ThemeMode.COLD_OCCULT, HexStyle.DEFAULT, onSave = {}, onClose = {})
    }

    /** Hex Lab scrolled to App style: edge shape A-G, glow, Reset and Save. */
    @Test fun hexLabAppStyle() = hellscape("hex_lab_app_style") {
        HexLabContent(ThemeMode.HELLSCAPE, HexStyle(corner = 'A', glowKind = HexGlow.EMBER), onSave = {}, onClose = {}, scroll = ScrollState(2000))
    }

    /** A saved Hex Lab style: notch edges (C), neon glow and an ice core, all live in the screen itself. */
    @Test fun hexLabEdited() = hellscape("hex_lab_edited") {
        HexLabContent(
            ThemeMode.HELLSCAPE,
            HexStyle(core = 0xFF9AD7FF, trail = 0xFFC084FC, corner = 'C', glowKind = HexGlow.NEON, spin = 1.5f, trailLength = 72),
            onSave = {}, onClose = {},
        )
    }
}

/** Status v5 fixtures: one phone reading and one problem to fix. */
private val samplePhone = PhoneHealth(batteryPercent = 82, charging = false, thermalStatus = 0, storageFreeBytes = 12_400_000_000L, storageTotalBytes = 128_000_000_000L)
private val sampleNeeds = listOf(StatusNeed(NeedKind.MIC, "Microphone is off", "Hex can't hear you in the Hub or from the bubble."))

/** The chat photo button registers a picker; a screenshot has no activity to hold it, and never opens one. */
private val NO_LAUNCHER = LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) = Unit
    }
}
