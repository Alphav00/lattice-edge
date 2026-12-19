package dev.lattice.edge

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dev.lattice.edge.chat.ChatMemory
import dev.lattice.edge.chat.ChatReactions
import dev.lattice.edge.chat.ChatRepository
import dev.lattice.edge.context.PrivacyState
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.memory.AicoreMemoryEmbedder
import dev.lattice.edge.data.memory.MemorySearchIndex
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.data.memory.WikiPages
import dev.lattice.edge.data.ScratchPad
import dev.lattice.edge.data.PersistentOwuiChatStore
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.data.SecretStore
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.debug.DebugStreamCollector
import dev.lattice.edge.debug.DebugStore
import dev.lattice.edge.debug.ExitReasons
import dev.lattice.edge.debug.JournalStore
import dev.lattice.edge.decision.DecisionService
import dev.lattice.edge.download.ModelImporter
import dev.lattice.edge.dream.DreamLease
import dev.lattice.edge.dream.DreamRunner
import dev.lattice.edge.dream.DreamWorker
import dev.lattice.edge.dream.RoomDreamStore
import dev.lattice.edge.engine.EngineBenchmarker
import dev.lattice.edge.engine.EngineCoordinator
import dev.lattice.edge.engine.EngineLlmSession
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.GgufEngine
import dev.lattice.edge.engine.LiteRtModels
import dev.lattice.edge.engine.MemoryBudget
import dev.lattice.edge.engine.LitertlmSwitcher
import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.engine.NanoEngine
import dev.lattice.edge.engine.NanoPolicy
import dev.lattice.edge.engine.OwuiConfig
import dev.lattice.edge.engine.OwuiEngine
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.toCloudRule
import dev.lattice.edge.mcp.CompositeToolRunner
import dev.lattice.edge.mcp.McpClient
import dev.lattice.edge.mcp.McpRegistry
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.net.AndroidNetworkMonitor
import dev.lattice.edge.router.AegisLocalRouter
import dev.lattice.edge.router.Router
import dev.lattice.edge.screen.ScreenDenyList
import dev.lattice.edge.tools.AndroidToolRunner
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tts.ChatterboxClient
import dev.lattice.edge.tts.AUDIO_BUSY
import dev.lattice.edge.tts.ChatterboxConfig
import dev.lattice.edge.tts.PlaybackState
import dev.lattice.edge.tts.SpeechController
import dev.lattice.edge.tts.TtsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.io.File

/** Manual dependency graph; one instance per process (see [LatticeApp]). */
class AppGraph(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db = AppDatabase.build(app)
    val imeDb = ImeDatabase.get(app)
    val settings = SettingsRepository(app)
    val secrets = SecretStore(app)
    val owuiChatStore = PersistentOwuiChatStore(app)

    /** Debug panel events (#61): persisted, so they are still there after a crash. */
    private val debugStore = DebugStore(app)
    /** The same events, kept for days in a folder `adb pull` can reach (scripts/pull-journal.ps1). */
    val journal = JournalStore(app, session = java.lang.Long.toString(System.currentTimeMillis(), 36))
    val debugLog = DebugLog(initial = debugStore.load(), persist = debugStore::save, sink = journal::append)

    @Volatile private var sendPhoneToolsCached = false
    @Volatile private var currentSessionIdCached = 0L
    /** Settings default overridden by the current chat's values (#52); read by every engine. */
    @Volatile private var genOptionsCached = GenerationOptions()
    /** Settings' identity line, read by the on-device engines for each reply; blank means none. */
    @Volatile private var identityLineCached = LocalPrompt.DEFAULT_IDENTITY

    /** The sampling options every engine currently uses (the keyboard's own Open WebUI engine reads this). */
    fun currentGenOptions(): GenerationOptions = genOptionsCached

    private fun activeSessionId(): String =
        currentSessionIdCached.takeIf { it > 0L }?.toString() ?: "default"

    /** Chat always wins the model over a dream (brief F2): every chat path calls it before routing. */
    val dreamLease = DreamLease()

    val broker = ConfirmationBroker()

    val memoryStore = MemoryStoreRepository(db, broker)

    /** The on-device decision model (MediaPipe Decision Maker) behind the decide tool. */
    val decisions = DecisionService(
        app,
        File(app.filesDir, "models"),
        appScope,
        privateMode = { settings.snapshot().privateMode },
    )
    val toolRunner = AndroidToolRunner(
        ctx = app,
        notes = db.noteDao(),
        broker = broker,
        sessionIdProvider = ::activeSessionId,
        // Notes the model saves while Private mode is on are private (read fresh for every call).
        privateMode = { settings.snapshot().privateMode },
        decide = decisions::run,
        frame = decisions::frameTool,
    )

    /** The user's MCP servers (Settings > Connections); local tools stay on the phone. */
    val mcpRegistry = McpRegistry(
        settings = settings,
        secrets = secrets,
        broker = broker,
        scope = appScope,
        client = McpClient(),
        sessionIdProvider = ::activeSessionId,
    )
    /** Every tool call: local tools to [toolRunner], qualified MCP tools (slug__tool) to [mcpRegistry]. */
    val compositeToolRunner = CompositeToolRunner(
        toolRunner, mcpRegistry, sessionIdProvider = ::activeSessionId,
        onCall = { name, argChars, ms, outcome ->
            debugLog.add("tool_call", detail = "$name args=$argChars $outcome", durationMs = ms)
        },
    )
    /** Opt-in debug stream: sends new activity-log lines to the chosen MCP write tool every 5 s. */
    val debugCollector = DebugStreamCollector(
        debugLog = debugLog,
        registry = mcpRegistry,
        settings = settings,
        scope = appScope,
        notify = { message ->
            Handler(Looper.getMainLooper()).post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        },
    )

    /** Where imported and downloaded models live. */
    val modelsDir = File(app.filesDir, "models")

    /** The active .litertlm file (#113): the configured path if it exists, else legacy gemma.litertlm. */
    suspend fun activeLitertlmFile(): File =
        LiteRtModels.resolveOrLegacy(runCatching { settings.snapshot().litertlmModelPath }.getOrDefault(""), modelsDir)

    val nano = NanoEngine(
        policyProvider = { NanoPolicy(defaultSystem = identityLineCached) },
        optionsProvider = { genOptionsCached },
        // #265: a failed AICore check goes to the Debug log as its type and a short message.
        onCheckFailed = { reason -> debugLog.add("nano_check", EngineId.NANO.name, detail = reason) },
    )
    // Explicit types: the beforeLoad lambdas read [coordinator], which is built from gemma and gguf.
    val gemma: GemmaEngine = GemmaEngine(
        GemmaEngine.Runtime(
            modelFile = { activeLitertlmFile() },
            cacheDir = app.cacheDir.absolutePath,
            nativeLibraryDir = app.applicationInfo.nativeLibraryDir,
            backend = { settings.snapshot().backend },
            speculative = { settings.snapshot().gemmaSpeculative },
            beforeLoad = { coordinator.prepareFor(EngineId.GEMMA) },
            // NPU init failures are remembered per model file and system build (#146).
            npuFailedKey = { settings.gemmaNpuFailedKey() },
            setNpuFailedKey = { settings.setGemmaNpuFailedKey(it) },
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
        ),
        compositeToolRunner,
        optionsProvider = { genOptionsCached },
        identityProvider = { identityLineCached },
    )
    val gguf: GgufEngine = GgufEngine(
        app, settings,
        optionsProvider = { genOptionsCached },
        beforeLoad = { coordinator.prepareFor(EngineId.GGUF) },
        identityProvider = { identityLineCached },
    )
    val coordinator: EngineCoordinator = EngineCoordinator(
        gemma, gguf,
        // Keep a small LiteRT-LM and a GGUF loaded side by side when memory allows.
        fitsAlongside = { id -> heavyFits(id) },
        note = { line -> debugLog.add("memory", detail = line) },
    )

    /** The load time of [engineName]'s latest turn (#144 loadMs), or null when it did not load. */
    fun engineLoadMs(engineName: String): Long? = when (engineName) {
        EngineId.GEMMA.name -> gemma.lastLoadMs
        EngineId.GGUF.name -> gguf.lastLoadMs
        else -> null
    }

    /** True when the [id] engine's model file fits in memory next to what is loaded now ([MemoryBudget]). */
    private suspend fun heavyFits(id: EngineId): Boolean {
        val (file, ctxTokens) = when (id) {
            EngineId.GEMMA -> gemma.activeModelFile() to gemma.contextTokens
            EngineId.GGUF -> {
                gguf.prepareContextWindow()
                gguf.activeModelFile() to gguf.contextTokens
            }
            else -> return false
        }
        val am = app.getSystemService(ActivityManager::class.java) ?: return false
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        if (mi.lowMemory) return false
        return MemoryBudget.fitsAlongside(file.length(), ctxTokens, mi.availMem, mi.totalMem, mi.threshold)
    }
    /** Model picks on the LiteRT-LM card (#263), run in [appScope]. */
    val litertlmSwitcher = LitertlmSwitcher(appScope, gemma, settings, modelsDir, ::activeLitertlmFile)

    /** The Benchmark button (#144): times LiteRT-LM, then GGUF, through the card's one-task gate. */
    val benchmarker = EngineBenchmarker(
        exclusive = litertlmSwitcher::exclusive,
        engines = listOf(
            EngineBenchmarker.Target(
                label = "LiteRT-LM", logName = EngineId.GEMMA.name,
                backend = { settings.snapshot().backend.name.lowercase() },
                modelFile = { gemma.activeModelFile().name },
                run = { gemma.benchmark() },
            ),
            EngineBenchmarker.Target(
                label = "GGUF", logName = EngineId.GGUF.name,
                backend = { "cpu" },
                modelFile = { gguf.activeModelFile().name },
                run = { gguf.benchmark() },
            ),
        ),
        log = { engine, detail -> debugLog.add("bench", engine, detail = detail) },
    )
    val owui = OwuiEngine(
        configProvider = ::owuiConfig,
        toolRunner = compositeToolRunner,
        sendPhoneToolsToOwui = { sendPhoneToolsCached },
        sessionIdProvider = ::activeSessionId,
        chatStore = owuiChatStore,
        optionsProvider = { genOptionsCached },
    )

    init {
        settings.flow.onEach {
            sendPhoneToolsCached = it.sendPhoneToolsToOwui
            currentSessionIdCached = it.currentSessionId
            genOptionsCached = it.genDefaults.overriddenBy(it.chatGenOptions[it.currentSessionId])
            identityLineCached = it.identityLine
        }.launchIn(appScope)

        // A path change alone only re-checks the model; releasing here would unload a model that a
        // switch (#263) has just loaded under Auto (PR 264 M1). A choice change still releases.
        var lastChoice: ModelChoice? = null
        settings.flow
            .map { Triple(it.choice, it.ggufModelPath, it.litertlmModelPath) }
            .distinctUntilChanged()
            .onEach { (choice, _, _) ->
                if (choice != lastChoice) coordinator.onChoiceChanged(choice) else coordinator.onPathChanged(choice)
                lastChoice = choice
            }
            .launchIn(appScope)
    }

    val network = AndroidNetworkMonitor(app)
    val router = Router(
        engines = mapOf(
            EngineId.NANO to nano,
            EngineId.GEMMA to gemma,
            EngineId.GGUF to gguf,
            EngineId.OWUI to owui,
        ),
        network = network,
        tools = LocalTools.specs,
        extraTools = { mcpRegistry.availableTools() },
        probeDispatcher = kotlinx.coroutines.Dispatchers.IO,
        onProbe = { engine, ms, timedOut ->
            debugLog.add("route_wait", engine.name, durationMs = ms, detail = if (timedOut) "timeout, skipped 60 s" else "slow")
        },
        onLateFailure = { engine, msg -> debugLog.add("error", engine.name, detail = "after hand-over: " + msg.take(80)) },
        gemmaSupportsTools = { LiteRtModels.supportsTools(activeLitertlmFile().name) },
    )

    /** Reply chips and drafts for other apps' chats (Phase 1), on LiteRT-LM only. Nothing calls it yet. */
    val aegis = AegisLocalRouter(
        session = EngineLlmSession(gemma, load = gemma::load, scope = appScope),
        privacy = ::privacyState,
        scope = appScope,
        dispatcher = Dispatchers.Default,
    )

    /** The stored privacy rules, read fresh. A failed read gives an unloaded never-AI list, which refuses every app. */
    private suspend fun privacyState(): PrivacyState = try {
        val s = settings.snapshot()
        val dao = imeDb.dao()
        PrivacyState(
            neverAi = dao.neverAi().toSet(),
            ownPackage = app.packageName,
            denyList = s.screenDenyList?.let { ScreenDenyList.parse(it) } ?: ScreenDenyList.DEFAULT,
            rules = dao.cloudRules().map { it.toCloudRule() },
            privateMode = s.privateMode,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        debugLog.add("error", detail = "privacy rules not read: " + e.javaClass.simpleName)
        PrivacyState(neverAi = null, ownPackage = app.packageName, privateMode = true)
    }

    init {
        // Memory pressure: keep only the heavy engine used last, so a second model kept alongside
        // (MemoryBudget) never gets the app killed.
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            @Suppress("DEPRECATION")
            override fun onTrimMemory(level: Int) {
                // Running low or critical while visible, or the process is in the background LRU list.
                // UI_HIDDEN alone does not shed: the keyboard may still be using both engines.
                val pressure = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                if (pressure) appScope.launch { coordinator.shedExtra(); speech.trimNeural() }
            }
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                appScope.launch { coordinator.shedExtra(); speech.trimNeural() }
            }
        })
    }

    init {
        // How the process ended last time: native crash, ANR, low-memory kill.
        journal.start()
        ExitReasons.record(app, debugLog)
        // Engine load states (loading, "Ready on GPU", load failures). Download
        // progress lines carry a percent sign and would flood the list, so they are skipped.
        gemma.state.drop(1).filter { '%' !in it }.onEach { debugLog.add("engine_state", EngineId.GEMMA.name, detail = it) }.launchIn(appScope)
        gguf.state.drop(1).filter { '%' !in it }.onEach { debugLog.add("engine_state", EngineId.GGUF.name, detail = it) }.launchIn(appScope)
    }

    /** Emoji reactions on replies and the emoji lexicon (Memory > Reactions). */
    val reactions = ChatReactions(db.messageReactionDao(), memoryStore, settings, debugLog)

    /** Memory > Scratch pad (the notes table) and the Pin effect. */
    val scratchPad = ScratchPad(
        db.noteDao(), privateMode = { settings.snapshot().privateMode }, debugLog = debugLog,
        sourceMessage = { db.messageDao().get(it) },
    )

    init {
        // The dream cutoff watermark, written once at the first start after the v7 upgrade.
        appScope.launch { runCatching { settings.ensureDreamCutoff { db.messageDao().maxId() } } }
    }

    /** Memory > Wiki: pages in the Memory Store's `wiki` namespace, written only by Chi. */
    val wiki = WikiPages(memoryStore)

    /** Semantic search for the chat memory block: vectors in a cache file, the phone's own embedding model. */
    val memorySearch = MemorySearchIndex(File(app.filesDir, "memory-vectors.bin"), AicoreMemoryEmbedder(), appScope, debugLog)

    val chat = ChatRepository(
        db.messageDao(), db.sessionDao(), router, settings, debugLog,
        gemmaOnCpuFallback = { gemma.onCpuFallback },
        dreamLease = dreamLease,
        loadMsOf = ::engineLoadMs,
        frameJson = { decisions.frameJson() },
        mcpServerOf = mcpRegistry::serverNameOf,
        memory = ChatMemory(
            records = { memoryStore.list() }, debugLog = debugLog, reactions = { reactions.turnContext() },
            privateNotes = { db.noteDao().livePrivateTexts() },
            relevance = { all, question, now -> memorySearch.relevance(all, question, now) },
        ),
    )
    /** Open WebUI for dreams only: no phone tools, no Open WebUI chat record (runs under OwuiEphemeral). */
    val dreamOwui = OwuiEngine(configProvider = ::owuiConfig, toolRunner = null, optionsProvider = { genOptionsCached })
    val dreamStore = RoomDreamStore(db, records = { memoryStore.list(includeTombstones = true) }, cutoff = { settings.dreamCutoffMessageId() })
    val dreamRunner = DreamRunner(dreamStore)

    init {
        // Nightly dreaming follows Settings > Learning (scheduled, updated or cancelled on each change).
        settings.dreamFlow
            .map { it.copy(prompt = "", maxProposals = 0, maxPasses = 0, maxMinutes = 0, journalDays = 0, nightlySince = 0) }
            .distinctUntilChanged()
            .onEach { runCatching { DreamWorker.schedule(app, it) } }
            .launchIn(appScope)
    }

    // Explicit type: the lambda reads [speech], which is built below.
    val importer: ModelImporter = ModelImporter(
        app, gemma, gguf, settings, appScope,
        onNeuralVoiceImported = { speech.refreshNeural() },
        onDecisionModelImported = { decisions.modelChanged() },
    )

    /** Chatterbox TTS server (#114) behind Cloudflare Access; fails closed in private mode. */
    val chatterbox = ChatterboxClient(configProvider = ::chatterboxConfig, network = network)

    /** The one text-to-speech owner (#112), shared by Chat and the overlay. */
    val speech = SpeechController(
        app, settings, network, appScope,
        turnRunning = { chat.streaming.value != null },
        chatterbox = chatterbox,
        chatterboxSession = { block -> withContext(readChatterboxSecrets()) { block() } },
        // Why a reply fell back to the on-device voice, or how soon Chatterbox spoke (no text).
        onRemoteOutcome = { o -> debugLog.add(o.debugKind, o.provider.label, o.durationMs, o.debugDetail) },
        onSilenced = { why -> debugLog.add("tts_stop", detail = why) },
    )

    init {
        // A new turn (app, notification, overlay or Hub) stops any reply still being read aloud: done in
        // SpeechController.sendSpoken before the turn starts. Not here on the stream starting, which ran after
        // the turn had begun following and so silenced every read-aloud reply (2026-12-13).
        // A reply that could not be read aloud (no text: "Audio is busy" is the player's own words, any
        // other reason is only counted), so a silent Val shows up in the Debug panel.
        speech.state.filterIsInstance<PlaybackState.Error>()
            .onEach { e -> debugLog.add("tts_error", detail = if (e.message == AUDIO_BUSY) AUDIO_BUSY else "playback failed") }
            .launchIn(appScope)
        // The neural voice's load state (#125): loading, ready on GPU or CPU, or why it failed (no text).
        speech.neuralStatus.drop(1).onEach { debugLog.add("tts_neural", TtsProvider.NEURAL.label, detail = it.label) }
            .launchIn(appScope)
    }

    suspend fun owuiConfig(): OwuiConfig {
        val s = settings.snapshot()
        return OwuiConfig(
            baseUrl = s.owuiBaseUrl.trim(),
            cfClientId = secrets.get(SecretKey.CF_CLIENT_ID),
            cfClientSecret = secrets.get(SecretKey.CF_CLIENT_SECRET),
            apiKey = secrets.get(SecretKey.OWUI_API_KEY),
            model = s.owuiModel,
        )
    }

    /**
     * Chatterbox config, read fresh for every call (settings, so private mode is always current).
     * The secrets are read fresh too, except inside a speech chunk, where [readChatterboxSecrets] has
     * pinned them once for all its requests. The Cloudflare service token is the one shared with
     * Open WebUI (D2); private mode is passed in so the client builds no request at all.
     */
    suspend fun chatterboxConfig(): ChatterboxConfig {
        val s = settings.snapshot()
        val cb = s.chatterbox
        val sec = currentCoroutineContext()[ChatterboxSecrets] ?: readChatterboxSecrets()
        return ChatterboxConfig(
            baseUrl = cb.baseUrl,
            speechPath = cb.speechPath,
            healthPath = cb.healthPath,
            cfClientId = sec.cfClientId,
            cfClientSecret = sec.cfClientSecret,
            apiKey = sec.apiKey,
            privateMode = s.privateMode,
        )
    }

    private suspend fun readChatterboxSecrets() = ChatterboxSecrets(
        cfClientId = secrets.get(SecretKey.CF_CLIENT_ID),
        cfClientSecret = secrets.get(SecretKey.CF_CLIENT_SECRET),
        apiKey = secrets.get(SecretKey.CHATTERBOX_API_KEY),
    )
}

/** Chatterbox secrets read once for one speech chunk, carried in its coroutine context. Never log. */
private class ChatterboxSecrets(
    val cfClientId: String,
    val cfClientSecret: String,
    val apiKey: String,
) : AbstractCoroutineContextElement(ChatterboxSecrets) {
    companion object Key : CoroutineContext.Key<ChatterboxSecrets>

    override fun toString(): String = "ChatterboxSecrets(<redacted>)"
}
