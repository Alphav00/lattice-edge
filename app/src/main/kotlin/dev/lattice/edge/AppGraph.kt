package dev.lattice.edge

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dev.lattice.edge.chat.ChatMemory
import dev.lattice.edge.chat.ChatReactions
import dev.lattice.edge.chat.ChatRepository
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.RetiredSettings
import dev.lattice.edge.data.memory.AicoreMemoryEmbedder
import dev.lattice.edge.data.memory.MemorySearchIndex
import dev.lattice.edge.dream.BackgroundModel
import dev.lattice.edge.dream.LiveMemoryFormer
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.data.memory.WikiPages
import dev.lattice.edge.data.ScratchPad
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.data.SecretStore
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.debug.DebugStreamCollector
import dev.lattice.edge.debug.DebugStore
import dev.lattice.edge.debug.ExitReasons
import dev.lattice.edge.debug.guardedLoop
import dev.lattice.edge.debug.JournalStore
import dev.lattice.edge.decision.DecideReason
import dev.lattice.edge.decision.DecisionService
import dev.lattice.edge.download.ModelImporter
import dev.lattice.edge.dream.DreamLease
import dev.lattice.edge.dream.DreamRunner
import dev.lattice.edge.dream.DreamWorker
import dev.lattice.edge.dream.RoomDreamStore
import dev.lattice.edge.engine.ContextCompressor
import dev.lattice.edge.engine.ContextPrune
import dev.lattice.edge.engine.EngineBenchmarker
import dev.lattice.edge.engine.EngineCoordinator
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.GgufEngine
import dev.lattice.edge.engine.LiteRtModels
import dev.lattice.edge.engine.MemoryAdmission
import dev.lattice.edge.engine.MemoryBudget
import dev.lattice.edge.engine.LitertlmSwitcher
import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.engine.NanoEngine
import dev.lattice.edge.engine.NanoPolicy
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.mcp.CompositeToolRunner
import dev.lattice.edge.mcp.McpClient
import dev.lattice.edge.mcp.McpRegistry
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.net.AndroidNetworkMonitor
import dev.lattice.edge.net.CfAccess
import dev.lattice.edge.net.OpenAiCompatChatTransport
import dev.lattice.edge.net.OpenAiCompatEndpointConfig
import dev.lattice.edge.net.OutboundChatConfirmationPolicy
import dev.lattice.edge.net.SecretHandleResolver
import dev.lattice.edge.net.SecretStoreHandleResolver
import dev.lattice.edge.net.ToolsBrokerConfirmationPrompt
import dev.lattice.edge.net.WebFetch
import dev.lattice.edge.net.WebSearchAccess
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.ToolOffer
import dev.lattice.edge.screen.PictureLease
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenPicture
import dev.lattice.edge.screen.UserConfirmationPrompt
import dev.lattice.edge.tools.AndroidToolRunner
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tts.AUDIO_BUSY
import dev.lattice.edge.tts.PlaybackState
import dev.lattice.edge.tts.SpeechController
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.ui.theme.ThermalMonitor
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Manual dependency graph; one instance per process (see [LatticeApp]). */
private const val CHAT_PHOTO_TIMEOUT_MS = 25_000L
private const val CHAT_PHOTO_MAX_TOKENS = 300
private const val CHAT_PHOTO_PROMPT =
    "Describe this photo for someone who cannot see it: the main objects, people, any readable text, colours and setting. Be factual and specific."

class AppGraph(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db = AppDatabase.build(app)
    val imeDb = ImeDatabase.get(app)
    val settings = SettingsRepository(app)
    val privacyWarnings by lazy { PrivacyWarnings(this) }
    val secrets = SecretStore(app)

    /** Debug panel events (#61): persisted, so they are still there after a crash. */
    private val debugStore = DebugStore(app)
    /** The same events, kept for days in a folder `adb pull` can reach (scripts/pull-journal.ps1). */
    val journal = JournalStore(app, session = java.lang.Long.toString(System.currentTimeMillis(), 36))
    // The saved events are read on the store's thread (hardening H2), not here on the main thread.
    val debugLog = DebugLog(persist = debugStore::save, sink = journal::append).also { debugStore.loadInto(it) }

    @Volatile private var currentSessionIdCached = 0L
    /** Settings default overridden by the current chat's values (#52); read by every engine. */
    @Volatile private var genOptionsCached = GenerationOptions()
    /** Settings' identity line, read by the on-device engines for each reply; blank means none. */
    @Volatile private var identityLineCached = LocalPrompt.DEFAULT_IDENTITY

    /** The sampling options every engine currently uses (the keyboard's own engines read this). */
    fun currentGenOptions(): GenerationOptions = genOptionsCached

    private fun activeSessionId(): String =
        currentSessionIdCached.takeIf { it > 0L }?.toString() ?: "default"

    /** Chat always wins the model over a dream (brief F2): every chat path calls it before routing. */
    val dreamLease = DreamLease()

    val broker = ConfirmationBroker()

    /** Canonical `:app` adapter resolving API keys by opaque handle from [SecretStore]. */
    val secretHandleResolver: SecretHandleResolver = SecretStoreHandleResolver(secrets)

    /** Canonical `:app` adapter bridging outbound chat confirmation to [broker] (`sha256_12` only). */
    val outboundChatConfirmationPrompt: UserConfirmationPrompt = ToolsBrokerConfirmationPrompt(
        broker = broker,
        sessionIdProvider = ::activeSessionId,
    )

    /** Factory creating a fail-closed [OpenAiCompatChatTransport] wired to canonical `:app` adapters. */
    fun openAiCompatChatTransport(
        config: OpenAiCompatEndpointConfig,
        connector: McpConnectorTarget = McpConnectorTarget.VERCEL_MCP,
        privateMode: Boolean = false,
        neverAiPackages: Set<String> = emptySet(),
    ): OpenAiCompatChatTransport = OpenAiCompatChatTransport(
        config = config,
        secretResolver = secretHandleResolver,
        confirmationPolicy = OutboundChatConfirmationPolicy(
            connector = connector,
            privateMode = privateMode,
            neverAiPackages = neverAiPackages,
            prompt = outboundChatConfirmationPrompt,
        ),
    )

    val memoryStore = MemoryStoreRepository(db, broker)

    /** The on-device decision model (MediaPipe Decision Maker) behind the decide tool. */
    val decisions = DecisionService(
        app,
        File(app.filesDir, "models"),
        appScope,
        privateMode = { settings.snapshot().privateMode },
        // The Decide screen's reason line: the on-device background model, after the answer is shown.
        explain = { prompt, maxTokens -> backgroundModel.run(prompt, maxTokens, "decide")?.text },
        describePhoto = { jpeg -> describeDecidePhoto(jpeg) },
    )
    init { dev.lattice.edge.tools.AlwaysAllow.init(app) }
    val toolRunner = AndroidToolRunner(
        ctx = app,
        notes = db.noteDao(),
        broker = broker,
        sessionIdProvider = ::activeSessionId,
        // Notes the model saves while Private mode is on are private (read fresh for every call).
        privateMode = { settings.snapshot().privateMode },
        decide = decisions::run,
        frame = decisions::frameTool,
        runnerStatus = { threadId -> inspectRunnerStatus(threadId) },
        boardSummary = { threadId -> inspectBoardSummary(threadId) },
        graphInspect = { graphJson -> inspectRunnerGraph(graphJson) },
        fetchUrl = { url -> webFetch.fetchUrl(url) },
        webSearch = { query -> searchOnSearxng(query) },
    )

    private suspend fun inspectRunnerStatus(threadId: String): String = withContext(Dispatchers.IO) {
        val dir = File(app.filesDir, "runner")
        if (!dir.isDirectory) return@withContext "runner_status: thread=$threadId status=EMPTY records=0 (no runner directory yet)"
        val store = dev.lattice.edge.runner.FileCheckpointStore(dir)
        val records = try {
            store.read(threadId)
        } catch (e: Exception) {
            return@withContext "runner_status: thread=$threadId status=CORRUPT error=${e.message ?: e.javaClass.simpleName}"
        }
        if (records.isEmpty()) return@withContext "runner_status: thread=$threadId status=EMPTY records=0"
        val verifyError = dev.lattice.edge.runner.LogVerifier.verify(records)
        val last = records.last()
        val head12 = last.hash.take(12)
        if (verifyError != null) {
            "runner_status: thread=$threadId status=INVALID records=${records.size} head=$head12 error=$verifyError"
        } else {
            "runner_status: thread=$threadId status=OK records=${records.size} lastNode=${last.nodeId} lastState=${last.state.name} head=$head12"
        }
    }

    private suspend fun inspectBoardSummary(threadId: String): String = withContext(Dispatchers.IO) {
        val dir = File(app.filesDir, "runner")
        if (!dir.isDirectory) return@withContext "board_summary: thread=$threadId status=EMPTY (no runner directory yet)"
        val store = dev.lattice.edge.runner.FileCheckpointStore(dir)
        val records = try {
            store.read(threadId)
        } catch (e: Exception) {
            return@withContext "board_summary: thread=$threadId status=CORRUPT error=${e.message ?: e.javaClass.simpleName}"
        }
        if (records.isEmpty()) return@withContext "board_summary: thread=$threadId status=EMPTY records=0"
        val verifyError = dev.lattice.edge.runner.LogVerifier.verify(records)
        val counts = records.groupingBy { it.state.name }.eachCount().entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value}" }
        val nodes = records.map { it.nodeId }.distinct().size
        val last = records.last()
        if (verifyError != null) {
            "board_summary: thread=$threadId status=INVALID records=${records.size} distinctNodes=$nodes states=[$counts] error=$verifyError"
        } else {
            "board_summary: thread=$threadId status=OK records=${records.size} distinctNodes=$nodes states=[$counts] head=${last.hash.take(12)}"
        }
    }

    private fun inspectRunnerGraph(graphJson: String): String {
        val raw = graphJson.trim()
        if (raw.isEmpty() || raw == "{}") {
            return "graph_inspect: REFUSED code=EMPTY_GRAPH message=Provide a lattice-runner/graph@1 JSON document."
        }
        val loaded = dev.lattice.edge.runner.GraphLoader.load(raw)
        val graph = loaded.graph ?: return "graph_inspect: REFUSED problems=" +
            loaded.problems.joinToString("; ") { "${it.code.name}: ${it.message}" }
        val problems = dev.lattice.edge.runner.GraphValidator.validate(graph, dev.lattice.edge.runner.HostProfile.PIXEL)
        val status = if (problems.isEmpty()) "VALID" else "INVALID"
        val detail = if (problems.isEmpty()) "" else " problems=" +
            problems.joinToString("; ") { "${it.code.name}: ${it.message}" }
        return "graph_inspect: status=$status id=${graph.id} title=${graph.title} " +
            "nodes=${graph.nodes.size} edges=${graph.edges.size} " +
            "maxTokens=${graph.limits.maxTokens} maxNodeRuns=${graph.limits.maxNodeRuns} " +
            "sha256_12=${graph.canonicalSha256.take(12)}$detail"
    }

    /** S2: fetch_url and web_search, run on the phone (no server in between). */
    private val webFetch = WebFetch()

    /** The SearXNG address as last saved; read by the Router's (non-suspending) tool offer each turn. */
    @Volatile private var searxngUrlNow: String = ""

    suspend fun searchOnSearxng(query: String): String {
        val s = settings.snapshot()
        val id = secrets.get(SecretKey.CF_CLIENT_ID)
        val secret = secrets.get(SecretKey.CF_CLIENT_SECRET)
        val headers = if (WebSearchAccess.sendsToken(s.searxngUrl, id, secret)) {
            mapOf(CfAccess.HEADER_CF_ID to id, CfAccess.HEADER_CF_SECRET to secret)
        } else {
            emptyMap()
        }
        return webFetch.search(s.searxngUrl, query, headers)
    }

    /** App-level OS thermal listener; exposes read-only ThermalPolicy for inference & UI throttling. */
    val thermalMonitor = ThermalMonitor(app).also { it.start() }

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
        admit = { id -> heavyAdmission(id) },
        // Counts sleep too, so a model left loaded overnight is unloaded on wake (Gemini #145 F2).
        now = { android.os.SystemClock.elapsedRealtime() },
        capacity = { id -> heavyCapacity(id) },
    )

    /** Why the [id] engine's model can never fit this phone ([MemoryAdmission.capacity]), or null. */
    private suspend fun heavyCapacity(id: EngineId): String? {
        val (file, ctxTokens) = heavyModel(id) ?: return null
        val am = app.getSystemService(ActivityManager::class.java) ?: return null
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return MemoryAdmission.capacity(file.length(), ctxTokens, mi.totalMem, mi.threshold)
    }

    /** The model file and context window the [id] engine would load, or null for a light engine. */
    private suspend fun heavyModel(id: EngineId): Pair<java.io.File, Int?>? = when (id) {
        EngineId.GEMMA -> gemma.activeModelFile() to gemma.contextTokens
        EngineId.GGUF -> {
            gguf.prepareContextWindow()
            gguf.activeModelFile() to gguf.contextTokens
        }
        else -> null
    }

    /** Why the [id] engine's model must not start loading now ([MemoryAdmission], #145), or null to load. */
    private suspend fun heavyAdmission(id: EngineId): String? {
        thermalMonitor.policy.value.inferenceBlockReason()?.let { reason ->
            debugLog.add("thermal", id.name, detail = reason)
            return reason
        }
        val (file, ctxTokens) = heavyModel(id) ?: return null
        val am = app.getSystemService(ActivityManager::class.java) ?: return null
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return when (val v = MemoryAdmission.check(file.length(), ctxTokens, mi.availMem, mi.totalMem, mi.threshold, mi.lowMemory)) {
            is MemoryAdmission.Verdict.Refuse -> v.message
            is MemoryAdmission.Verdict.Warn -> {
                debugLog.add("memory", id.name, detail = "tight load: needs ${v.neededBytes / 1_000_000} MB, ${v.availBytes / 1_000_000} MB free")
                null
            }
            MemoryAdmission.Verdict.Ok -> null
        }
    }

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

    init {
        settings.flow.onEach {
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

    val network = AndroidNetworkMonitor(app, onDiagnosticEvent = { kind, detail -> debugLog.add(kind, detail = detail) })
    /**
     * The background model (Chi 2026-12-17): context summaries and memory formation run on a second conversation
     * over the loaded Gemma weights, between turns, with Gemini Nano as the fallback. On the phone only.
     */
    /**
     * The Decide screen's photo described by Gemini Nano on the phone, masked like a screen picture, for the
     * reason line only. The bitmap is not kept; null when Nano is missing, slow or fails.
     */
    private suspend fun describeDecidePhoto(jpeg: ByteArray): String? = withContext(Dispatchers.Default) {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@withContext null
        // Freed only once Nano has finished with it: after a timeout or a cancel Nano may still be reading it.
        ScreenPicture.clean(
            PictureLease.describe(DecideReason.PHOTO_TIMEOUT_MS, release = { bitmap.recycle() }) {
                nano.describeImage(bitmap, DecideReason.PHOTO_PROMPT, DecideReason.PHOTO_MAX_TOKENS)
            },
        )
    }

    /**
     * A photo picked in Chat, described by Gemini Nano on the phone (Chi 2026-12-19). The bitmap is shrunk to 1280 px,
     * not kept, and the description is masked like a screen picture; null when Nano is missing, slow or the image can't be read.
     */
    suspend fun describeChatPhoto(uri: android.net.Uri): String? = withContext(Dispatchers.Default) {
        val bitmap = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }.getOrNull() ?: return@withContext null
        ScreenPicture.clean(
            PictureLease.describe(CHAT_PHOTO_TIMEOUT_MS, release = { bitmap.recycle() }) {
                nano.describeImage(bitmap, CHAT_PHOTO_PROMPT, CHAT_PHOTO_MAX_TOKENS)
            },
        )
    }

    val backgroundModel = BackgroundModel(gemma, nano, debugLog, admitSecond = { ctx -> secondConversationAdmission(ctx) })

    /** #145 for the background model: may a second conversation's KV cache join the loaded chat model now? */
    private fun secondConversationAdmission(contextTokens: Int): String? {
        val am = app.getSystemService(ActivityManager::class.java) ?: return MemoryAdmission.MEMORY_UNKNOWN
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return MemoryAdmission.secondConversation(contextTokens, mi.availMem, mi.totalMem, mi.threshold, mi.lowMemory)
    }

    /** One on-device embedder, shared by memory search and the CC.1 context prune. */
    private val memoryEmbedder = AicoreMemoryEmbedder()

    private val debugPrefs = app.getSharedPreferences("debug", android.content.Context.MODE_PRIVATE)

    /** Status > Debug > Record full requests (#357); off by default, files only in files/debug-requests. */
    val requestRecorder = dev.lattice.edge.debug.RequestRecorder(
        java.io.File(app.filesDir, "debug-requests"),
        // Off until the saved choice is read below, off the main thread (hardening H2).
        enabled = false,
        settings = { _ ->
            val o = genOptionsCached
            buildMap {
                put("thinking", o.thinking?.let { if (it) "on" else "off" } ?: "model default")
                o.temperature?.let { put("temperature", it.toString()) }
                o.topP?.let { put("top_p", it.toString()) }
                o.topK?.let { put("top_k", it.toString()) }
                o.maxTokens?.let { put("max_tokens", it.toString()) }
                o.contextTokens?.let { put("context_tokens", it.toString()) }
            }
        },
    )

    @Volatile private var recordChoiceMade = false

    init {
        // N1/N2: one-time removal of what Open WebUI and Chatterbox left in settings and secrets.
        appScope.launch(Dispatchers.IO) {
            // A failure is logged and leaves the DONE flag unset, so the cleanup runs again at the next start.
            try {
                RetiredSettings.run(app, settings, secrets)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                debugLog.add("startup", detail = "retired-settings cleanup failed (${e.javaClass.simpleName}); will retry next start")
            }
        }
        appScope.launch(Dispatchers.IO) {
            // A switch flipped before this read wins over the saved value.
            if (debugPrefs.getBoolean(KEY_RECORD_REQUESTS, false) && !recordChoiceMade) requestRecorder.setEnabled(true)
        }
    }

    /** Turns request recording on or off; off deletes the records. */
    fun setRecordRequests(on: Boolean) {
        recordChoiceMade = true
        requestRecorder.setEnabled(on)
        debugPrefs.edit().putBoolean(KEY_RECORD_REQUESTS, on).apply()
    }

    val router = Router(
        engines = mapOf(
            EngineId.NANO to nano,
            EngineId.GEMMA to gemma,
            EngineId.GGUF to gguf,
        ),
        network = network,
        tools = LocalTools.specs,
        // S2: the network tools join the off-device set, so a private turn is never offered them.
        extraTools = { WebSearchAccess.offered(searxngUrlNow) + mcpRegistry.availableTools() },
        probeDispatcher = kotlinx.coroutines.Dispatchers.IO,
        onProbe = { engine, ms, timedOut ->
            debugLog.add("route_wait", engine.name, durationMs = ms, detail = if (timedOut) "timeout, skipped 60 s" else "slow")
        },
        onLateFailure = { engine, msg -> debugLog.add("error", engine.name, detail = "after hand-over: " + DebugLog.cut(msg, 80)) },
        gemmaSupportsTools = { LiteRtModels.supportsTools(activeLitertlmFile().name) },
        // CC.1/CC.2 prune, on-device embeddings only. No embedding model ready = no pruning, newest-first as before.
        pruneEmbed = { text -> if (memoryEmbedder.signature() == null) null else memoryEmbedder.embed(text, title = null) },
        // Measured on real embeddings (CC.4, fixtures/context-eval); see ContextPrune.DUPLICATE_AT / RELEVANT_AT.
        pruneDuplicateAt = { ContextPrune.DUPLICATE_AT },
        pruneRelevantAt = { ContextPrune.RELEVANT_AT },
        onPrune = { engine, groups, messages, relevant ->
            debugLog.add("context_prune", engine.name, detail = "removed $groups near-duplicate turn groups ($messages messages); kept $relevant older relevant groups")
        },
        // CC.3: old turns that no longer fit are summarised after the turn by Gemini Nano (AICore, a separate
        // system service, so it never competes with Gemma or GGUF for the chat). No Nano = old turns are dropped.
        compressor = ContextCompressor(),
        summarise = { prompt -> backgroundModel.run(prompt, ContextCompressor.SUMMARY_TOKENS, "summary")?.text },
        compressScope = appScope,
        onCompress = { engine, exchanges -> debugLog.add("context_summary", engine.name, detail = "summarised $exchanges older exchanges on the background model") },
        recorder = requestRecorder,
        // Chi 2026-12-18 "Why can't they find their tool schema?": one line per engine attempt, names only.
        onToolsOffered = { offer ->
            val search = if (offer.reason == ToolOffer.PRIVATE) "" else if (WebSearchAccess.offered(searxngUrlNow).none { it.name == LocalTools.WEB_SEARCH }) {
                " | web_search needs an https SearXNG address (Settings > Privacy > Tools and agents)"
            } else ""
            debugLog.add("tools", offer.engine.name, detail = offer.line() + search)
        },
    )
    init {
        settings.flow.onEach { searxngUrlNow = it.searxngUrl }.launchIn(appScope)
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
                // In the background list the app is not on screen: drop every model (each release waits for a
                // running turn). On screen, keep the one in use (#145).
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) appScope.launch { coordinator.shedAll(); speech.trimNeural() }
                else if (pressure) appScope.launch { coordinator.shedExtra(); speech.trimNeural() }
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
        network.registerDefaultNetworkCallback()
        // A heavy model nobody asked for in 10 minutes is unloaded (#145); the next ask loads it again.
        // One failed release (native code) must not end the loop for the process lifetime (Gemini #145 F3, H7).
        appScope.launch {
            guardedLoop("idle unload", report = { debugLog.add("memory", detail = it) }) {
                kotlinx.coroutines.delay(EngineCoordinator.IDLE_CHECK_MS)
                val scale = thermalMonitor.policy.value.idleUnloadWindowScale
                coordinator.releaseIdle((EngineCoordinator.IDLE_UNLOAD_MS * scale).toLong())
            }
        }
        // A binder call and a prefs read: off the main thread (hardening H2). The events keep their own times.
        appScope.launch(Dispatchers.IO) { ExitReasons.record(app, debugLog) }
        // Engine load states (loading, "Ready on GPU", load failures). Download
        // progress lines carry a percent sign and would flood the list, so they are skipped.
        gemma.state.drop(1).filter { '%' !in it }.onEach { debugLog.add("engine_state", EngineId.GEMMA.name, detail = it) }.launchIn(appScope)
        gguf.state.drop(1).filter { '%' !in it }.onEach { debugLog.add("engine_state", EngineId.GGUF.name, detail = it) }.launchIn(appScope)
    }

    /** Cleanly unregisters the single AppGraph-owned default network callback on teardown. */
    fun unregisterNetworkCallback() {
        network.unregisterNetworkCallback()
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
    val memorySearch = MemorySearchIndex(File(app.filesDir, "memory-vectors.bin"), memoryEmbedder, appScope, debugLog)

    /** Hex Pilot spike (HP-01): the hash-chained record of every pilot attempt; opened on first use, so nothing is touched with the pilot off. */
    val pilotWitness: dev.lattice.edge.pilot.WitnessLog by lazy { dev.lattice.edge.pilot.WitnessLog(File(app.filesDir, "witness-pilot.log")) }

    /** The loaded on-device engine window that caps turn context, or null when none is loaded. */
    val localWindowTokens: Int? get() = if (gemma.isLoaded) gemma.contextTokens else if (gguf.isLoaded) gguf.contextTokens else null

    val chat = ChatRepository(
        db.messageDao(), db.sessionDao(), router, settings, debugLog,
        gemmaOnCpuFallback = { gemma.onCpuFallback },
        dreamLease = dreamLease,
        loadMsOf = ::engineLoadMs,
        engineLoaded = { id -> when (id) { EngineId.GEMMA -> gemma.isLoaded; EngineId.GGUF -> gguf.isLoaded; else -> true } },
        localWindowTokens = { localWindowTokens },
        frameJson = { decisions.frameJson() },
        mcpServerOf = mcpRegistry::serverNameOf,
        // Memory formation in the gap after each turn (proposals only; Chi keeps or dismisses them).
        onTurnStored = { session -> liveMemoryFormer.afterTurn(session) },
        memory = ChatMemory(
            records = { memoryStore.list() }, debugLog = debugLog, reactions = { reactions.turnContext() },
            privateNotes = { db.noteDao().livePrivateTexts() },
            relevance = { all, question, now -> memorySearch.relevance(all, question, now) },
        ),
    )
    val dreamStore = RoomDreamStore(db, records = { memoryStore.list(includeTombstones = true) }, cutoff = { settings.dreamCutoffMessageId() })
    val dreamRunner = DreamRunner(dreamStore)
    /** Memory > Suggestions: the proposals [liveMemoryFormer] makes, kept or dismissed by Chi. */
    val memorySuggestions = dev.lattice.edge.data.memory.MemorySuggestions(db.memoryProposalDao(), memoryStore)
    /** Memory formation while chatting, on the background model (lazy: [chat] is built first and refers to it). */
    val liveMemoryFormer: LiveMemoryFormer by lazy {
        LiveMemoryFormer(appScope, backgroundModel, db.messageDao(), { memoryStore.list() }, dreamStore, settings, debugLog)
    }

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

    /** The one text-to-speech owner (#112), shared by Chat and the overlay. */
    val speech = SpeechController(
        app, settings, appScope,
        turnRunning = { chat.streaming.value != null },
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
}

/** SharedPreferences "debug": Status > Debug > Record full requests (#357). */
private const val KEY_RECORD_REQUESTS = "record_requests"
