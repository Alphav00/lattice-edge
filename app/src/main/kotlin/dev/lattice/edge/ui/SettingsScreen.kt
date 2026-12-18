package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.isColdOccult

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import dev.lattice.edge.download.ImportCard
import dev.lattice.edge.download.ImportStatus
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.engine.GemmaBackend as Backend
import dev.lattice.edge.engine.NanoStatus
import dev.lattice.edge.engine.NanoStatusText
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.decision.DecisionModels
import dev.lattice.edge.decision.DecisionUi
import dev.lattice.edge.download.CatalogModel
import dev.lattice.edge.download.ModelCatalog
import dev.lattice.edge.download.ModelDownloadWorker
import dev.lattice.edge.download.ModelVerificationDecision
import dev.lattice.edge.ime.SCREEN_RULE_ACTION
import dev.lattice.edge.ime.ScopeReader
import dev.lattice.edge.ime.data.CloudRuleEntity
import dev.lattice.edge.ime.data.toCloudRule
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.screen.ScreenCloud
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GemmaWindow
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.LlamaCppJniBackend
import dev.lattice.edge.engine.LiteRtModels
import dev.lattice.edge.engine.SpeculativeMode
import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.memory.ReactionContextMode
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.components.FallbackControls
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.HubTabRow
import dev.lattice.edge.ui.components.HubTabSpec
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.CollapsibleCard
import dev.lattice.edge.data.HexStyle
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ProgressPill
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.memory.MemoryKeptCopy
import dev.lattice.edge.tts.ActiveTtsEngine
import dev.lattice.edge.tts.ChatterboxConfig
import dev.lattice.edge.tts.ChatterboxSettings
import dev.lattice.edge.tts.ChatterboxStatus
import dev.lattice.edge.tts.ChatterboxVoices
import dev.lattice.edge.tts.NeuralStatus
import dev.lattice.edge.tts.TtsPrefs
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.tts.TtsVoice
import dev.lattice.edge.ui.theme.SignalKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.InstrumentSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.size
import dev.lattice.edge.ui.components.SignalRoute

/** Gemma model file download, flattened from WorkInfo for the UI. */
data class DownloadUi(val running: Boolean, val fraction: Float?, val text: String, val failed: Boolean = false)

/** Everything the settings screen shows. */
data class GgufUi(
    val state: String = "Not loaded",
    val fileName: String? = null,
    val fileMb: Long? = null,
    val modelError: String? = null,
    val contextTokens: Int? = null,
)

data class SettingsUi(
    val settings: AppSettings = AppSettings(),
    val savedSecrets: Set<SecretKey> = emptySet(),
    val testResult: String? = null,
    val modelFileMb: Long? = null,
    val gemmaState: String = "Not loaded",
    val download: DownloadUi? = null,
    val importStatus: String? = null,
    /** [importStatus] with the card that owns it (#266 item 3); null in fixtures that set only the text. */
    val importOwned: ImportStatus? = null,
    /** Gemini Nano's AICore state (#265); [NanoStatus.Checking] until the first check finishes. */
    val nano: NanoStatus = NanoStatus.Checking,
    /** The last Gemini Nano download line; it takes the place of the status line while it runs. */
    val nanoNote: String? = null,
    val batteryExempt: Boolean = false,
    val gguf: GgufUi? = null,
    /** Active .litertlm file name (#113); null = none on the phone. */
    val litertlmFile: String? = null,
    /** All .litertlm files in models/, by name, for the picker. */
    val litertlmFiles: List<String> = emptyList(),
    /** Free bytes where models/ lives, for the recommended list; null = unknown. */
    val modelsFreeBytes: Long? = null,
    /** Why the last model switch was undone (#263), or null. */
    val litertlmSwitchNote: String? = null,
    /** True while a model switch runs (#263). */
    val litertlmSwitching: Boolean = false,
    /** True while the engine benchmark runs (#144). */
    val benchRunning: Boolean = false,
    /** The last benchmark readout, one line per engine, or null. */
    val benchResult: String? = null,
    /** Offline voices of the on-device engine, for the Voice card's picker (#112). */
    val voices: List<TtsVoice> = emptyList(),
    /** Voice providers that can speak now; the others are shown as coming. */
    val ttsProviders: Set<TtsProvider> = setOf(TtsProvider.SYSTEM),
    /** The neural voice's state (#125): no model, loading, ready, or why it failed. */
    val neuralStatus: NeuralStatus = NeuralStatus.Missing,
    /** Last Chatterbox Save & Initialize / Test connection result (#114); null = not run yet. */
    val chatterboxStatus: ChatterboxCheck? = null,
    /** Voice names from the Chatterbox server; null = list not loaded (free text only). */
    val chatterboxVoices: List<String>? = null,
    /** The Android TTS engine in use and the installed ones (#127); null = not bound yet. */
    val ttsEngine: ActiveTtsEngine? = null,
    /** Apps whose screen text may go to Open WebUI (#123: per-app SCREEN rules set from Val's panel). */
    val screenCloudApps: List<ScreenCloudApp> = emptyList(),
    /** The on-device decision model behind the decide tool: installed size and the last Try it result. */
    val decision: DecisionUi = DecisionUi(),
    /** Progress of the decision model download; null before one has run. */
    val decisionDownload: DownloadUi? = null,
    /** Apps blocked from AI. A block is reversible here. */
    val neverAiHosts: List<String> = emptyList(),
    /** True when Lattice Edge holds the Android ASSISTANT role. */
    val assistantHeld: Boolean = false,
    /** One-line hint after a fallback to Android's assistant settings; null hides it. */
    val assistantHint: String? = null,
    /** Debug builds expose the private lab screens (Leeds Voice Lab and Vex Lab); release hides the card. */
    val labsAvailable: Boolean = false,
)

/** One app allowed to send its screen text to Open WebUI: [name] is its label, or the package when that is unknown. */
data class ScreenCloudApp(val hostPackage: String, val name: String)

/** A Chatterbox Save & Initialize / Test connection check (#114) in progress or done. */
sealed interface ChatterboxCheck {
    data object Checking : ChatterboxCheck
    data class Done(val status: ChatterboxStatus) : ChatterboxCheck
}

/** Actions from the settings screen. Secret values are passed once and never read back. */
class SettingsActions(
    val onSaveConnection: (baseUrl: String, cfId: String, cfSecret: String, owuiKey: String) -> Unit = { _, _, _, _ -> },
    val onTestConnection: () -> Unit = {},
    val onDownload: (String) -> Unit = {},
    /** Downloads a recommended model by its pinned link; the working model stays active. */
    val onDownloadCatalog: (CatalogModel) -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    val onImport: () -> Unit = {},
    val onBackend: (Backend) -> Unit = {},
    val onGemmaSpeculative: (SpeculativeMode) -> Unit = {},
    val onLoadModel: () -> Unit = {},
    /** Times both local engines (#144). */
    val onBenchmark: () -> Unit = {},
    val onCancelBenchmark: () -> Unit = {},
    val onDeleteModel: () -> Unit = {},
    /** Makes models/<name> the active .litertlm file. */
    val onSelectLitertlm: (String) -> Unit = {},
    val onNanoDownload: () -> Unit = {},
    /** Runs the AICore check again (#265): a failed check may pass, AICore's own refusal stays. */
    val onNanoCheckAgain: () -> Unit = {},
    val onTools: (Boolean) -> Unit = {},
    /** S2: saves the SearXNG address web_search uses (empty turns web_search off). */
    val onSaveSearxng: (String) -> Unit = {},
    val onTheme: (ThemeMode) -> Unit = {},
    val onBattery: () -> Unit = {},
    val onFallbackEnabled: (Boolean) -> Unit = {},
    val onFallbackPin: (EngineId?) -> Unit = {},
    val onFallbackWait: (Int) -> Unit = {},
    val onSystemPrompt: (String) -> Unit = {},
    val onIdentityLine: (String) -> Unit = {},
    val onAgentsMd: (String) -> Unit = {},
    val onSendPhoneToolsToOwui: (Boolean) -> Unit = {},
    val onOwuiPaused: (Boolean) -> Unit = {},
    val onSelectChoice: (ModelChoice) -> Unit = {},
    val onImportGguf: () -> Unit = {},
    val onLoadGguf: () -> Unit = {},
    val onDeleteGguf: () -> Unit = {},
    val onGenDefaults: (GenerationOptions) -> Unit = {},
    val onTtsProvider: (TtsProvider) -> Unit = {},
    val onTtsAutoSpeak: (Boolean) -> Unit = {},
    val onTtsRate: (Float) -> Unit = {},
    val onTtsVoice: (String) -> Unit = {},
    /** Android TTS engine package (#127); "" = the system default. */
    val onTtsEngine: (String) -> Unit = {},
    val onTtsTest: () -> Unit = {},
    /** Saves the Chatterbox server settings and (when typed) its API key, then checks the server. */
    val onSaveChatterbox: (settings: ChatterboxSettings, apiKey: String) -> Unit = { _, _ -> },
    val onTestChatterbox: () -> Unit = {},
    /** Removes the saved Chatterbox API key (a blank field keeps it). */
    val onClearChatterboxKey: () -> Unit = {},
    /** Opens the full-screen Memory Store (issue #124 item 4). */
    val onOpenMemory: () -> Unit = {},
    /** "Use memories in chat": Memory Store context in Chat, notification replies and the overlay. */
    val onMemoryInChat: (Boolean) -> Unit = {},
    /** "Use the screen in answers" (#123): Val reads the visible text of the app in front when asked. */
    val onScreenContext: (Boolean) -> Unit = {},
    val onFormFill: (Boolean) -> Unit = {},
    /** Turns off one app's screen-to-Open-WebUI rule (#123). */
    val onRevokeScreenCloud: (String) -> Unit = {},
    /** "Tell the model about reactions": Off, lexicon only, or lexicon plus the reaction on the last reply. */
    val onReactionContext: (ReactionContextMode) -> Unit = {},
    /** Private mode (on-device only); the same setting as the Chat screen's Private pill. */
    val onPrivate: (Boolean) -> Unit = {},
    /** Lets a system agent call the strike-back AppFunctions. Off by default. */
    val onAppFunctions: (Boolean) -> Unit = {},
    /** Removes one app from the never-AI list; its text is usable again at the next field. */
    val onUnblockApp: (String) -> Unit = {},
    /** Downloads the decision model (about 485 MB) from its published address. */
    val onDecisionDownload: () -> Unit = {},
    val onDecisionCancel: () -> Unit = {},
    /** Picks the decision model file from device storage. */
    val onDecisionImport: () -> Unit = {},
    /** Runs a sample decision through the same path agents use. */
    val onDecisionTry: () -> Unit = {},
    val onDecisionDelete: () -> Unit = {},
    /** Opens the Decide screen (yes / no, choice, score, photos). */
    val onOpenDecide: () -> Unit = {},
    /** Opens the Connections page (user-added MCP servers). */
    val onOpenConnections: () -> Unit = {},
    /** Opens the debug-only Leeds Voice Lab (synthetic audio, fixed voices, labeled export). */
    val onOpenVoiceLab: () -> Unit = {},
    /** Opens the UI kit gallery (moved from the Hub header to Settings > System > Developer). */
    val onOpenKit: () -> Unit = {},
    /** Opens Hex Lab: Hex's colours and motion, the app's edge shape and glow. */
    val onOpenHexLab: () -> Unit = {},
    /** Opens the debug-only Vex Lab (MediaPipe Decision Maker adviser; no gate or ledger change). */
    val onOpenVexLab: () -> Unit = {},
    /** Offers Lattice Edge as the Android digital assistant, or opens the system assistant settings. */
    val onMakeAssistant: () -> Unit = {},
)

@Composable
fun SettingsScreen(
    graph: AppGraph,
    onOpenMemory: () -> Unit = {},
    onOpenDecide: () -> Unit = {},
    onOpenConnections: () -> Unit = {},
    onOpenKit: () -> Unit = {},
    onOpenHexLab: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val labsAvailable = remember(ctx) { ctx.isDebuggable() }
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val saved by graph.secrets.saved.collectAsStateWithLifecycle(initialValue = emptySet())
    var testResult by remember { mutableStateOf<String?>(null) }
    val downloads by WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.UNIQUE)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val importStatus by graph.importer.status.collectAsStateWithLifecycle()
    val importOwned by graph.importer.owned.collectAsStateWithLifecycle()
    val decisionState by graph.decisions.state.collectAsStateWithLifecycle()
    val decisionDownloads by WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.UNIQUE_DECISION)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val gemmaState by graph.gemma.state.collectAsStateWithLifecycle()
    val ggufState by graph.gguf.state.collectAsStateWithLifecycle()
    val localModelError by graph.coordinator.localModelError.collectAsStateWithLifecycle()
    var modelMb by remember { mutableStateOf<Long?>(null) }
    var litertlmFile by remember { mutableStateOf<String?>(null) }
    var litertlmFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelsFreeBytes by remember { mutableStateOf<Long?>(null) }
    val litertlmSwitchNote by graph.litertlmSwitcher.note.collectAsStateWithLifecycle()
    val litertlmSwitching by graph.litertlmSwitcher.switching.collectAsStateWithLifecycle()
    val benchRunning by graph.benchmarker.running.collectAsStateWithLifecycle()
    val benchResult by graph.benchmarker.result.collectAsStateWithLifecycle()
    var ggufFileName by remember { mutableStateOf<String?>(null) }
    var ggufFileMb by remember { mutableStateOf<Long?>(null) }
    var ggufContextTokens by remember { mutableStateOf<Int?>(null) }
    var nano by remember { mutableStateOf<NanoStatus>(NanoStatus.Checking) }
    var nanoNote by remember { mutableStateOf<String?>(null) }
    var batteryExempt by remember { mutableStateOf(false) }
    var assistantHeld by remember { mutableStateOf(false) }
    var assistantHint by remember { mutableStateOf<String?>(null) }
    var voices by remember { mutableStateOf<List<TtsVoice>>(emptyList()) }
    var chatterboxStatus by remember { mutableStateOf<ChatterboxCheck?>(null) }
    // The running Save & Initialize / Test connection check; a second tap replaces it.
    val chatterboxJob = remember { arrayOfNulls<Job>(1) }
    var chatterboxVoices by remember { mutableStateOf<List<String>?>(null) }
    val imeDao = remember { ImeDatabase.get(ctx).dao() }
    val cloudRules by remember { imeDao.cloudRulesFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val neverAiHosts by remember { imeDao.neverAiFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val screenCloudApps = remember(cloudRules) {
        ScreenCloud.allowedApps(cloudRules.map { it.toCloudRule() }).map { p ->
            val label = runCatching { ctx.packageManager.getApplicationInfo(p, 0).loadLabel(ctx.packageManager).toString() }.getOrNull()
            ScreenCloudApp(p, label?.takeIf { it.isNotBlank() } ?: p)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { graph.importer.import(it) }
    }
    // The Decision card's own picker (#266 item 2): its file never goes through the chat model route.
    val decisionPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { graph.importer.importDecision(it) }
    }
    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { graph.importer.importGguf(it) }
    }
    val pendingGgufTrust by graph.importer.pendingGgufTrust.collectAsStateWithLifecycle()
    pendingGgufTrust?.let { pending ->
        AlertDialog(
            onDismissRequest = { graph.importer.cancelPendingGgufImport() },
            // A stray tap outside must not delete a staged file that can be many GB (#288).
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text("Trust unpinned GGUF model?") },
            text = {
                Text(
                    "\"${pending.fileName}\" (${pending.bytes / 1_000_000} MB, sha256: ${pending.sha256.take(12)}) " +
                        "is not in the pinned allowlist. Only load GGUF files from sources you trust.",
                )
            },
            confirmButton = {
                TextButton(onClick = { graph.importer.confirmPendingGgufImport() }) {
                    Text("Trust & activate")
                }
            },
            dismissButton = {
                TextButton(onClick = { graph.importer.cancelPendingGgufImport() }) {
                    Text("Cancel")
                }
            },
        )
    }

    LaunchedEffect(downloads, importStatus, gemmaState, ggufState, settings.ggufModelPath, settings.litertlmModelPath) {
        val f = graph.activeLitertlmFile()
        modelMb = if (f.isFile) f.length() / 1_000_000 else null
        litertlmFile = if (f.isFile) f.name else null
        litertlmFiles = LiteRtModels.list(graph.modelsDir).map { it.name }
        modelsFreeBytes = runCatching { graph.modelsDir.apply { mkdirs() }.usableSpace }.getOrNull()
        val gf = graph.gguf.activeModelFile()
        ggufFileName = if (gf.isFile) gf.name else null
        ggufFileMb = if (gf.isFile) gf.length() / 1_000_000 else null
        if (gf.isFile) graph.gguf.prepareContextWindow()
        ggufContextTokens = if (gf.isFile) graph.gguf.contextTokens else null
    }
    // One owner for the AICore probe (#265): the first view, every resume, and Check again all use it.
    val resumeScope = rememberCoroutineScope()
    fun refreshNano() { resumeScope.launch { nano = graph.nano.status() } }
    // Default assistant status: re-read on first view, on every resume and after the role request returns.
    fun refreshAssistant() {
        val rm = ctx.getSystemService(RoleManager::class.java)
        assistantHeld = runCatching { rm?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true }.getOrDefault(false)
    }
    fun openAssistantSettings() {
        assistantHint = "Choose Lattice Edge under Digital assistant app."
        val intents = listOf(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        for (intent in intents) {
            val opened = runCatching { ctx.startActivity(intent); true }.getOrDefault(false)
            if (opened) return
        }
    }
    val assistantRoleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshAssistant()
        if (!assistantHeld) openAssistantSettings()
    }
    fun makeAssistant() {
        assistantHint = null
        val rm = ctx.getSystemService(RoleManager::class.java)
        val available = rm != null && runCatching { rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
        val intent = if (available) runCatching { rm!!.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) }.getOrNull() else null
        if (intent != null) {
            val started = runCatching { assistantRoleLauncher.launch(intent); true }.getOrDefault(false)
            if (!started) openAssistantSettings()
        } else {
            openAssistantSettings()
        }
    }
    LaunchedEffect(Unit) {
        refreshNano()
        refreshAssistant()
        batteryExempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }
    // A check that failed may pass now (AICore restarts, a reinstall settles), so ask again on resume.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshNano()
                refreshAssistant()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val ttsEngine by graph.speech.system.active.collectAsStateWithLifecycle()
    // The neural voice (#125): its state and the providers it allows, kept up to date off the main thread.
    val neuralStatus by graph.speech.neuralStatus.collectAsStateWithLifecycle()
    val ttsProviders by graph.speech.providers.collectAsStateWithLifecycle()
    LaunchedEffect(importStatus) { graph.speech.refreshNeural() }
    // The voice list belongs to the chosen engine (#127): reload it whenever the saved engine changes.
    LaunchedEffect(Unit) {
        graph.settings.flow.map { it.ttsEngine }.distinctUntilChanged().collectLatest { engine ->
            graph.speech.system.setEngine(engine)
            voices = graph.speech.system.voices()
        }
    }

    /** Fresh health probe and voice list (#114); the cached result is dropped first. */
    suspend fun checkChatterbox() {
        chatterboxStatus = ChatterboxCheck.Checking
        graph.chatterbox.invalidateHealth()
        val status = ChatterboxStatus.of(graph.chatterbox.health())
        chatterboxStatus = ChatterboxCheck.Done(status)
        chatterboxVoices = if (status.ok) (graph.chatterbox.voices() as? ChatterboxVoices)?.names else null
    }

    /** Cancels the previous check (and waits for it), then runs [block] as the new one. */
    fun runChatterboxCheck(block: suspend () -> Unit) {
        val prev = chatterboxJob[0]
        prev?.cancel()
        chatterboxJob[0] = scope.launch {
            prev?.join()
            block()
        }
    }

    SettingsContent(
        ui = SettingsUi(settings, saved, testResult, modelMb, gemmaState, downloads.firstOrNull()?.let(::toUi), importStatus, importOwned, nano, nanoNote, batteryExempt, GgufUi(ggufState, ggufFileName, ggufFileMb, localModelError, ggufContextTokens), litertlmFile, litertlmFiles, modelsFreeBytes, litertlmSwitchNote = litertlmSwitchNote, litertlmSwitching = litertlmSwitching, benchRunning = benchRunning, benchResult = benchResult, voices = voices, ttsProviders = ttsProviders, neuralStatus = neuralStatus, chatterboxStatus = chatterboxStatus, chatterboxVoices = chatterboxVoices, ttsEngine = ttsEngine, screenCloudApps = screenCloudApps, decision = decisionState, decisionDownload = decisionDownloads.firstOrNull()?.let(::toUi), neverAiHosts = neverAiHosts, assistantHeld = assistantHeld, assistantHint = assistantHint, labsAvailable = labsAvailable),
        actions = SettingsActions(
            onDecisionDownload = { graph.importer.clearFor(ImportCard.DECISION); ModelDownloadWorker.enqueueDecision(ctx) },
            onDecisionCancel = { ModelDownloadWorker.cancelDecision(ctx) },
            onDecisionImport = { decisionPicker.launch(arrayOf("*/*")) },
            onDecisionTry = { graph.decisions.tryIt() },
            onDecisionDelete = { graph.importer.clearFor(ImportCard.DECISION); graph.decisions.delete() },
            onOpenDecide = onOpenDecide,
            onOpenConnections = onOpenConnections,
            onMakeAssistant = ::makeAssistant,
            onOpenVoiceLab = { ctx.startLabActivity("dev.lattice.edge.lab.voice.VoiceLabActivity") },
            onOpenKit = onOpenKit,
            onOpenHexLab = onOpenHexLab,
            onOpenVexLab = { ctx.startLabActivity("dev.lattice.edge.vexlab.VexLabActivity") },
            onSaveConnection = { url, id, secret, key ->
                scope.launch {
                    val before = graph.settings.snapshot()
                    val changed = url.trim() != before.owuiBaseUrl || listOf(id, secret, key).any { it.isNotBlank() }
                    graph.settings.setOwuiBaseUrl(url)
                    if (id.isNotBlank()) graph.secrets.put(SecretKey.CF_CLIENT_ID, id.trim())
                    if (secret.isNotBlank()) graph.secrets.put(SecretKey.CF_CLIENT_SECRET, secret.trim())
                    if (key.isNotBlank()) graph.secrets.put(SecretKey.OWUI_API_KEY, key.trim())
                    graph.owui.invalidateHealth()
                    // Saving a new, complete connection means the user wants Open WebUI: end the pause.
                    val resume = resumeOwuiOnSave(before.owuiPaused, changed, graph.owuiConfig().complete)
                    if (resume) graph.settings.setOwuiPaused(false)
                    testResult = if (resume) "Saved. Open WebUI is on again." else "Saved"
                }
            },
            onTestConnection = {
                scope.launch {
                    testResult = "Testing..."
                    val r = graph.owui.testConnection()
                    testResult = (r.httpCode?.let { "HTTP $it: " } ?: "") + r.message
                }
            },
            onDownload = { url ->
                scope.launch { graph.settings.setModelUrl(url) }
                ModelDownloadWorker.enqueue(ctx, url.trim())
            },
            onDownloadCatalog = { m ->
                scope.launch { graph.settings.setModelUrl(m.url) }
                ModelDownloadWorker.enqueue(ctx, m.url, activate = false)
            },
            onCancelDownload = { ModelDownloadWorker.cancel(ctx) },
            onImport = { picker.launch(arrayOf("*/*")) },
            onBackend = { b -> scope.launch { graph.settings.setBackend(b) } },
            onGemmaSpeculative = { mode ->
                scope.launch {
                    graph.settings.setGemmaSpeculative(mode)
                    graph.gemma.release()
                }
            },
            // Load, Delete and a model pick share one exclusive slot (PR 264 m2/n1): a tap during another is ignored.
            onLoadModel = { graph.litertlmSwitcher.exclusive { graph.gemma.warmUp() } },
            onBenchmark = { graph.benchmarker.start() },
            onCancelBenchmark = { graph.benchmarker.cancel() },
            onDeleteModel = {
                graph.litertlmSwitcher.exclusive {
                    // Deletes only the active file, then falls back to another .litertlm file, if any.
                    val f = graph.activeLitertlmFile()
                    graph.gemma.deleteModel(f)
                    val next = LiteRtModels.list(graph.modelsDir).firstOrNull()
                    graph.settings.setLitertlmModelPath(next?.absolutePath.orEmpty())
                    val now = graph.activeLitertlmFile()
                    withContext(Dispatchers.Main) {
                        modelMb = if (now.isFile) now.length() / 1_000_000 else null
                        litertlmFile = if (now.isFile) now.name else null
                        litertlmFiles = LiteRtModels.list(graph.modelsDir).map { it.name }
                    }
                }
            },
            // #263: the switch runs in the app's scope; taps during a switch are ignored.
            onSelectLitertlm = { name -> graph.litertlmSwitcher.pick(name) },
            onNanoDownload = { scope.launch { graph.nano.download().collect { line -> nanoNote = line; if (line.startsWith("Gemini Nano ready")) nano = graph.nano.status() } } },
            onNanoCheckAgain = { nanoNote = null; refreshNano() },
            onTools = { v -> scope.launch { graph.settings.setToolsEnabled(v) } },
            onSaveSearxng = { v -> scope.launch { graph.settings.setSearxngUrl(v) } },
            onTheme = { m -> scope.launch { graph.settings.setThemeMode(m) } },
            onBattery = { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
            onFallbackEnabled = { v -> scope.launch { graph.settings.setFallbackEnabled(v) } },
            onFallbackPin = { v -> scope.launch { graph.settings.setFallbackPin(v) } },
            onFallbackWait = { v -> scope.launch { graph.settings.setFallbackWaitSeconds(v) } },
            onGenDefaults = { v -> scope.launch { graph.settings.setGenDefaults(v) } },
            onTtsProvider = { v -> scope.launch { graph.settings.setTtsProvider(v) } },
            onTtsAutoSpeak = { v -> scope.launch { graph.settings.setTtsAutoSpeak(v) } },
            onTtsRate = { v -> scope.launch { graph.settings.setTtsRate(v) } },
            onTtsVoice = { v -> scope.launch { graph.settings.setTtsVoice(v) } },
            onTtsEngine = { v -> scope.launch { graph.settings.setTtsEngine(v, ttsEngine?.defaultName.orEmpty()) } },
            // Save first is not needed: the controller follows the settings flow as soon as it changes.
            onTtsTest = { graph.speech.test() },
            onSaveChatterbox = { cb, key ->
                runChatterboxCheck {
                    // A later tap cancels only the check, never a save half done.
                    withContext(NonCancellable) {
                        graph.settings.setChatterbox(cb)
                        if (key.isNotBlank()) graph.secrets.put(SecretKey.CHATTERBOX_API_KEY, key.trim())
                    }
                    checkChatterbox()
                }
            },
            onTestChatterbox = { runChatterboxCheck { checkChatterbox() } },
            onClearChatterboxKey = {
                runChatterboxCheck {
                    withContext(NonCancellable) { graph.secrets.clear(SecretKey.CHATTERBOX_API_KEY) }
                    checkChatterbox()
                }
            },
            onOpenMemory = onOpenMemory,
            onMemoryInChat = { v -> scope.launch { graph.settings.setMemoryInChat(v) } },
            onScreenContext = { v -> scope.launch { graph.settings.setScreenContextEnabled(v) } },
            onFormFill = { v -> scope.launch { graph.settings.setFormFillAllowed(v) } },
            onRevokeScreenCloud = { p ->
                scope.launch { imeDao.upsertRule(CloudRuleEntity(ScreenCloud.ruleId(p), p, SCREEN_RULE_ACTION, false, System.currentTimeMillis())) }
            },
            onReactionContext = { v -> scope.launch { graph.settings.setReactionContext(v) } },
            onPrivate = { v -> scope.launch { graph.settings.setPrivate(v) } },
            onAppFunctions = { v -> scope.launch { graph.settings.setAppFunctionsEnabled(v) } },
            onUnblockApp = { pkg -> scope.launch { imeDao.removeNeverAi(pkg) } },
            onSystemPrompt = { v -> scope.launch { graph.settings.setSystemPrompt(v) } },
            onIdentityLine = { v -> scope.launch { graph.settings.setIdentityLine(v) } },
            onAgentsMd = { v -> scope.launch { graph.settings.setAgentsMd(v) } },
            onSendPhoneToolsToOwui = { v -> scope.launch { graph.settings.setSendPhoneToolsToOwui(v) } },
            onOwuiPaused = { v ->
                scope.launch {
                    graph.settings.setOwuiPaused(v)
                    // Turning the pause off must not reuse a health answer from before it.
                    graph.owui.invalidateHealth()
                }
            },
            onSelectChoice = { c -> scope.launch { graph.settings.setChoice(c) } },
            onImportGguf = { ggufPicker.launch(arrayOf("*/*")) },
            onLoadGguf = {
                scope.launch {
                    graph.coordinator.prepareFor(EngineId.GGUF)
                    graph.gguf.warmUp()
                }
            },
            onDeleteGguf = {
                scope.launch {
                    graph.gguf.deleteModel()
                    graph.settings.setGgufModelPath("")
                    ggufFileName = null
                    ggufFileMb = null
                }
            },
        ),
        learning = { LearningSection(graph) },
        companion = { CompanionSection(graph) },
    )
}

/**
 * One Limits row: the label on its own line and the value in full under it (UI-52). Side by side, a long value
 * was cut to two lines and the label sat across its middle; these values are explanations, so they wrap.
 */
@Composable
private fun LimitRow(label: String, value: String) {
    val cold = isColdOccult()
    Column(
        Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs),
    ) {
        Text(if (cold) label.uppercase() else label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = dev.lattice.edge.ui.theme.CodeStyle, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Rows of the "Limits" panel: fixed caps from the code, plus the saved fallback wait. GGUF only when it is on. */
internal fun settingsLimitRows(fallbackWaitSeconds: Int, gguf: Boolean): List<Pair<String, String>> = buildList {
    add("Keyboard rewrite cap" to "${ScopeReader.WHOLE_MAX} characters (message or selection)")
    add("LiteRT-LM window" to "${GemmaEngine.MAX_NUM_TOKENS} tokens in + out (${GemmaWindow.REDUCED} if the larger one fails to load)")
    if (gguf) add("GGUF reply default" to "${LlamaCppJniBackend.MAX_NEW_TOKENS} tokens (Generation > Max tokens overrides)")
    add("Open WebUI context" to "set the server model to $OWUI_MIN_CONTEXT tokens or more (not checked by the app)")
    add("Max tokens setting" to "up to ${GenerationOptions.RANGES.maxTokens.last}; a reply also has to fit the model's window, on-device at most ${GemmaEngine.MAX_NUM_TOKENS / 2}")
    add("Fallback wait" to "$fallbackWaitSeconds s")
}

/**
 * The context Open WebUI must offer for a remote run to fit the same work the on-device engines do.
 * The app sends whole histories, so a smaller window than the on-device one silently truncates.
 */
const val OWUI_MIN_CONTEXT = 32_000

/** Apps allowed to send screen text to Open WebUI, each with a Remove pill. Nothing shows when there are none. */
@Composable
private fun ScreenCloudList(apps: List<ScreenCloudApp>, onRevoke: (String) -> Unit) {
    if (apps.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Spacer(Modifier.height(InstrumentSpacing.md))
    Text("Screen may go to Open WebUI for", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
    apps.forEach { app ->
        Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
            // AUD-017: package names wrap instead of being cut off.
            Text(app.name, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(InstrumentSpacing.sm))
            PillButton("Remove", { onRevoke(app.hostPackage) }, modifier = Modifier.semantics { contentDescription = "Stop sending ${app.name}'s screen to Open WebUI" })
        }
    }
}

/**
 * The tabs of the settings screen. Each key names one pane of [SettingsContent]; the tab strip
 * replaces the long numbered scroll, so each pane is short enough to read at a glance.
 */
enum class SettingsTab(val key: String, val label: String) {
    /** Shown as "Privacy": private mode, screen text, blocked apps and tools. */
    CONSENT("consent", "Privacy"),
    /** Memories and Dreaming, moved out of Privacy (Chi 19:50Z). */
    MEMORY("memory", "Memory"),
    MODELS("models", "Models"),
    VOICE("voice", "Voice"),
    SYSTEM("system", "System");

    companion object {
        /** The tab saved under [key]; an unknown or missing key opens the first tab. */
        fun fromKey(key: String?): SettingsTab = entries.firstOrNull { it.key == key } ?: CONSENT
    }
}

/**
 * Stateless settings screen: four tabs, so nothing is a long scroll of mixed settings.
 * [initialTab] is the tab shown first; the snapshot tests use it to open the tab they cover.
 */
@Composable
fun SettingsContent(
    ui: SettingsUi,
    actions: SettingsActions,
    scroll: ScrollState = rememberScrollState(),
    initialTab: SettingsTab = SettingsTab.CONSENT,
    /** Settings > Learning (dreaming), shown on the Privacy tab; empty in previews and screenshot tests. */
    learning: @Composable () -> Unit = {},
    /** Settings > Voice > Companion (moved from Status); empty in previews and screenshot tests. */
    companion: @Composable () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(initialTab.key) }
    val selected = SettingsTab.fromKey(tab)
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", "Consent, models and limits")
        HubTabRow(
            tabs = SettingsTab.entries.map { HubTabSpec(it.key, it.label) },
            selectedKey = selected.key,
            onSelect = { key ->
                if (key != tab) {
                    tab = key
                    // One scroll state serves all four tabs: a newly opened tab starts at its top.
                    scope.launch { scroll.scrollTo(0) }
                }
            },
            modifier = Modifier.padding(horizontal = InstrumentSpacing.lg),
        )
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = InstrumentSpacing.xl)) {
            when (selected) {
                SettingsTab.CONSENT -> ConsentTab(ui, actions)
                SettingsTab.MEMORY -> {
                    MemoryTab(ui, actions)
                    learning()
                }
                SettingsTab.MODELS -> ModelsTab(ui, actions)
                SettingsTab.VOICE -> {
                    VoiceTab(ui, actions)
                    Column(Modifier.padding(start = InstrumentSpacing.lg, end = InstrumentSpacing.lg, top = InstrumentSpacing.md)) { companion() }
                }
                SettingsTab.SYSTEM -> SystemTab(ui, actions)
            }
        }
    }
}

/** Privacy tab: what leaves the phone, and what the phone may read. */
@Composable
private fun ConsentTab(ui: SettingsUi, actions: SettingsActions) {
    val ctx = LocalContext.current
    Column(Modifier.padding(horizontal = InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        Panel {
            // Same setting as the Chat screen's Private pill.
            ToggleRow(
                "Private mode", "Chat, memory, screen context, keyboard and read-aloud stay on this phone.",
                ui.settings.privateMode, actions.onPrivate,
            )
        }
        CollapsibleCard("Privacy promise", "Your answers stay yours. No collector cloud.") {
            Text(
                "The AI is on your side of the table: your answers belong to you. Private mode and the on-device engines keep chat, memory and screen context on this phone. Lattice Edge runs no collector cloud. If you turn on Open WebUI or another remote route, the selected chat or allowed screen text goes only to the server you configured; screen text is redacted first and limited to apps you allow. That server and its logs are outside this phone's control, so full anonymity is the aim, not a guarantee.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.xs),
            )
        }
        ConnectionsEntryCard(actions.onOpenConnections, ui.settings.mcpServers.size)
        CollapsibleCard("Screen in answers", if (ui.settings.screenContextEnabled) "On" else "Off") {
            ToggleRow(
                "Use the screen in answers",
                "Each time you ask the companion, it reads the visible text of the app behind it (needs the Lattice screen guard in Accessibility). Password fields, never-AI apps and a built-in list of banking and similar apps are skipped. The text stays on this phone unless you allow an app in the companion's panel; then, when an answer goes to Open WebUI, that app's text goes too, with card numbers and codes removed, as on the phone. Private mode keeps it all here. Off by default.",
                ui.settings.screenContextEnabled, actions.onScreenContext,
            )
            ToggleRow(
                "Let HexCore fill forms",
                "From the HexCore assistant panel, \"Fill this form\" shows what HexCore would type into each field, from your memory, on this phone. It types only after you tap Fill, and never into password, card, bank or code fields. Stop is on screen while it types. Off by default.",
                ui.settings.formFillAllowed, actions.onFormFill,
            )
            ScreenCloudList(ui.screenCloudApps, actions.onRevokeScreenCloud)
        }
        CollapsibleCard("Apps blocked from AI", if (ui.neverAiHosts.isEmpty()) "None blocked" else "${ui.neverAiHosts.size} blocked") {
            Text(
                "The keyboard and the screen reader never use these apps' text. A block is not permanent: remove one at any time.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.xs),
            )
            if (ui.neverAiHosts.isEmpty()) {
                Text(
                    "No app is blocked.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = InstrumentSpacing.sm),
                )
            } else {
                ui.neverAiHosts.forEach { host ->
                    val name = appLabel(ctx, host)
                    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                name, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (name != host) {
                                Text(
                                    host, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(onClick = { actions.onUnblockApp(host) }) { Text("Remove") }
                    }
                }
            }
        }
        CollapsibleCard(
            "Tools and agents",
            listOfNotNull(
                "Tools".takeIf { ui.settings.toolsEnabled },
                "Strike-back".takeIf { ui.settings.appFunctionsEnabled },
                "Phone tools to OWUI".takeIf { ui.settings.sendPhoneToolsToOwui },
            ).let { on -> if (on.isEmpty()) "All off" else "On: " + on.joinToString(", ") },
        ) {
            ToggleRow(
                "Strike-back functions for system agents",
                "A system agent on Android 16 or later can block an app from AI, close cloud access, or stop the keyboard's run. Off by default.",
                ui.settings.appFunctionsEnabled, actions.onAppFunctions,
            )
            Spacer(Modifier.height(InstrumentSpacing.md))
            ToggleRow(
                "On-device tools", "Timers, links and notes. Each action asks first.",
                ui.settings.toolsEnabled, actions.onTools,
            )
            Spacer(Modifier.height(InstrumentSpacing.md))
            WebSearchField(ui.settings.searxngUrl, actions.onSaveSearxng)
            Spacer(Modifier.height(InstrumentSpacing.md))
            ToggleRow(
                "Send phone tools to Open WebUI", "Offer phone tools to OWUI (skips OWUI server tools when enabled).",
                ui.settings.sendPhoneToolsToOwui, actions.onSendPhoneToolsToOwui,
            )
        }
    }
}

/** Memory tab: the memory store and whether chat and reactions use it; Dreaming follows it. */
@Composable
private fun MemoryTab(ui: SettingsUi, actions: SettingsActions) {
    Column(Modifier.padding(horizontal = InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        MemoryEntryCard(
            actions.onOpenMemory, ui.settings.memoryInChat, actions.onMemoryInChat,
            ui.settings.reactionContext, actions.onReactionContext,
        )
    }
}

/**
 * Whether saving the Open WebUI connection ends the pause: only when it is paused, the user entered
 * something new, and the result is a complete connection (https URL, service token, API key).
 * Pressing Save on an unchanged card keeps the pause.
 */
internal fun resumeOwuiOnSave(paused: Boolean, changed: Boolean, complete: Boolean): Boolean =
    paused && changed && complete

/** Models tab: the on-device runtimes, the home server and the fallback chain. */
@Composable
private fun ModelsTab(ui: SettingsUi, actions: SettingsActions) {
    Column(Modifier.padding(horizontal = InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        if (ui.gguf != null) {
            ModelSwitcherCard(ui.settings.choice, ui.gguf.modelError, actions.onSelectChoice)
        }
        GemmaCard(ui, actions)
        if (ui.gguf != null) {
            GgufCard(ui.gguf, ui.importFor(ImportCard.GGUF), actions)
        }
        NanoCard(ui.nano, ui.nanoNote, actions.onNanoDownload, actions.onNanoCheckAgain)
        DecisionCard(ui, actions)
        GroupLabel("Home server")
        ConnectionCard(ui, actions)
        CollapsibleCard(
            "Fallback",
            if (!ui.settings.fallbackEnabled) "Off"
            else "On · " + (ui.settings.fallbackPin?.short?.let { "$it after " } ?: "after ") + "${ui.settings.fallbackWaitSeconds} s",
        ) {
            FallbackControls(
                ui.settings.fallbackEnabled, ui.settings.fallbackPin, ui.settings.fallbackWaitSeconds,
                actions.onFallbackEnabled, actions.onFallbackPin, actions.onFallbackWait,
                availableEngines = if (ui.gguf != null) EngineId.entries else listOf(EngineId.NANO, EngineId.GEMMA, EngineId.OWUI),
            )
            Spacer(Modifier.height(InstrumentSpacing.md))
            Text("Each chat can override this from Chat settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CollapsibleCard("Generation", ui.settings.genDefaults.summary()) {
            GenerationDefaultsCard(ui.settings.genDefaults, actions.onGenDefaults)
        }
    }
}

/** Voice tab: the system, neural and Chatterbox voices. */
@Composable
private fun VoiceTab(ui: SettingsUi, actions: SettingsActions) {
    Column(Modifier.padding(horizontal = InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        VoiceCard(ui, actions)
        if (TtsProvider.CHATTERBOX in ui.ttsProviders) ChatterboxCard(ui, actions)
    }
}

/** System tab: the limits that apply, the theme and the device settings. */
@Composable
private fun SystemTab(ui: SettingsUi, actions: SettingsActions) {
    Column(Modifier.padding(horizontal = InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        Panel {
            Text("Assistant", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(InstrumentSpacing.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ui.assistantHeld) "Lattice Edge is your assistant" else "Not your assistant",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (!ui.assistantHeld) {
                    Spacer(Modifier.width(InstrumentSpacing.md))
                    PillButton("Make default", actions.onMakeAssistant, filled = true)
                }
            }
            ui.assistantHint?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = InstrumentSpacing.sm),
                )
            }
        }
        CollapsibleCard("Limits", "Fallback wait ${ui.settings.fallbackWaitSeconds} s") {
            settingsLimitRows(ui.settings.fallbackWaitSeconds, gguf = ui.gguf != null).forEach { (label, value) ->
                LimitRow(label, value)
            }
        }
        PromptAlignmentCard(ui, actions)
        val themeLabel: (ThemeMode) -> String = {
            when (it.canonical()) {
                ThemeMode.INSTRUMENT_DARK -> "Dark"
                ThemeMode.INSTRUMENT_LIGHT -> "Light"
                ThemeMode.AERO_2000 -> "Aero"
                ThemeMode.HELLSCAPE -> "HellScape"
                ThemeMode.COLD_OCCULT -> "Cold Occult"
                else -> "System"
            }
        }
        CollapsibleCard("Theme", themeLabel(ui.settings.themeMode)) {
            // Two rows so the five full names fit on a phone; each row is its own radio group.
            PillSegments(
                listOf(ThemeMode.SYSTEM, ThemeMode.INSTRUMENT_DARK, ThemeMode.INSTRUMENT_LIGHT),
                ui.settings.themeMode.canonical(),
                themeLabel, actions.onTheme, Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(InstrumentSpacing.sm))
            PillSegments(
                listOf(ThemeMode.AERO_2000, ThemeMode.HELLSCAPE, ThemeMode.COLD_OCCULT),
                ui.settings.themeMode.canonical(),
                themeLabel, actions.onTheme, Modifier.fillMaxWidth(),
            )
        }
        HexLabEntryCard(ui.settings.hexStyles[ui.settings.themeMode.canonical()] ?: HexStyle.DEFAULT, actions.onOpenHexLab)
        CollapsibleCard("Developer", "UI kit gallery") {
            Text(
                "The shared controls on one screen (tabs, accordion, expandable section), to try the keyboard and TalkBack rules.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(InstrumentSpacing.sm))
            PillButton("Open the UI kit gallery", actions.onOpenKit, Modifier.fillMaxWidth())
        }
        if (ui.labsAvailable) LabEntryCard(actions)
        Panel(accent = if (ui.batteryExempt) null else SignalKind.CAUTION) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // No route: battery optimization is a device setting. Only the caution mark shows.
                Led(if (ui.batteryExempt) null else dev.lattice.edge.ui.theme.SignalKind.CAUTION, route = null, size = 8.dp)
                Spacer(Modifier.width(InstrumentSpacing.md))
                Text(
                    if (ui.batteryExempt) "Battery optimization is off for this app" else "Android may stop the assistant to save battery",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(InstrumentSpacing.md))
            PillButton("Open battery settings", actions.onBattery)
        }
    }
}

/** Debug builds only: entry points to the private lab screens. */
@Composable
private fun LabEntryCard(actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    Panel {
        Text("Private lab", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        Text(
            "Debug-only synthetic media lab and on-device experiments. Fixed synthetic voices are labeled and stay on this phone unless you share them; Vex advice never approves an action or writes the ledger. Neither ships in release builds.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.xs),
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        PillButton("Leeds Voice Lab — synthetic audio", actions.onOpenVoiceLab, Modifier.fillMaxWidth(), filled = true)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        PillButton("Vex Lab — decision adviser", actions.onOpenVexLab, Modifier.fillMaxWidth())
    }
}

/** Hex Lab's row in System: what this theme uses now, and the way in (also: tap Hex in the Hub). */
@Composable
private fun HexLabEntryCard(style: HexStyle, onOpen: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val parts = buildList {
        style.corner?.let { add("Edge $it") }
        style.glowKind?.let { add("${it.label} glow") }
        if (listOf(style.core, style.edges, style.trail, style.glow).any { it != null }) add("custom colours")
        if (style.spin != HexStyle.DEFAULT.spin || style.trailLength != HexStyle.DEFAULT.trailLength ||
            style.drift != HexStyle.DEFAULT.drift || style.pulse != HexStyle.DEFAULT.pulse
        ) add("custom motion")
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Hex Lab", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                Text(
                    if (parts.isEmpty()) "This theme's own look" else parts.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(InstrumentSpacing.md))
            PillButton("Open", onOpen)
        }
    }
}

/** The "Connections" row: opens the user's MCP servers full screen. */
@Composable
private fun ConnectionsEntryCard(onOpen: () -> Unit, serverCount: Int) {
    val cs = MaterialTheme.colorScheme
    Panel {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "Open Connections", onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Connections", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                Text(
                    when (serverCount) {
                        0 -> "Add your own MCP servers. Read tools look things up; Write tools ask first."
                        1 -> "1 server. Read tools look things up; Write tools ask first."
                        else -> "$serverCount servers. Read tools look things up; Write tools ask first."
                    },
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(InstrumentSpacing.md))
            Text("Open", style = MaterialTheme.typography.labelLarge, color = cs.primary)
        }
    }
}

/** The "Memory" row: opens the Memory Store full screen, with no fifth dock tab. */
@Composable
private fun MemoryEntryCard(
    onOpen: () -> Unit,
    inChat: Boolean,
    onInChat: (Boolean) -> Unit,
    reactionContext: ReactionContextMode = ReactionContextMode.DEFAULT,
    onReactionContext: (ReactionContextMode) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Panel {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "Open Memory", onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Memory", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                Text("$MemoryKeptCopy Back up, restore and purge in Memory.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Spacer(Modifier.width(InstrumentSpacing.md))
            Text("Open", style = MaterialTheme.typography.labelLarge, color = cs.primary)
        }
        Spacer(Modifier.height(InstrumentSpacing.md))
        ToggleRow(
            "Use memories in chat",
            "Memories in the namespaces \"user\" and \"user.*\" go with each chat turn; tag one \"no-ai\" to keep it out. Ones tagged local-only are not sent to Open WebUI, and while this is on, exact quotes of them in earlier replies are masked before Open WebUI sees the chat. A reworded mention is not caught.",
            inChat, onInChat,
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        Text("Tell the model about reactions", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        Text(
            if (inChat) {
                "What your emoji mean (Memory > Reactions), and the emoji you put on its last reply. Local-only meanings are not sent to Open WebUI."
            } else {
                "Needs \"Use memories in chat\". What your emoji mean, and the emoji you put on the last reply."
            },
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(InstrumentSpacing.sm))
        PillSegments(
            options = ReactionContextMode.entries,
            selected = reactionContext,
            label = { it.label },
            onSelect = onReactionContext,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PromptAlignmentCard(ui: SettingsUi, actions: SettingsActions) {
    var sysPrompt by remember(ui.settings.systemPrompt) { mutableStateOf(ui.settings.systemPrompt) }
    var identity by remember(ui.settings.identityLine) { mutableStateOf(ui.settings.identityLine) }
    var agents by remember(ui.settings.agentsMd) { mutableStateOf(ui.settings.agentsMd) }
    val custom = listOf(ui.settings.systemPrompt, ui.settings.agentsMd).count { it.isNotBlank() }
    CollapsibleCard(
        "System prompt",
        when (custom) { 0 -> "Identity line only"; 1 -> "Identity + 1 custom file"; else -> "Identity + 2 custom files" },
    ) {
        Spacer(Modifier.height(InstrumentSpacing.xs))
        OutlinedTextField(
            identity, { identity = it }, Modifier.fillMaxWidth(),
            label = { Text("Identity line") },
            minLines = 1, maxLines = 3,
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Used by on-device models unless the System prompt, AGENTS.md, a macro or the keyboard sends its own instructions. Never sent to Open WebUI. Leave blank for none; Reset saves the default.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                identity = LocalPrompt.DEFAULT_IDENTITY
                actions.onIdentityLine(LocalPrompt.DEFAULT_IDENTITY)
            }) { Text("Reset") }
        }
        Spacer(Modifier.height(InstrumentSpacing.md))
        OutlinedTextField(
            sysPrompt, { sysPrompt = it }, Modifier.fillMaxWidth(),
            label = { Text("System prompt") },
            minLines = 3, maxLines = 6,
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        OutlinedTextField(
            agents, { agents = it }, Modifier.fillMaxWidth(),
            label = { Text("AGENTS.md") },
            minLines = 3, maxLines = 8,
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        PillButton("Save prompt alignment", {
            actions.onSystemPrompt(sysPrompt)
            actions.onIdentityLine(identity)
            actions.onAgentsMd(agents)
        }, filled = true)
    }
}

/**
 * The three ready-made models: size, what each can do, and one button that downloads it from
 * Hugging Face, switches to it, or shows it is in use. Switching never deletes another model.
 */
@Composable
private fun RecommendedModels(ui: SettingsUi, actions: SettingsActions, running: Boolean) {
    val cs = MaterialTheme.colorScheme
    Text("Recommended models", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
    Text(
        "From Hugging Face, checked against a fixed hash. Several can stay on the phone; tap Use to switch.",
        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs, bottom = InstrumentSpacing.sm),
    )
    // Material 3 list: one row per model. Headline + size, one line of what it can do, the blurb, and a
    // trailing 48dp action (download key, Use, or an "In use" mark). Hairline dividers between rows.
    ModelCatalog.models.forEachIndexed { i, m ->
        val stage = ModelCatalog.stage(m, ui.litertlmFiles, ui.litertlmFile)
        val space = if (stage == ModelCatalog.Stage.NOT_INSTALLED) ModelCatalog.spaceProblem(m, ui.modelsFreeBytes) else null
        if (i > 0) HorizontalDivider(thickness = InstrumentSize.hairline, color = cs.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = InstrumentSize.listItemMin).padding(vertical = InstrumentSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.lg),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    Text(m.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(ModelCatalog.sizeLabel(m), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1)
                }
                val marks = buildList {
                    add(if (m.vision) "Images" else "Text only")
                    if (m.thinking) add("Thinking")
                    if (m.tools) add("Phone tools")
                    add("${m.minRamGb} GB RAM")
                }
                Text(marks.joinToString("  ·  "), style = MaterialTheme.typography.labelMedium, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(m.blurb, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                // Warn but never hide the action: a half-finished .part resumes and needs less than the full size.
                if (space != null) Text(space, style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
            when (stage) {
                ModelCatalog.Stage.ACTIVE -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Led(signal = SignalKind.LOCAL, route = SignalRoute.LOCAL, size = InstrumentSpacing.sm)
                    Spacer(Modifier.width(InstrumentSpacing.xs))
                    Text("In use", style = MaterialTheme.typography.labelLarge, color = SignalKind.LOCAL.ink())
                }
                ModelCatalog.Stage.INSTALLED ->
                    OutlinedButton(
                        onClick = { actions.onSelectLitertlm(ui.litertlmFiles.first { it.equals(m.file, ignoreCase = true) }) },
                        enabled = !ui.litertlmSwitching && !running,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                    ) { Text("Use") }
                ModelCatalog.Stage.NOT_INSTALLED ->
                    FilledTonalIconButton(
                        onClick = { actions.onDownloadCatalog(m) },
                        enabled = !running,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.size(InstrumentSpacing.minTouchTarget).semantics { contentDescription = "Download ${m.title}, ${ModelCatalog.sizeLabel(m)}" },
                    ) { DownloadGlyph(LocalContentColor.current) }
            }
        }
    }
    Spacer(Modifier.height(InstrumentSpacing.sm))
}

/** Material-style "download" glyph (arrow into a tray), drawn so the app needs no icon library. */
@Composable
private fun DownloadGlyph(color: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(InstrumentSize.iconMd)) {
        val w = size.width
        val st = w * 0.1f
        drawLine(color, Offset(w * 0.5f, w * 0.12f), Offset(w * 0.5f, w * 0.62f), st, StrokeCap.Round)
        drawLine(color, Offset(w * 0.28f, w * 0.42f), Offset(w * 0.5f, w * 0.64f), st, StrokeCap.Round)
        drawLine(color, Offset(w * 0.72f, w * 0.42f), Offset(w * 0.5f, w * 0.64f), st, StrokeCap.Round)
        drawLine(color, Offset(w * 0.16f, w * 0.86f), Offset(w * 0.84f, w * 0.86f), st, StrokeCap.Round)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GemmaCard(ui: SettingsUi, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    var url by remember(ui.settings.modelUrl) { mutableStateOf(ui.settings.modelUrl) }
    val dl = ui.download
    val running = dl?.running == true
    val importLine = ui.importFor(ImportCard.LITERTLM, ImportCard.VOICE)
    val importing = importLine?.busy == true
    val ready = ui.gemmaState.startsWith("Ready")
    val halo = when {
        dl?.failed == true || ui.gemmaState.startsWith("Load failed") -> SignalKind.FAULT
        running || importing || ui.gemmaState.startsWith("Loading") -> SignalKind.CAUTION
        ui.modelFileMb != null -> SignalKind.LOCAL
        else -> null
    }
    // Collapsed it reads the state and the file on one line; a fault or a running download opens it.
    val gemmaSummary = when {
        running -> dl.text
        importing -> "Importing"
        ui.modelFileMb == null -> "No model file"
        else -> listOfNotNull(ui.gemmaState, ui.litertlmFile).joinToString(" · ")
    }
    CollapsibleCard(
        "LiteRT-LM model", gemmaSummary, accent = halo,
        initiallyOpen = running || importing || halo == SignalKind.FAULT,
    ) {
        Text(
            ui.litertlmFile?.let { if (LiteRtModels.supportsTools(it)) "$it, handles tools" else "$it, no tools" } ?: "Any .litertlm file",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        if (ui.modelFileMb == null && !running && !importing) {
            Text(
                "No model on this phone yet. Download the .litertlm file or import one you already have.",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(InstrumentSpacing.md))
        } else {
            Readout("Model file", ui.modelFileMb?.let { mb -> ui.litertlmFile?.let { "$it, $mb MB" } ?: "$mb MB" } ?: "none yet")
            Readout("Engine", ui.gemmaState, valueColor = if (ready) SignalKind.LOCAL.ink() else cs.onSurface)
            Spacer(Modifier.height(InstrumentSpacing.md))
        }
        RecommendedModels(ui, actions, running = running || importing)
        if (ui.litertlmFiles.size > 1) {
            Text("Models on this phone", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(InstrumentSpacing.sm))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                ui.litertlmFiles.forEach { name ->
                    PillButton(name, { actions.onSelectLitertlm(name) }, filled = name == ui.litertlmFile)
                }
            }
            if (ui.litertlmSwitching) {
                Text("Working on the model…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.sm))
            }
            ui.litertlmSwitchNote?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(top = InstrumentSpacing.sm))
            }
            Spacer(Modifier.height(InstrumentSpacing.md))
        }
        if (dl != null) {
            if (dl.running) ProgressPill(dl.fraction, SignalKind.REMOTE)
            Text(dl.text, style = MaterialTheme.typography.bodySmall,
                color = if (dl.failed) cs.error else cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.sm, bottom = InstrumentSpacing.md))
        }
        if (importing) {
            ProgressPill(null, SignalKind.CAUTION)
            Spacer(Modifier.height(InstrumentSpacing.sm))
        }
        importLine?.let {
            Text(it.text, style = MaterialTheme.typography.bodySmall,
                color = if (it.failed) cs.error else cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.md))
        }
        // Your own file: one quiet row (Import / Paste link); the link field only opens when asked for.
        HorizontalDivider(thickness = InstrumentSize.hairline, color = cs.outlineVariant)
        var showLink by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
        ) {
            Text("Your own file", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
            if (running) TextButton(onClick = actions.onCancelDownload, modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget)) { Text("Cancel download") }
            else TextButton(onClick = { showLink = !showLink }, modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget)) { Text(if (showLink) "Hide link" else "Paste link") }
            OutlinedButton(onClick = actions.onImport, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget)) { Text("Import") }
        }
        if (showLink && !running) {
            Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                OutlinedTextField(
                    url, { url = it }, Modifier.weight(1f),
                    label = { Text("https link to a .litertlm file") }, singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                FilledTonalIconButton(
                    onClick = { actions.onDownload(url) },
                    enabled = url.startsWith("https://"),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.size(InstrumentSpacing.minTouchTarget).semantics { contentDescription = "Download from link" },
                ) { DownloadGlyph(LocalContentColor.current) }
            }
        }
        if (ui.modelFileMb != null) {
            // Card actions for the model in use, Material style: quiet text buttons at the end.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                var confirmDelete by remember { mutableStateOf(false) }
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget)) { Text("Delete", color = cs.error) }
                TextButton(onClick = actions.onLoadModel, modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget)) { Text("Load now") }
                if (confirmDelete) {
                    AlertDialog(
                        shape = RectangleShape,
                        onDismissRequest = { confirmDelete = false },
                        title = { Text("Delete ${ui.litertlmFile ?: "model"}?") },
                        text = {
                            Text(
                                "This frees ~${ui.modelFileMb} MB by deleting models/${ui.litertlmFile ?: LiteRtModels.LEGACY_NAME} from this phone. " +
                                    "Other .litertlm files stay. You can re-download or import it later.",
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { confirmDelete = false; actions.onDeleteModel() }) {
                                Text("Delete", color = cs.error)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(InstrumentSpacing.lg))
        Text("Speed test", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        Text(
            "Times LiteRT-LM, then GGUF, on a fixed test prompt. Chat models unload while it runs.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs, bottom = InstrumentSpacing.sm),
        )
        if (ui.benchRunning) PillButton("Stop speed test", actions.onCancelBenchmark)
        else PillButton("Run speed test", actions.onBenchmark, enabled = !ui.litertlmSwitching)
        ui.benchResult?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurface, modifier = Modifier.padding(top = InstrumentSpacing.sm))
        }
        Spacer(Modifier.height(InstrumentSpacing.lg))
        Text("Runs on", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        PillSegments(Backend.entries, ui.settings.backend, { it.name }, actions.onBackend, Modifier.fillMaxWidth())
        Spacer(Modifier.height(InstrumentSpacing.md))
        ToggleRow(
            "Faster replies (speculative decoding)",
            "Uses multi-token prediction (MTP) on GPU when the .litertlm file has MTP heads. Reloads the engine on change; ignored on NPU and CPU, and falls back cleanly if unsupported.",
            ui.settings.gemmaSpeculative == SpeculativeMode.ON,
            { on -> actions.onGemmaSpeculative(if (on) SpeculativeMode.ON else SpeculativeMode.OFF) },
        )
    }
}

/** The on-device decision model (EmbeddingGemma 2 740M on MediaPipe Decision Maker): get it, try it, remove it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionCard(ui: SettingsUi, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    val dl = ui.decisionDownload
    val running = dl?.running == true
    val installed = ui.decision.installedMb
    val importLine = ui.importFor(ImportCard.DECISION)
    val importing = importLine?.busy == true
    val halo = when {
        dl?.failed == true && installed == null -> SignalKind.FAULT
        running || importing || ui.decision.testing -> SignalKind.CAUTION
        installed != null -> SignalKind.LOCAL
        else -> null
    }
    CollapsibleCard(
        "Decision model",
        when {
            running -> dl.text
            importing -> "Importing"
            installed != null -> "Installed · $installed MB"
            else -> "Not on this phone"
        },
        accent = halo,
        initiallyOpen = running || importing || halo == SignalKind.FAULT,
    ) {
        Text(
            "EmbeddingGemma 2 740M on MediaPipe Decision Maker. Agents reach it with the decide tool.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        if (installed == null && !running) {
            Text(
                "Not on this phone yet. Download it (about 485 MB, Apache-2.0) or import ${DecisionModels.FILE_NAME} from device storage.",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(InstrumentSpacing.md))
        } else if (installed != null) {
            Readout("Model file", "${DecisionModels.FILE_NAME}, $installed MB", valueColor = SignalKind.LOCAL.ink())
            Spacer(Modifier.height(InstrumentSpacing.md))
        }
        // A failed download is old news once a model is installed (#266 item 6).
        if (dl != null && (running || (dl.failed && installed == null))) {
            if (running) ProgressPill(dl.fraction, SignalKind.REMOTE)
            Text(dl.text, style = MaterialTheme.typography.bodySmall,
                color = if (dl.failed) cs.error else cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.sm, bottom = InstrumentSpacing.md))
        }
        if (importing) {
            ProgressPill(null, SignalKind.CAUTION)
            Spacer(Modifier.height(InstrumentSpacing.sm))
        }
        importLine?.let {
            Text(it.text, style = MaterialTheme.typography.bodySmall,
                color = if (it.failed) cs.error else cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.md))
        }
        if (ui.decision.testing) {
            ProgressPill(null, SignalKind.CAUTION)
            Spacer(Modifier.height(InstrumentSpacing.sm))
        }
        ui.decision.note?.let {
            Text("Try it: $it", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.md))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            if (running) PillButton("Cancel download", actions.onDecisionCancel)
            else if (installed == null) PillButton("Download", actions.onDecisionDownload, filled = true)
            if (installed == null) PillButton("Import file", actions.onDecisionImport)
            if (installed != null) {
                PillButton("Open Decide", actions.onOpenDecide, filled = true)
                PillButton("Try it", actions.onDecisionTry, enabled = !ui.decision.testing)
                var confirmDelete by remember { mutableStateOf(false) }
                PillButton("Delete model", { confirmDelete = true })
                if (confirmDelete) {
                    AlertDialog(
                        shape = RectangleShape,
                        onDismissRequest = { confirmDelete = false },
                        title = { Text("Delete the decision model?") },
                        text = { Text("This frees about $installed MB. The decide tool then says the model is not installed until you download or import it again.") },
                        confirmButton = {
                            TextButton(onClick = { confirmDelete = false; actions.onDecisionDelete() }) { Text("Delete", color = cs.error) }
                        },
                        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
                    )
                }
            }
        }
    }
}

@Composable
private fun NanoCard(status: NanoStatus, note: String?, onDownload: () -> Unit, onCheckAgain: () -> Unit) {
    val halo = when (status) {
        NanoStatus.Available -> SignalKind.LOCAL
        NanoStatus.Downloading, NanoStatus.Downloadable -> SignalKind.CAUTION
        NanoStatus.Unsupported -> SignalKind.FAULT
        is NanoStatus.CheckFailed -> SignalKind.FAULT
        NanoStatus.Checking -> SignalKind.CAUTION
    }
    // A download line replaces the status word while it runs; otherwise the one shared wording is used.
    val text = note ?: NanoStatusText.line(status)
    CollapsibleCard(
        "Gemini Nano", text, accent = halo,
        initiallyOpen = status == NanoStatus.Downloading,
    ) {
        Text("AICore, ML Kit Prompt API beta", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(InstrumentSpacing.md))
        Readout("Status", text, valueColor = halo.ink())
        if (status == NanoStatus.Downloading) { Spacer(Modifier.height(InstrumentSpacing.sm)); ProgressPill(null, SignalKind.CAUTION) }
        when {
            status == NanoStatus.Downloadable -> {
                Spacer(Modifier.height(InstrumentSpacing.md))
                PillButton("Download Gemini Nano", onDownload, filled = true)
            }
            NanoStatusText.retryable(status) -> {
                Spacer(Modifier.height(InstrumentSpacing.md))
                PillButton("Check again", onCheckAgain)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionCard(ui: SettingsUi, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    // Secret fields start empty and are never pre-filled with stored values.
    var baseUrl by remember(ui.settings.owuiBaseUrl) { mutableStateOf(ui.settings.owuiBaseUrl) }
    var cfId by remember { mutableStateOf("") }
    var cfSecret by remember { mutableStateOf("") }
    var owuiKey by remember { mutableStateOf("") }
    val allSaved = ui.savedSecrets.containsAll(listOf(SecretKey.CF_CLIENT_ID, SecretKey.CF_CLIENT_SECRET, SecretKey.OWUI_API_KEY))
    val paused = ui.settings.owuiPaused
    val accent = if (allSaved && !paused) SignalKind.REMOTE else SignalKind.CAUTION
    CollapsibleCard(
        "Open WebUI",
        when {
            paused -> "Paused"
            allSaved -> "Keys saved · through Cloudflare Access"
            else -> "Keys not saved"
        },
        accent = accent,
    ) {
        ToggleRow(
            "Pause Open WebUI",
            "Chat and the keyboard answer on the phone only and never wait for the server. Test connection still works.",
            paused, actions.onOwuiPaused,
        )
        Spacer(Modifier.height(InstrumentSpacing.lg))
        Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
            OutlinedTextField(
                baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(),
                label = { Text("Base URL") },
                placeholder = { Text(AppSettings.DEFAULT_OWUI_BASE_URL) },
                singleLine = true, shape = MaterialTheme.shapes.medium,
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            SecretField("CF-Access-Client-Id", cfId, SecretKey.CF_CLIENT_ID in ui.savedSecrets) { cfId = it }
            SecretField("CF-Access-Client-Secret", cfSecret, SecretKey.CF_CLIENT_SECRET in ui.savedSecrets) { cfSecret = it }
            SecretField("OWUI API key", owuiKey, SecretKey.OWUI_API_KEY in ui.savedSecrets) { owuiKey = it }
        }
        Spacer(Modifier.height(InstrumentSpacing.md))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            PillButton("Save", {
                actions.onSaveConnection(baseUrl, cfId, cfSecret, owuiKey)
                cfId = ""; cfSecret = ""; owuiKey = ""
            }, filled = true)
            PillButton("Test connection", actions.onTestConnection)
        }
        ui.testResult?.let {
            val ok = it == "Saved" || it.startsWith("HTTP 200")
            Row(Modifier.padding(top = InstrumentSpacing.md), verticalAlignment = Alignment.CenterVertically) {
                // Open WebUI is remote: ring when OK, ring + square on fault, idle ring while testing.
                Led(
                    signal = if (ok || it == "Testing...") null else dev.lattice.edge.ui.theme.SignalKind.FAULT,
                    route = if (!ok && it == "Testing...") dev.lattice.edge.ui.components.SignalRoute.IDLE else dev.lattice.edge.ui.components.SignalRoute.REMOTE,
                    busy = it == "Testing...", size = 8.dp,
                )
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
            }
        }
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Readout("Default model", ui.settings.owuiModel.ifBlank { "none, pick one in Chat" })
    }
}

/**
 * S2: the user's SearXNG address for web_search. Reading pages (fetch_url) needs no setup; searching needs
 * the user's own server, so nothing is searched through a service the user did not choose.
 */
@Composable
private fun WebSearchField(saved: String, onSave: (String) -> Unit) {
    var url by remember(saved) { mutableStateOf(saved) }
    val valid = url.isBlank() || url.trim().startsWith("https://")
    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
        Text("Web search", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(
            "Your own SearXNG server, used by web_search. Pages are read on the phone. Both ask first and are off in Private mode.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            url, { url = it }, Modifier.fillMaxWidth(),
            label = { Text("SearXNG address") },
            placeholder = { Text("https://search.example.com") },
            isError = !valid,
            supportingText = if (!valid) ({ Text("Must start with https://") }) else null,
            singleLine = true, shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        PillButton(if (saved.isNotBlank() && url.trim() == saved) "Saved" else "Save", { if (valid) onSave(url) }, filled = valid && url.trim() != saved)
    }
}

@Composable
private fun SecretField(label: String, value: String, isSaved: Boolean, onChange: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(if (isSaved) "saved (type to replace)" else "not set") },
        supportingText = if (isSaved && value.isEmpty()) ({ Text("Saved", color = SignalKind.LOCAL.ink()) }) else null,
        singleLine = true, shape = MaterialTheme.shapes.medium,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

private fun toUi(w: WorkInfo): DownloadUi {
    val done = w.progress.getLong(ModelDownloadWorker.KEY_DONE, -1)
    val total = w.progress.getLong(ModelDownloadWorker.KEY_TOTAL, -1)
    return when (w.state) {
        WorkInfo.State.RUNNING -> DownloadUi(
            running = true,
            fraction = if (done >= 0 && total > 0) done.toFloat() / total else null,
            text = if (done >= 0) "Downloading ${done / 1_000_000} MB" + (if (total > 0) " of ${total / 1_000_000} MB (${done * 100 / total}%)" else "") else "Downloading...",
        )
        WorkInfo.State.ENQUEUED -> DownloadUi(true, null, "Waiting for network...")
        WorkInfo.State.SUCCEEDED -> {
            val sha = w.outputData.getString(ModelDownloadWorker.KEY_SHA256)
            val pinned = w.outputData.getBoolean(ModelDownloadWorker.KEY_PINNED, false)
            val statusText = "Download complete · " + ModelVerificationDecision.label(pinned, sha)
            DownloadUi(false, 1f, statusText)
        }
        WorkInfo.State.FAILED -> {
            val errMsg = w.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: "unknown"
            DownloadUi(false, null, "Download failed: $errMsg", failed = true)
        }
        WorkInfo.State.CANCELLED -> DownloadUi(false, null, "Download cancelled")
        else -> DownloadUi(false, null, w.state.name)
    }
}


@Composable
private fun ModelSwitcherCard(
    choice: ModelChoice,
    modelError: String?,
    onSelect: (ModelChoice) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val options: List<ModelChoice> = listOf(
        ModelChoice.Auto,
        ModelChoice.Local(EngineId.NANO),
        ModelChoice.Local(EngineId.GEMMA),
        ModelChoice.Local(EngineId.GGUF),
    )
    val selected = if (choice is ModelChoice.Remote) ModelChoice.Auto else choice
    Panel(accent = if (modelError != null) SignalKind.FAULT else SignalKind.LOCAL) {
        Text("Active runtime", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text("Switching local engines releases prior native memory automatically.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(InstrumentSpacing.md))
        PillSegments(
            options = options,
            selected = selected,
            label = { c ->
                when (c) {
                    ModelChoice.Auto -> "Auto"
                    is ModelChoice.Local -> c.engine.short
                    is ModelChoice.Remote -> "OWUI"
                }
            },
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
        )
        if (modelError != null) {
            Spacer(Modifier.height(InstrumentSpacing.sm))
            Text(modelError, style = MaterialTheme.typography.bodySmall, color = cs.error)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GgufCard(gguf: GgufUi, importStatus: ImportStatus?, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    val ready = gguf.state.startsWith("Ready")
    val halo = when {
        gguf.state.startsWith("Load failed") || gguf.state.startsWith("Invalid") -> SignalKind.FAULT
        gguf.state.startsWith("Loading") -> SignalKind.CAUTION
        gguf.fileMb != null -> SignalKind.LOCAL
        else -> null
    }
    CollapsibleCard(
        "GGUF Local",
        if (gguf.fileMb == null) "No .gguf file" else listOfNotNull(gguf.state, gguf.fileName).joinToString(" · "),
        accent = halo,
        initiallyOpen = halo == SignalKind.FAULT,
    ) {
        Text("llama.cpp quantized weights (.gguf)", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(InstrumentSpacing.md))
        if (gguf.fileMb == null) {
            Text(
                "No .gguf model imported yet. Import a GGUF file from device storage.",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(InstrumentSpacing.md))
        } else {
            Readout("Model file", "${gguf.fileName ?: "model.gguf"} (${gguf.fileMb} MB)")
            gguf.contextTokens?.let { Readout("Context window", "$it tokens") }
            Readout("Engine", gguf.state, valueColor = if (ready) SignalKind.LOCAL.ink() else cs.onSurface)
            Spacer(Modifier.height(InstrumentSpacing.md))
        }
        importStatus?.let {
            Text(it.text, style = MaterialTheme.typography.bodySmall,
                color = if (it.failed) cs.error else cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.md))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            PillButton("Import .gguf", actions.onImportGguf, filled = true)
            if (gguf.fileMb != null) {
                PillButton("Load now", actions.onLoadGguf)
                PillButton("Delete model", actions.onDeleteGguf)
            }
        }
    }
}

/**
 * Read-aloud settings (#112). The provider applies everywhere, the overlay included. The neural
 * voice (#125) falls back to the system voice while it is not available or when it fails. Chatterbox
 * (#114) is a remote voice: it is not used in private mode, offline or for a reply that must stay on
 * the phone, and the neural voice, then the system voice, speak when it cannot. Its server settings
 * follow in their own card.
 */
@Composable
private fun VoiceCard(ui: SettingsUi, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    val s = ui.settings
    Panel {
        Text("Provider", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        PillSegments(
            TtsProvider.choices, s.ttsProvider,
            { if (it in ui.ttsProviders) it.label else "${it.label} (unavailable)" },
            // Always saved: an unavailable voice falls back to the system voice when it cannot speak, and a
            // tap that does nothing read as "Neural doesn't work".
            { actions.onTtsProvider(it) },
            Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Text(
            "The system and neural voices run on the phone, so text stays on it. Chatterbox sends the reply text " +
                "to your voice server. It is never used in private mode, offline, or for a reply built on screen " +
                "text or an image. When a voice cannot speak, the neural voice (once its model is imported) and then " +
                "the system voice take over.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        when (val n = ui.neuralStatus) {
            NeuralStatus.Missing -> {
                // #125: the neural voice needs a model file; the LiteRT-LM card's Import file puts it in models/tts/.
                Spacer(Modifier.height(InstrumentSpacing.xs))
                Text(
                    "To use the neural voice, import kokoro_int8_gpu_fp16.litertlm (or the lighter phonon_int8.litertlm) " +
                        "with Import file on the LiteRT-LM model card. It does not replace the chat model.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            is NeuralStatus.Failed -> {
                Spacer(Modifier.height(InstrumentSpacing.xs))
                Text(
                    "Neural voice failed (${n.reason}). The system voice speaks until the model file is imported again.",
                    style = MaterialTheme.typography.bodySmall, color = cs.error,
                )
            }
            is NeuralStatus.NotLoaded, is NeuralStatus.Loading, is NeuralStatus.Ready -> {
                Spacer(Modifier.height(InstrumentSpacing.xs))
                Text("Neural voice: ${n.label}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(InstrumentSpacing.md))
        ToggleRow(
            "Read replies aloud", "Speak each reply in Chat and the overlay sentence by sentence as it is written. Off by default.",
            s.ttsAutoSpeak, actions.onTtsAutoSpeak,
        )
        SpeechRateRow(s.ttsRate, actions.onTtsRate)
        if (s.ttsProvider == TtsProvider.CHATTERBOX) {
            Text(
                "Chatterbox ignores the speech rate; it applies when the neural or system voice speaks.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Text("On-device voice", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        TtsEngineRow(ui.ttsEngine, s.ttsEngine, actions.onTtsEngine)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            var open by remember { mutableStateOf(false) }
            val current = ui.voices.firstOrNull { it.name == s.ttsVoice }?.label
                ?: if (s.ttsVoice.isBlank()) "Default voice" else s.ttsVoice
            Box(Modifier.weight(1f)) {
                PillButton(current, { open = true }, Modifier.fillMaxWidth())
                DropdownMenu(open, { open = false }) {
                    DropdownMenuItem({ Text("Default voice") }, { open = false; actions.onTtsVoice("") })
                    ui.voices.forEach { v ->
                        DropdownMenuItem({ Text(v.label) }, { open = false; actions.onTtsVoice(v.name) })
                    }
                }
            }
            Spacer(Modifier.width(InstrumentSpacing.sm))
            PillButton("Test", actions.onTtsTest)
        }
        if (ui.voices.isEmpty()) {
            Spacer(Modifier.height(InstrumentSpacing.sm))
            Text(
                "No offline voices found. Install one in Android Settings > Text-to-speech.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
        }
    }
}

/**
 * Android TTS engine picker (#127): the system default, then each installed engine. Changing it
 * goes back to that engine's default voice and reloads the voice list.
 */
@Composable
private fun TtsEngineRow(active: ActiveTtsEngine?, saved: String, onEngine: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val defaultText = active?.defaultLabel?.takeIf { it.isNotBlank() }?.let { "System default ($it)" } ?: "System default"
    val current = when {
        saved.isBlank() || active?.fellBack == true -> defaultText
        else -> active?.engines?.firstOrNull { it.name == saved }?.label ?: saved
    }
    Box(Modifier.fillMaxWidth()) {
        PillButton("Engine: $current", { open = true }, Modifier.fillMaxWidth())
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(defaultText) }, { open = false; onEngine("") })
            active?.engines.orEmpty().forEach { e ->
                DropdownMenuItem({ Text(e.label) }, { open = false; onEngine(e.name) })
            }
        }
    }
    if (active?.fellBack == true) {
        Spacer(Modifier.height(InstrumentSpacing.xs))
        Text(
            "The saved engine is not installed; using the system default.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
    }
}

/**
 * Chatterbox server (#114): URL, speech and health paths (D1), voice by name with the server's list
 * when it loads and free text otherwise (D3), and the write-only API key. The Cloudflare service
 * token is the one shared with Open WebUI (D2), so it is only shown here as Saved / Missing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatterboxCard(ui: SettingsUi, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    val s = ui.settings
    var baseUrl by remember(s.chatterboxBaseUrl) { mutableStateOf(s.chatterboxBaseUrl) }
    var speechPath by remember(s.chatterboxSpeechPath) { mutableStateOf(s.chatterboxSpeechPath) }
    var healthPath by remember(s.chatterboxHealthPath) { mutableStateOf(s.chatterboxHealthPath) }
    var voiceName by remember(s.chatterboxVoiceName) { mutableStateOf(s.chatterboxVoiceName) }
    // Never pre-filled with the stored key.
    var apiKey by remember { mutableStateOf("") }
    val cfSaved = ui.savedSecrets.containsAll(listOf(SecretKey.CF_CLIENT_ID, SecretKey.CF_CLIENT_SECRET))
    val keySaved = SecretKey.CHATTERBOX_API_KEY in ui.savedSecrets
    val status = ui.chatterboxStatus
    val statusOk = status is ChatterboxCheck.Done && status.status.ok
    val halo = when {
        status !is ChatterboxCheck.Done -> if (cfSaved && keySaved) SignalKind.REMOTE else SignalKind.CAUTION
        statusOk -> SignalKind.LOCAL
        else -> SignalKind.FAULT
    }
    val fieldColors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor())
    Panel(accent = halo) {
        Text("Chatterbox TTS", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text("Self-hosted voice server, through Cloudflare Access", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        Text(
            "Choose Chatterbox as the provider above to use it. It speaks at its own pace; the speech rate applies only to the on-device voice.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(InstrumentSpacing.lg))
        Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
            OutlinedTextField(
                baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(),
                label = { Text("Server URL") },
                placeholder = { Text(ChatterboxConfig.DEFAULT_BASE_URL) },
                supportingText = if (baseUrl.isNotBlank() && !baseUrl.trim().startsWith("https://")) ({ Text("https only", color = cs.error) }) else null,
                singleLine = true, shape = MaterialTheme.shapes.medium, colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                speechPath, { speechPath = it }, Modifier.fillMaxWidth(),
                label = { Text("Speech path") },
                placeholder = { Text(ChatterboxConfig.DEFAULT_SPEECH_PATH) },
                singleLine = true, shape = MaterialTheme.shapes.medium, colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                healthPath, { healthPath = it }, Modifier.fillMaxWidth(),
                label = { Text("Health path") },
                placeholder = { Text(ChatterboxConfig.DEFAULT_HEALTH_PATH) },
                singleLine = true, shape = MaterialTheme.shapes.medium, colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    voiceName, { voiceName = it.take(ChatterboxSettings.MAX_VOICE_NAME) }, Modifier.weight(1f),
                    label = { Text("Voice name") },
                    placeholder = { Text("server default") },
                    supportingText = {
                        Text(
                            when {
                                ui.chatterboxVoices == null -> "Voice list not loaded; type a name or leave blank."
                                ui.chatterboxVoices.isEmpty() -> "The server lists no voices; type a name or leave blank."
                                else -> "${ui.chatterboxVoices.size} voices on the server."
                            },
                        )
                    },
                    singleLine = true, shape = MaterialTheme.shapes.medium, colors = fieldColors,
                )
                val names = ui.chatterboxVoices.orEmpty()
                if (names.isNotEmpty()) {
                    Spacer(Modifier.width(InstrumentSpacing.sm))
                    Box {
                        var open by remember { mutableStateOf(false) }
                        PillButton("Pick", { open = true })
                        DropdownMenu(open, { open = false }) {
                            DropdownMenuItem({ Text("Server default") }, { open = false; voiceName = "" })
                            names.forEach { n -> DropdownMenuItem({ Text(n) }, { open = false; voiceName = n }) }
                        }
                    }
                }
            }
            SecretField("Chatterbox API key", apiKey, keySaved) { apiKey = it }
        }
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Readout("CF service token", if (cfSaved) "Saved" else "Missing", valueColor = if (cfSaved) SignalKind.LOCAL.ink() else SignalKind.CAUTION.ink())
        Readout("API key", if (keySaved) "Saved" else "Missing", valueColor = if (keySaved) SignalKind.LOCAL.ink() else SignalKind.CAUTION.ink())
        Text(
            "The service token is the one Open WebUI uses; change it under Home server.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            PillButton("Save & Initialize", {
                actions.onSaveChatterbox(ChatterboxSettings(baseUrl, speechPath, healthPath, voiceName), apiKey)
                apiKey = ""
            }, filled = true)
            PillButton("Test connection", actions.onTestChatterbox)
            if (keySaved) PillButton("Clear API key", actions.onClearChatterboxKey)
        }
        status?.let {
            val checking = it is ChatterboxCheck.Checking
            val text = when (it) {
                ChatterboxCheck.Checking -> "Checking..."
                is ChatterboxCheck.Done -> it.status.label
            }
            Row(Modifier.padding(top = InstrumentSpacing.md), verticalAlignment = Alignment.CenterVertically) {
                // Chatterbox is remote: ring when OK, ring + square on fault, idle ring while checking.
                Led(
                    signal = if (statusOk || checking) null else dev.lattice.edge.ui.theme.SignalKind.FAULT,
                    route = if (!statusOk && checking) dev.lattice.edge.ui.components.SignalRoute.IDLE else dev.lattice.edge.ui.components.SignalRoute.REMOTE,
                    busy = checking, size = 8.dp,
                )
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Text(text, style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
            }
        }
    }
}

/** Speech rate slider, 0.5x to 2x in 0.1 steps; saved when the drag ends. */
@Composable
private fun SpeechRateRow(rate: Float, onRate: (Float) -> Unit) {
    var value by remember(rate) { mutableStateOf(rate) }
    val shown = (value * 10).roundToInt() / 10f
    Column(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.md)) {
        Text("Speech rate: ${shown}x", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        if (isColdOccult()) {
            ColdOccultSlider(
                value = value,
                onValueChange = { value = it },
                onValueChangeFinished = { val r = (value * 10).roundToInt() / 10f; if (r != rate) onRate(r) },
                valueRange = TtsPrefs.MIN_RATE..TtsPrefs.MAX_RATE,
                steps = 14,
            )
        } else {
            Slider(
                value = value,
                onValueChange = { value = it },
                onValueChangeFinished = { val r = (value * 10).roundToInt() / 10f; if (r != rate) onRate(r) },
                valueRange = TtsPrefs.MIN_RATE..TtsPrefs.MAX_RATE,
                steps = 14,
            )
        }
    }
}

/** App-wide sampling defaults (#52); each chat can override them from Chat settings. */
@Composable
private fun GenerationDefaultsCard(defaults: GenerationOptions, onSave: (GenerationOptions) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Panel {
        Text("Default sampling: ${defaults.summary()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Text("Each chat can override these from Chat settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(InstrumentSpacing.md))
        PillButton("Edit defaults", { editing = true })
    }
    if (editing) {
        GenerationOptionsDialog(
            title = "Default sampling",
            initial = defaults,
            onDismiss = { editing = false },
            onSave = { onSave(it); editing = false },
        )
    }
}

/** The app's label, or its package when it is not installed. */
/** True only for a debuggable build; the private lab activities exist in the debug source set. */
private fun Context.isDebuggable(): Boolean =
    (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

/** Starts a debug-only lab activity by its class name, without a compile-time dependency on src/debug. */
private fun Context.startLabActivity(className: String): Boolean =
    runCatching { startActivity(Intent().setClassName(packageName, className)) }.isSuccess

private fun appLabel(ctx: Context, hostPackage: String): String =
    runCatching {
        ctx.packageManager.getApplicationInfo(hostPackage, 0).loadLabel(ctx.packageManager).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: hostPackage

/**
 * The import line for one of [cards] (#266 item 3): the owned status when the importer gave one, else the
 * bare text sorted by the old substring rule (fixtures), with the old failure colours.
 */
private fun SettingsUi.importFor(vararg cards: ImportCard): ImportStatus? {
    val line = importOwned ?: importStatus?.let {
        ImportStatus(ImportStatus.legacyCard(it), it, failed = it.startsWith("Import failed") || it.startsWith("GGUF import failed"))
    }
    return line?.takeIf { it.card in cards }
}
