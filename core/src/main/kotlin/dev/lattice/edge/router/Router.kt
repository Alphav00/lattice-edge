package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.ContextCompressor
import dev.lattice.edge.engine.ContextPrune
import dev.lattice.edge.engine.NanoPolicy
import dev.lattice.edge.engine.OwuiEphemeral
import dev.lattice.edge.engine.PromptParts
import dev.lattice.edge.engine.PromptSized
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.memory.MemorySearch
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolCallBudget
import dev.lattice.edge.screen.ScreenContextBlock
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.vision.ImageGate
import dev.lattice.edge.vision.ImageInput
import dev.lattice.edge.vision.VisionSupport
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

fun interface NetworkMonitor {
    fun isOnline(): Boolean
}

data class RouterConfig(
    /** Above this estimated prompt size the conversation goes to OWUI (when allowed). */
    val localTokenLimit: Int = 3000,
    /** Plain chats up to this size prefer Gemini Nano; larger ones prefer Gemma. */
    val nanoTokenLimit: Int = 1200,
    /**
     * Longest single turn, in characters, Gemini Nano may take whole. Nano's prompt keeps only the end
     * of a longer turn (LocalPrompt.nano), so a longer source skips Nano instead of losing its start.
     */
    val nanoMaxTurnChars: Int = NanoPolicy.MAX_WHOLE_TURN_CHARS,
    /**
     * Longest wait for one engine's availability answer. A probe that does not answer in time counts as
     * "not available" for this turn, so a stuck system service (AICore for Nano, a slow OWUI health check)
     * can never hold a turn at "Choosing an engine".
     */
    val probeTimeoutMs: Long = 2_000L,
    /** After a timed-out probe, that engine is skipped without asking again for this long. */
    val probeCooldownMs: Long = 60_000L,
)

/**
 * What happens when the chosen engine fails or stays silent.
 * [enabled] false: stay on the first engine and show its error; never switch.
 * [pin]: put this engine first (Private still keeps OWUI off).
 * [waitMillis]: how long to wait for an engine's first output before falling back. Only applies
 * while fallback is on; with fallback off the engine gets as long as it needs.
 * [engineWaitMillis]: per-engine override of [waitMillis] (see [FallbackWaits]); read through [waitFor].
 * [totalWaitMillis]: the most one turn spends waiting for first replies across all engines it tries (#68, H8);
 * null means [TOTAL_WAIT_FACTOR] times the longest single wait in the turn's order (see [turnBudget]).
 */
data class FallbackPolicy(
    val enabled: Boolean = true,
    val pin: EngineId? = null,
    val waitMillis: Long = DEFAULT_WAIT_MILLIS,
    val engineWaitMillis: Map<EngineId, Long> = emptyMap(),
    val totalWaitMillis: Long? = null,
) {
    /** The first-reply wait that applies to [id]. */
    fun waitFor(id: EngineId): Long = engineWaitMillis[id] ?: waitMillis

    /** The total first-reply wait for a turn that watches [watched] (every engine but the last in its order). */
    fun turnBudget(watched: List<EngineId>): Long =
        totalWaitMillis ?: ((watched.maxOfOrNull { waitFor(it) } ?: waitMillis) * TOTAL_WAIT_FACTOR).toLong()

    companion object {
        const val DEFAULT_WAIT_MILLIS = 20_000L
        /** Default total wait per turn, as a multiple of the longest single wait (#68, H8). */
        const val TOTAL_WAIT_FACTOR = 1.5
        /** An engine left with less wait than this (or than half its own wait, if smaller) is skipped. */
        const val MIN_USEFUL_WAIT_MILLIS = 5_000L
    }
}

data class RouteRequest(
    val history: List<ChatMsg>,
    val mode: RouteMode = RouteMode.AUTO,
    val private: Boolean = false,
    val toolsEnabled: Boolean = true,
    val choice: ModelChoice = ModelChoice.Auto,
    val fallback: FallbackPolicy = FallbackPolicy(),
    /** Never stored server-side (keyboard). OWUI uses plain streaming, no chat record. */
    val ephemeral: Boolean = false,
    /**
     * Memory Store context for this turn, or null. Not part of [history]: [Router.run] attaches the
     * block for each engine it streams to (see [MemoryContextBlocks.forEngine]), fallbacks included.
     */
    val memory: MemoryContextBlocks? = null,
    /**
     * Visible screen text for this turn (#123), or null. Not part of [history]: [Router.run] attaches the
     * block for each engine it streams to. When [ScreenContextBlocks.cloudAllowed] is false the request is
     * on-device only, like [private]: Open WebUI is kept out of the run, fallbacks included.
     */
    val screen: ScreenContextBlocks? = null,
    /**
     * The open decision frame for this turn, or null. Not part of [history]: [Router.run] attaches it
     * for each engine it streams to, fallbacks included. Open WebUI gets it only when [frameCloudOk]
     * is true, so a frame the user has not agreed to share never leaves the phone.
     */
    val frame: String? = null,
    /** The user agreed that this frame may go to a cloud model. */
    val frameCloudOk: Boolean = false,
    /** The chat this turn belongs to, so an engine may keep its conversation (#142); null never reuses. */
    val conversationId: String? = null,
    /** Per-request output token cap (#95); null leaves the engine's configured maxTokens unchanged. */
    val maxTokens: Int? = null,
    /**
     * The context window the user set for this chat: null = the engine's own window. A smaller
     * value than the engine loaded is honoured when the history is fitted; a larger one is not,
     * because the engine cannot hold it.
     */
    val contextTokens: Int? = null,
    /**
     * The chat asks for tools on every turn, keyword or not (the Decide switch reaches the `decide` tool).
     * Counts only while [toolsEnabled] is on, so screen and keyboard turns still get none.
     */
    val toolsWanted: Boolean = false,
)

data class RouteDecision(
    val order: List<EngineId>,
    val reason: String,
    val needsTools: Boolean,
    val atMillis: Long = System.currentTimeMillis(),
    /** Open WebUI was paused when this route was made; [Router.run] words its no-engine error from it. */
    val owuiPaused: Boolean = false,
)

sealed interface RouterEvent {
    /** [prompt]: the size of what [engine] was given (#144), or null when not measured. */
    data class Started(val engine: EngineId, val decision: RouteDecision, val prompt: PromptSized? = null) : RouterEvent
    /** [prompt]: the size of what [to] was given (#144), or null when not measured. */
    data class FellBack(val from: EngineId, val to: EngineId, val reason: String, val prompt: PromptSized? = null) : RouterEvent
    data class Event(val engine: EngineId?, val event: ChatEvent) : RouterEvent
    /** [engine]'s context window could not take the whole history: [turns] messages were left out or cut (#143). */
    data class ContextTrimmed(val engine: EngineId, val turns: Int, val summarised: Int = 0) : RouterEvent
}

/**
 * Routing policy, in this order:
 *  1. Private toggle  -> on-device only (hard rule: beats every override; nothing leaves the phone).
 *  2. User override   -> Local: on-device chain. Remote: OWUI first, on-device as fallback.
 *  3. Auto: offline or OWUI health check fails -> on-device.
 *  4. Auto: long context (> localTokenLimit) or a cloud model picked -> OWUI, on-device as fallback.
 *  5. Auto otherwise -> on-device first, OWUI as last fallback when online.
 *  6. Nothing on-device ready -> OWUI, except in Mode Local or with a local model picked.
 * Within on-device: Gemma when tools are needed or Nano is unavailable; Nano for short plain chat; GGUF as configured local runtime.
 * If an engine fails (before or mid-stream), the next engine in the order answers and the
 * reply is marked with the engine that actually answered.
 */
class Router(
    private val engines: Map<EngineId, ChatEngine>,
    private val network: NetworkMonitor,
    private val tools: List<ToolSpec>,
    private val config: RouterConfig = RouterConfig(),
    /** A genuine failure of an engine that was already handed over from (not one caused by our own cancel). */
    private val onLateFailure: (EngineId, String) -> Unit = { _, _ -> },
    /**
     * Whether the LiteRT-LM engine's active .litertlm file takes native tool calls (#113): only
     * Gemma builds are known to, so other files get no tool specs, like Nano and GGUF.
     */
    private val gemmaSupportsTools: suspend () -> Boolean = { true },
    /** Whether the active .litertlm file reads images (#149). Only asked for image turns. */
    private val gemmaVision: suspend () -> VisionSupport = { VisionSupport.Supported },
    /** A monotonic clock in ms, for the per-turn wait limit; tests pass their virtual clock. */
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Engines that missed their wait recently, per chat (#68, H8). */
    private val slow: SlowEngines = SlowEngines(),
    /** Where the context fit and its token counting run (#329); never the caller's UI thread. */
    private val tokenDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Extra tools from connected MCP servers (Connections); read again for every turn. */
    private val extraTools: () -> List<ToolSpec> = { emptyList() },
    /** One availability probe: engine, how long it took, and whether it timed out (activity log `route_wait`). */
    private val onProbe: (EngineId, Long, Boolean) -> Unit = { _, _, _ -> },
    /**
     * Where probes run. The app passes Dispatchers.IO so a probe that blocks a thread cannot hold the turn.
     * The default runs the probe at once in the caller's thread up to its first suspension, which keeps
     * unit tests on virtual time deterministic.
     */
    private val probeDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    /**
     * Settings > Open WebUI > Paused. While true Open WebUI is left out of every route, pinned or not,
     * and never probed, so a paused server adds no wait and no error asks the user to connect it.
     */
    private val remotePaused: suspend () -> Boolean = { false },
    /**
     * CC.1 prune: embeds one turn group's text on the device, or null when no embedding model is ready.
     * Null (the default) means no pruning at all.
     */
    private val pruneEmbed: (suspend (String) -> FloatArray?)? = null,
    /**
     * The near-duplicate threshold in (0, 1], read each turn. Null (the default) turns pruning off.
     * Measured value: [ContextPrune.DUPLICATE_AT] (CC.4, fixtures/context-eval).
     */
    private val pruneDuplicateAt: suspend () -> Float? = { null },
    /**
     * CC.2 relevance threshold in (0, 1]: older turn groups at least this similar to the current question are
     * kept first when room is short. Null (the default) keeps plain newest-first filling.
     * Measured value: [ContextPrune.RELEVANT_AT].
     */
    private val pruneRelevantAt: suspend () -> Float? = { null },
    /**
     * One prune: the engine, turn groups removed as near-duplicates, messages removed, and older groups kept
     * for relevance (activity log `context_prune`).
     */
    private val onPrune: (EngineId, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    /**
     * CC.3 compressor: summaries of old turn blocks that no longer fit. Null (the default) = old turns are only
     * dropped, as before.
     */
    private val compressor: ContextCompressor? = null,
    /**
     * Summarises one block prompt ([ContextCompressor.prompt]) ON THE PHONE, or null when it cannot. Must not use
     * the engine that answers the chat (the app passes Gemini Nano through AICore, a separate system service).
     */
    private val summarise: (suspend (String) -> String?)? = null,
    /** Where summaries run, after the fit and off the turn: an app-wide scope. Null = never summarise. */
    private val compressScope: CoroutineScope? = null,
    /** One block summarised (engine of the turn that asked, exchanges in the block) for the activity log. */
    private val onCompress: (EngineId, Int) -> Unit = { _, _ -> },
    /** Status > Debug > Record full requests (#357): the last few requests and replies per engine, on the phone only. */
    private val recorder: dev.lattice.edge.debug.RequestRecorder? = null,
    /** The tools each engine attempt was offered, and why any were held back (Status > Debug "tools" line). */
    private val onToolsOffered: (ToolOffer) -> Unit = {},
) {
    /** Engines whose last probe timed out, with the monotonic time until which they are skipped. */
    private val probeCooldown = java.util.concurrent.ConcurrentHashMap<EngineId, Long>()

    /** Where availability probes run, apart from the turn (see [isAvailable]). */
    private val probeScope = kotlinx.coroutines.CoroutineScope(probeDispatcher + kotlinx.coroutines.SupervisorJob())
    private val _last = MutableStateFlow<RouteDecision?>(null)
    val lastDecision: StateFlow<RouteDecision?> = _last.asStateFlow()

    /**
     * Whether an image turn may run: [ImageGate.Allowed] for a turn without images, otherwise the answer of
     * [ImageInput.gate] for the active Gemma file and its window. [run] streams nothing on a Blocked result;
     * the app shows the notice and may resend [ImageGate.Blocked.textOnly].
     */
    suspend fun imageGate(req: RouteRequest): ImageGate {
        if (!ImageInput.isImageTurn(req.history)) return ImageGate.Allowed
        val gemma = engines[EngineId.GEMMA]
        val budget = gemma?.contextTokens?.let { ContextBudget.windowFor(it, gemma.replyTokens).inputBudget }
        return ImageInput.gate(req.history, gemmaVision(), budget)
    }

    suspend fun decide(req: RouteRequest): RouteDecision {
        val lastUser = req.history.lastOrNull { it.role == Role.USER }?.content.orEmpty()
        val needsTools = req.toolsEnabled && (req.toolsWanted || ToolIntent.matches(lastUser))
        val tokens = estimateTokens(req.history)
        // The memory block counts only toward the Nano-or-Gemma choice, never toward localTokenLimit:
        // memory alone must not send a chat to Open WebUI. That choice is whether Nano can take the
        // turn, so it counts the block Nano would get. Each engine's window is fitted later, in [fitFor].
        val memoryTokens = (req.memory?.let { it.nano.text.length / 4 } ?: 0) +
            (req.screen?.let { it.nano.text.length / 4 } ?: 0) +
            ((req.frame?.length ?: 0) / 4)
        val screenLocalOnly = screenLocalOnly(req)
        val imageTurn = ImageInput.isImageTurn(req.history)
        val blocked = if (imageTurn) imageGate(req) as? ImageGate.Blocked else null
        val preferredLocal = (req.choice as? ModelChoice.Local)?.engine
        val localOverride = req.mode == RouteMode.LOCAL || preferredLocal != null
        // Gemma goes first for tools only when the active .litertlm file takes them (#113);
        // otherwise the request follows the normal on-device order.
        val gemmaForTools = needsTools && gemmaSupportsTools()
        val local = localChain(gemmaForTools, tokens + memoryTokens, preferredLocal, nanoFits(req.history))
        val online = network.isOnline()
        val paused = remotePaused()
        // Reason text: the keyboard header reads "paused" and "health check failed" from it.
        val owuiDown = if (paused) "Open WebUI paused" else "OWUI health check failed"

        suspend fun owuiHealthy() = !paused && online && isAvailable(EngineId.OWUI)
        fun localOnly(reason: String) = RouteDecision(local, reason, needsTools)
        fun remoteFirst(reason: String) = RouteDecision(listOf(EngineId.OWUI) + local, reason, needsTools)

        val decision = when {
            blocked != null -> RouteDecision(emptyList(), "image: blocked (${blocked.cause.name.lowercase()})", needsTools)
            imageTurn -> RouteDecision(local.filter { it == EngineId.GEMMA }, "image: on-device only", needsTools)
            req.private -> localOnly("private: on-device only")
            screenLocalOnly -> localOnly("screen context: on-device only")
            localOverride -> localOnly(
                if (needsTools && gemmaForTools) {
                    "tools needed: LiteRT-LM" +
                        if (preferredLocal != null && preferredLocal != EngineId.GEMMA) {
                            " (picked ${preferredLocal.label} cannot use tools)"
                        } else ""
                } else {
                    "user override: Local"
                },
            )
            req.mode == RouteMode.REMOTE ->
                if (!online) localOnly("Remote picked but offline")
                else if (!owuiHealthy()) localOnly("Remote picked but $owuiDown")
                else remoteFirst("user override: Remote")
            !online -> localOnly("offline")
            req.choice is ModelChoice.Remote || tokens > config.localTokenLimit -> {
                val why = if (req.choice is ModelChoice.Remote) "cloud model picked" else "long context (~$tokens tokens)"
                if (owuiHealthy()) remoteFirst(why) else localOnly("$why, but $owuiDown")
            }
            // A paused Open WebUI is not a fallback at all, so a normal on-device turn says nothing about it.
            else -> RouteDecision(
                if (paused) local else local + EngineId.OWUI,
                when {
                    gemmaForTools -> "tools needed: LiteRT-LM"
                    needsTools -> "tools needed, but the active LiteRT-LM model takes none: on-device"
                    else -> "short plain chat: on-device"
                },
                needsTools,
            )
        }
        // The no-engine step below never sends Mode Local or a picked local model to Open WebUI: with nothing
        // on-device ready the order stays empty and [run] reports that no engine is available, as for Private.
        // An explicit Open WebUI pin is handled separately, by [applyFallback].
        val base = if (decision.order.isEmpty() && !req.private && !screenLocalOnly && !imageTurn && !localOverride && online && owuiHealthy()) {
            RouteDecision(listOf(EngineId.OWUI), "no on-device engine ready: OWUI", needsTools)
        } else decision
        val pinned = applyFallback(base, req)
        // Only an Open WebUI pin can still put it in the order here; the pause wins over the pin.
        val final = if (paused && EngineId.OWUI in pinned.order) {
            pinned.copy(order = pinned.order.filter { it != EngineId.OWUI }, reason = pinned.reason + "; Open WebUI paused", owuiPaused = true)
        } else pinned.copy(owuiPaused = paused)
        _last.value = final
        return final
    }

    /** Pin moves (or adds) the pinned engine to the front; fallback off keeps only the first engine. */
    private fun applyFallback(d: RouteDecision, req: RouteRequest): RouteDecision {
        val f = req.fallback
        var order = d.order
        var reason = d.reason
        val pin = f.pin
        val imageTurn = ImageInput.isImageTurn(req.history)
        if (pin != null) {
            if (pin == EngineId.OWUI && (req.private || screenLocalOnly(req) || imageTurn)) {
                reason += when {
                    req.private -> "; pin OWUI ignored: private"
                    imageTurn -> "; pin OWUI ignored: image"
                    else -> "; pin OWUI ignored: screen context"
                }
            } else if (pin != EngineId.GEMMA && imageTurn) {
                reason += "; pin ${pin.label} ignored: image needs LiteRT-LM"
            } else if (imageTurn && order.isEmpty()) {
                // Blocked or no Gemma ready: a pin must not put Gemma back in front of an image turn that may not run.
                reason += "; pin ${pin.label} ignored: image turn not runnable"
            } else {
                order = listOf(pin) + order.filter { it != pin }
                reason = "pinned: ${pin.label}; $reason"
            }
        }
        if (!f.enabled && order.size > 1) {
            order = order.take(1)
            reason += "; fallback off"
        }
        return d.copy(order = order, reason = reason)
    }

    /**
     * [d] with engines that recently missed their wait in this chat moved behind the other on-device
     * engines ([SlowEngines]). Only for Auto with fallback on and nothing pinned or picked: an engine the
     * user chose keeps its place.
     */
    private fun demoteSlow(d: RouteDecision, req: RouteRequest): RouteDecision {
        val auto = req.mode == RouteMode.AUTO && req.choice is ModelChoice.Auto &&
            req.fallback.enabled && req.fallback.pin == null
        if (!auto || d.order.size < 2) return d
        // Tools turns keep Gemma first when it takes tools: Nano and GGUF get none.
        val keep = if (d.needsTools && EngineId.GEMMA in d.order.take(1)) setOf(EngineId.GEMMA) else emptySet()
        val (order, moved) = slow.reorder(slowKey(req), d.order, keep)
        if (moved.isEmpty()) return d
        val out = d.copy(order = order, reason = d.reason + "; slow last time: " + moved.joinToString { it.label })
        _last.value = out
        return out
    }

    private fun slowKey(req: RouteRequest): String = req.conversationId ?: ""

    /**
     * Runs one turn. While a turn whose content may not leave the phone runs, [OffDeviceToolGate] is
     * closed, so an MCP call is refused at execution time too, not only left out of the offered tools.
     */
    fun run(req: RouteRequest): Flow<RouterEvent> {
        val allowed = req.offDeviceToolsAllowed()
        return runTurn(req)
            .onStart { if (!allowed) OffDeviceToolGate.enter() }
            .onCompletion { if (!allowed) OffDeviceToolGate.exit() }
    }

    private fun runTurn(req: RouteRequest): Flow<RouterEvent> = flow {
        // MCP (off-device) tools never join a turn whose content may not leave the phone.
        // A private turn never gets off-device tools, so their list is not even read (nor logged).
        val offDeviceTools = if (req.private) emptyList() else extraTools()
        val turnTools = tools + if (offDeviceToolsAllowed(req)) offDeviceTools else emptyList()
        val d = demoteSlow(decide(req), req)
        if (d.order.isEmpty() && ImageInput.isImageTurn(req.history)) {
            val gate = imageGate(req)
            val msg = if (gate is ImageGate.Blocked) gate.notice
            else "No on-device model with vision is ready for this image. Download or select a Gemma model in Settings. Images are never sent to Open WebUI."
            emit(RouterEvent.Event(null, ChatEvent.Error(msg)))
            return@flow
        }
        if (d.order.isEmpty()) {
            emit(RouterEvent.Event(null, ChatEvent.Error(noEngineMessage(d.reason, d.owuiPaused))))
            return@flow
        }
        var previous: EngineId? = null
        var lastError = ""
        // One tool allowance for this turn, shared by every engine in the fallback order.
        val turnToolBudget = ToolCallBudget()
        // One limit on the first-reply waits of the whole turn (#68, H8): without it, each engine in the
        // order could use its full wait in turn (60 s + 60 s for one Auto reply on a phone).
        val budget = req.fallback.turnBudget(d.order.dropLast(1))
        var spent = 0L
        // Streams run here, outside this flow's own job, so a slow engine shutdown cannot hold up
        // the hand-over. Same dispatcher as the collector; cancelled when this flow ends or is cancelled.
        val streamsJob = SupervisorJob()
        val streams = CoroutineScope(currentCoroutineContext().minusKey(Job) + streamsJob)
        try {
            for (id in d.order) {
                val engine = engines[id] ?: continue
                // Defence in depth: decide() never lists Open WebUI for a screen turn that may not leave the phone.
                if (id == EngineId.OWUI && (screenLocalOnly(req) || ImageInput.isImageTurn(req.history))) continue
                // The wait only matters when there is somewhere to fall back to.
                val watch = req.fallback.enabled && id != d.order.last()
                val fullWait = req.fallback.waitFor(id)
                val left = budget - spent
                val floor = minOf(FallbackPolicy.MIN_USEFUL_WAIT_MILLIS, fullWait / 2)
                // The turn's wait is used up: skip to the next engine rather than give this one a wait too
                // short to matter. Never the first engine, whose wait always fits the budget, and never the
                // last on-device engine: Open WebUI after it may not be set up, and must not be the only hope.
                val later = d.order.drop(d.order.indexOf(id) + 1).filter { engines[it] != null }
                val laterLocal = later.any { it.local }
                // Open WebUI after this engine counts only when it can answer; if it cannot, this engine is the
                // last hope and keeps its whole wait (the limit exists to reach a fallback sooner).
                val fallbackAfter = laterLocal || (EngineId.OWUI in later && isAvailable(EngineId.OWUI))
                if (watch && previous != null && left < floor && laterLocal) {
                    // Wording avoids "; ", which routeReason splits on.
                    lastError += " (${id.label} skipped: turn wait used up)"
                    continue
                }
                val waitMs = if (!fallbackAfter) fullWait else if (left < floor) floor else minOf(fullWait, left)
                // Let the engine read its real window before the fit (#285), then size the prompt for
                // the start event (#144).
                // A failed read keeps the engine's current window; it must not end the turn.
                try {
                    engine.prepareContextWindow()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                val history = historyFor(id, req)
                // The engine's tokenizer is native and can block; the fit must not run on the UI thread (#329).
                val (fit, summarised) = withContext(tokenDispatcher) { fitFor(engine, history, req.contextTokens) }
                // Sizing is for stats only: if it fails, the start event still goes out, without a size.
                val sized = runCatching { promptSized(engine, fit, req.contextTokens) }.getOrNull()
                if (previous == null) emit(RouterEvent.Started(id, d, sized))
                else emit(RouterEvent.FellBack(previous, id, lastError, sized))

                val engineTools = when {
                    id == EngineId.NANO || id == EngineId.GGUF -> emptyList()
                    id == EngineId.GEMMA && !gemmaSupportsTools() -> emptyList()
                    req.toolsEnabled && turnTools.isNotEmpty() -> turnTools
                    else -> emptyList()
                }
                runCatching {
                    onToolsOffered(
                        if (req.private) ToolOffer.privateTurn(id)
                        else ToolOffer.of(id, req, tools.map { it.name }, offDeviceTools.map { it.name }, id != EngineId.GEMMA || gemmaSupportsTools())
                            .copy(offered = engineTools.map { it.name }),
                    )
                }
                if (fit.overBudget && ImageInput.isImageTurn(req.history)) {
                    emit(RouterEvent.Event(id, ChatEvent.Error("The images do not fit the model window (about ${fit.estTokens} tokens). Send the text only, or attach fewer.")))
                    return@flow
                }
                if (fit.trimmed) emit(RouterEvent.ContextTrimmed(id, fit.noticeCount, summarised))
                // Messages the engine dropped on its own after this fit (GGUF re-fit); added to the notice.
                val refit = AtomicInteger(0)
                var refitShown = 0
                val turn = TurnContext(req.conversationId, fit.trimmed, req.maxTokens, turnToolBudget,
                    onRefit = { n -> if (n > 0) refit.addAndGet(n) })
                var failure: String? = null
                var timedOut = false
                // Not coroutineScope: that would wait for the engine to finish, and an engine's shutdown
                // can sit in non-cancellable native code for tens of seconds (#86). The stream runs in
                // [streams] instead, which nothing here waits on; it is cancelled in the outer finally.
                val abandoned = AtomicBoolean(false)
                // A recorder error never touches the turn.
                val rec = runCatching { recorder?.begin(id, fit.history, engineTools) }.getOrNull()
                val ch = Channel<ChatEvent>(Channel.UNLIMITED)
                val producer = streams.launch {
                    try {
                        engine.stream(fit.history, engineTools, turn)
                            .let { if (req.ephemeral) it.flowOn(OwuiEphemeral) else it }
                            .collect { ev -> rec?.let { r -> runCatching { r.onEvent(ev) } }; ch.trySend(ev) }
                        ch.close()
                    } catch (e: CancellationException) {
                        if (!isActive) {
                            // Our own cancel (hand-over, user cancel, flow end): not a failure.
                            ch.close()
                            throw e
                        }
                        // The engine threw a cancellation on its own (LiteRT-LM reports cancelProcess
                        // this way): that engine failed, and the run must not end silently.
                        ch.close(IllegalStateException(e.message ?: "engine was cancelled", e))
                    } catch (e: Throwable) {
                        if (abandoned.get() && !isCancelInduced(e)) {
                            runCatching { onLateFailure(id, e.message ?: e.javaClass.simpleName) }
                        }
                        // Wrap a java.lang.Error (e.g. UnsatisfiedLinkError) so the fallback below catches it.
                        // Deliberate for VirtualMachineError too (OOM, StackOverflow): ChatRepository only catches Exception, so the app would crash.
                        ch.close(if (e is Exception) e else IllegalStateException(e.message ?: e.javaClass.simpleName, e))
                    }
                }
                try {
                    var first = true
                    while (true) {
                        val r = if (first && watch) {
                            val t0 = nowMillis()
                            val got = withTimeoutOrNull(waitMs) { ch.receiveCatching() }
                            // A timeout always costs its whole wait, whatever the clock says.
                            spent += if (got == null) waitMs else (nowMillis() - t0).coerceIn(0, waitMs)
                            got
                        } else ch.receiveCatching()
                        if (r == null) {
                            failure = "no reply within ${waitText(waitMs)}"
                            timedOut = true
                            break
                        }
                        r.exceptionOrNull()?.let { throw it }
                        val ev = r.getOrNull() ?: break
                        first = false
                        if (ev is ChatEvent.Error) { failure = ev.message; break }
                        val dropped = refit.get()
                        if (dropped > refitShown) {
                            refitShown = dropped
                            emit(RouterEvent.ContextTrimmed(id, (if (fit.trimmed) fit.noticeCount else 0) + dropped, if (fit.trimmed) summarised else 0))
                        }
                        emit(RouterEvent.Event(id, ev))
                        if (ev is ChatEvent.Done) break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A user cancel can surface as the engine's own exception; never fall back then.
                    currentCoroutineContext().ensureActive()
                    // Keep the reason already found (a timeout or an Error event): cancelling the
                    // engine can make it throw, and that exception is not why it failed.
                    failure = failure ?: e.message ?: e.javaClass.simpleName
                } finally {
                    // Hand over now: stop the stream without waiting for its shutdown.
                    abandoned.set(true)
                    producer.cancel()
                    ch.cancel()
                    rec?.let { r -> runCatching { r.end(failure) } }
                }
                val f = failure
                if (f == null) {
                    slow.answered(slowKey(req), id)
                    return@flow
                }
                // Only a miss of the engine's whole wait counts; one cut short by the turn limit says little.
                if (timedOut && waitMs >= fullWait) slow.timedOut(slowKey(req), id)
                previous = id
                lastError = "${id.label} failed: $f"
            }
            emit(
                RouterEvent.Event(
                    previous,
                    ChatEvent.Error(if (d.order.size == 1) lastError else "All engines failed. Last: $lastError"),
                ),
            )
        } finally {
            streamsJob.cancel()
        }
    }

    /** True when [e] is only the echo of our own cancel (a cancellation in the cause chain, or an I/O "Canceled"). */
    private fun isCancelInduced(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is CancellationException || (it is java.io.IOException && it.message?.contains("cancel", ignoreCase = true) == true)
    }

    /**
     * [req]'s history with the memory, screen and decision frame blocks for [id] as SYSTEM messages
     * after the leading ones; unchanged without them. For Open WebUI every message first has the turn's local-only values
     * masked ([MemoryContextBlocks.redact]), so an earlier on-device reply that quoted one does not
     * carry it there. Only this per-engine copy changes; the stored rows and [RouteRequest.history] do not.
     */
    private fun historyFor(id: EngineId, req: RouteRequest): List<ChatMsg> {
        val mem = req.memory
        // Rows tagged local-only (screen turns and replies built on them) never go to Open WebUI.
        // Rows that carry an attachment never go either (#149), and older images replay as text only.
        val visible = if (id == EngineId.OWUI) {
            ImageInput.cloudSafe(req.history).filterNot { it.localOnly }
        } else ImageInput.replay(req.history)
        val history = if (mem != null && id == EngineId.OWUI && mem.localOnlyValues.isNotEmpty()) {
            visible.map { m -> mem.redact(m.content).let { if (it == m.content) m else m.copy(content = it) } }
        } else visible
        val blocks = listOfNotNull(
            mem?.forEngine(id)?.takeIf { !it.isEmpty }?.let { ChatMsg(Role.SYSTEM, it.text, memory = true) },
            screenBlockFor(id, req)?.let { ChatMsg(Role.SYSTEM, it.text, screen = true) },
            frameBlockFor(id, req.frame, req.frameCloudOk)?.let { ChatMsg(Role.SYSTEM, it) },
        )
        if (blocks.isEmpty()) return history
        val at = history.indexOfFirst { it.role != Role.SYSTEM }.let { if (it < 0) history.size else it }
        return history.take(at) + blocks + history.drop(at)
    }

    /**
     * Off-device (MCP) tools may join this turn: not private, no screen text, and no local-only row in
     * the history. A tool call sends arguments to another server, so it counts as leaving the phone.
     */
    private fun offDeviceToolsAllowed(req: RouteRequest): Boolean = req.offDeviceToolsAllowed()

    /** True when the turn carries screen text that may not leave the phone: Open WebUI is out of the question. */
    private fun screenLocalOnly(req: RouteRequest): Boolean = req.screen?.let { !it.cloudAllowed } == true

    /** The screen block [id] may see, or null. Open WebUI gets none unless the turn's screen rule allowed the cloud. */
    private fun screenBlockFor(id: EngineId, req: RouteRequest): ScreenContextBlock? {
        val screen = req.screen ?: return null
        if (id == EngineId.OWUI && !screen.cloudAllowed) return null
        return screen.forEngine(id).takeIf { !it.isEmpty }
    }

    /**
     * [history] fitted to [engine]'s context window (#143), after the memory block was added, so the
     * block and the SYSTEM messages stay whole and old turns go first. Engines without a window
     * (Open WebUI, Nano with its own character budget) get it unchanged.
     */
    /** The fitted history for [engine], and how many older exchanges came in as a summary (CC.3). */
    private suspend fun fitFor(engine: ChatEngine, history: List<ChatMsg>, cap: Int? = null): Pair<ContextBudget.Fit, Int> {
        val counter = RealTokenCounter(engine)
        // The user's context size may shrink the window; it can never grow it past what the engine loaded.
        val window = engine.contextTokens?.let { if (cap == null) it else minOf(it, cap) }
        if (window == null) {
            val total = ContextBudget.estimate(history, tokenCounter = counter::count)
            return ContextBudget.Fit(history, 0, 0, 0, if (counter.failed) ContextBudget.estimate(history) else total) to 0
        }
        val w = ContextBudget.windowFor(window, engine.replyTokens)
        var (source, keepFirst) = pruned(engine.id, history, w)
        var summarised = 0
        val c = compressor
        if (c != null && ContextBudget.estimate(history) > w.inputBudget) {
            // Summaries take at most a fifth of the prompt room (about 4 characters a token).
            c.summaryMessage(history, maxChars = w.inputBudget * 4 / 5)?.let { (msg, n) ->
                val at = source.indexOfFirst { it.role != Role.SYSTEM }.let { if (it < 0) source.size else it }
                source = c.withSummary(source, msg)
                keepFirst = keepFirst.map { if (it >= at) it + 1 else it }
                summarised = n
            }
        }
        val fit = ContextBudget.fit(source, w, tokenCounter = counter::count, keepFirst = keepFirst)
        // One fit never mixes real counts with estimates: if the counter gave out part way, size it all again.
        val out = if (counter.failed) ContextBudget.fit(source, w, keepFirst = keepFirst) else fit
        if (c != null) scheduleSummaries(c, engine.id, history, out.history)
        // A summary the fit could not keep did not reach the model.
        return out to (if (out.history.any { it.summary }) summarised else 0)
    }

    /** Only one summary job runs at a time; later turns find what it stored. */
    private val summarising = AtomicBoolean(false)

    /**
     * CC.3: summarises, off the turn, the blocks of [history] that the fit left out completely and that have no
     * summary yet, oldest first. Nothing happens without a summariser and a scope, or while a job runs.
     */
    private fun scheduleSummaries(c: ContextCompressor, id: EngineId, history: List<ChatMsg>, kept: List<ChatMsg>) {
        val run = summarise ?: return
        val scope = compressScope ?: return
        val todo = c.blocksToSummarise(history, kept)
        if (todo.isEmpty() || !summarising.compareAndSet(false, true)) return
        scope.launch {
            try {
                for (b in todo.take(MAX_SUMMARIES_PER_TURN)) {
                    val text = try {
                        run(ContextCompressor.prompt(b))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    } ?: break
                    c.remember(b, text)
                    onCompress(id, b.groups)
                }
            } finally {
                summarising.set(false)
            }
        }
    }

    /**
     * CC.1 + CC.2: [history] with older near-duplicate turn groups removed ([ContextPrune.dropDuplicates]),
     * and the USER indices (into the returned history) of older groups relevant to the current question,
     * best first ([ContextPrune.fillOrder]), for [ContextBudget.fit] to keep before the newest-first fill.
     * Runs only for a history estimated over [w]'s input budget, with an embedder present and a threshold
     * set; no embedder, no threshold, an embed failure or nothing similar changes nothing. Only engines with
     * a window get here, so Open WebUI never sees a pruned history.
     */
    private suspend fun pruned(id: EngineId, history: List<ChatMsg>, w: ContextBudget.Window): Pair<List<ChatMsg>, List<Int>> {
        val none = history to emptyList<Int>()
        val embed = pruneEmbed ?: return none
        val dupAt = runCatching { pruneDuplicateAt() }.getOrNull()?.takeIf { it > 0f && it <= 1f }
        val relAt = runCatching { pruneRelevantAt() }.getOrNull()?.takeIf { it > 0f && it <= 1f }
        if (dupAt == null && relAt == null) return none
        if (ContextBudget.estimate(history) <= w.inputBudget) return none
        val candidates = ContextPrune.candidates(history)
        if (candidates.isEmpty()) return none
        suspend fun vectorFor(text: String): FloatArray? =
            synchronized(pruneVectors) { pruneVectors[text] } ?: embed(text)?.also { synchronized(pruneVectors) { pruneVectors[text] = it } }
        val vectors = HashMap<String, FloatArray>()
        var query: FloatArray? = null
        try {
            for (g in candidates) {
                val text = ContextPrune.groupText(history, g)
                vectorFor(text)?.let { vectors[text] = it }
            }
            if (relAt != null) {
                val lastUser = history.indexOfLast { it.role == Role.USER }
                query = vectorFor(MemorySearch.cutText(history[lastUser].content))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return none
        }
        if (vectors.isEmpty()) return none
        // Vectors are looked up by group text, so they stay right after Rule 1 shifts the indices.
        val r = if (dupAt != null && vectors.size >= 2) {
            ContextPrune.dropDuplicates(history, { g -> vectors[ContextPrune.groupText(history, g)] }, dupAt)
        } else {
            ContextPrune.Result(history, 0, 0)
        }
        val out = r.history
        val keepFirst = if (relAt != null && query != null) {
            ContextPrune.relevant(out, { g -> vectors[ContextPrune.groupText(out, g)] }, query, relAt).map { it.first }
        } else {
            emptyList()
        }
        if (r.pruned || keepFirst.isNotEmpty()) onPrune(id, r.removedGroups, r.removedMessages, keepFirst.size)
        return out to keepFirst
    }

    /**
     * Turn-group vectors by group text, newest use kept. Keyed by text because stored messages carry no id
     * yet; the same exchange embeds once per app run, and an edited exchange gets a new key.
     */
    private val pruneVectors = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > PRUNE_CACHE_MAX
    }

    /**
     * The engine's real token count (#301), each text counted once. After the first null (no model
     * loaded, or the native runtime busy with another turn) it answers null for the rest of the fit.
     */
    private class RealTokenCounter(private val engine: ChatEngine) {
        private val seen = HashMap<String, Int>()
        var failed = false
            private set

        fun count(text: String): Int? {
            if (failed) return null
            seen[text]?.let { return it }
            val n = runCatching { engine.countTokens(text) }.getOrNull()
            if (n == null) {
                failed = true
                return null
            }
            seen[text] = n
            return n
        }
    }

    /** [fit]'s size by part (#144). Numbers only; reading the backend word must not fail the turn. */
    private fun promptSized(engine: ChatEngine, fit: ContextBudget.Fit, cap: Int? = null): PromptSized {
        val parts = PromptParts.of(fit.history).mapValues { it.value.tokens }
        val backend = runCatching { engine.backendLabel }.getOrNull()
        val file = runCatching { engine.modelFileLabel }.getOrNull()?.let(TurnStats::fileWord)?.takeIf { it.isNotEmpty() }
        val window = engine.contextTokens?.let { if (cap == null) it else minOf(it, cap) }
        return PromptSized(parts, parts.values.sum(), window, fit.noticeCount, backend, file)
    }

    private fun waitText(ms: Long): String = if (ms >= 1000 && ms % 1000 == 0L) "${ms / 1000} s" else "$ms ms"

    /**
     * Whether [id]'s engine is ready. A probe that throws, even a java.lang.Error such as an
     * ExceptionInInitializerError from an on-device SDK, counts as not available so that engine is skipped.
     */
    private suspend fun isAvailable(id: EngineId): Boolean {
        val engine = engines[id] ?: return false
        val start = nowMillis()
        probeCooldown[id]?.let { until -> if (start < until) return false else probeCooldown.remove(id) }
        // The probe runs detached, so a probe that blocks a thread instead of suspending (a blocking HTTP
        // call, a binder call) still cannot hold the turn: on timeout it is cancelled and left behind.
        val probe = probeScope.async {
            try {
                engine.available()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                false
            }
        }
        val answer: Boolean? = try {
            withTimeoutOrNull(config.probeTimeoutMs) { probe.await() }
        } catch (e: CancellationException) {
            probe.cancel()
            throw e
        }
        if (answer == null) probe.cancel()
        val took = nowMillis() - start
        if (answer == null) {
            probeCooldown[id] = nowMillis() + config.probeCooldownMs
            runCatching { onProbe(id, took, true) }
            return false
        }
        if (took >= SLOW_PROBE_LOG_MS) runCatching { onProbe(id, took, false) }
        return answer
    }

    /** True when every turn fits Nano's prompt whole; otherwise Nano would keep only a turn's end. */
    private fun nanoFits(history: List<ChatMsg>): Boolean =
        history.none { it.role != Role.SYSTEM && it.content.length > config.nanoMaxTurnChars }

    private suspend fun localChain(gemmaForTools: Boolean, tokens: Int, preferred: EngineId?, nanoFits: Boolean): List<EngineId> {
        val nanoOk = nanoFits && isAvailable(EngineId.NANO)
        val gemmaOk = isAvailable(EngineId.GEMMA)
        val ggufOk = isAvailable(EngineId.GGUF)
        val base = when {
            // A tool turn belongs to the only local engine that can call tools. A picked Nano or
            // GGUF must not take it, and neither may answer after Gemma fails (#282).
            gemmaForTools -> listOf(EngineId.GEMMA)
            preferred != null -> listOf(preferred) + listOf(EngineId.GEMMA, EngineId.NANO, EngineId.GGUF).filter { it != preferred }
            tokens <= config.nanoTokenLimit -> listOf(EngineId.NANO, EngineId.GEMMA, EngineId.GGUF)
            else -> listOf(EngineId.GEMMA, EngineId.NANO, EngineId.GGUF)
        }
        return base.filter {
            (it == EngineId.NANO && nanoOk) ||
                (it == EngineId.GEMMA && gemmaOk) ||
                (it == EngineId.GGUF && ggufOk)
        }
    }

    companion object {
        /**
         * What the user reads when no engine can take the turn. It points at the on-device model, which is
         * the fix in every case. While Open WebUI is paused it is not named at all (the route reason, which
         * says "Open WebUI paused", stays in Status > Last route).
         */
        internal fun noEngineMessage(reason: String, owuiPaused: Boolean): String =
            if (owuiPaused) "No on-device model is ready. Download or pick one in Settings > Models."
            else "No engine available ($reason). Download or pick an on-device model in Settings > Models, or set up Open WebUI there."

        /** Probes that answer but take at least this long are still logged, to spot slow services. */
        const val SLOW_PROBE_LOG_MS = 500L

        /** Blocks summarised after one turn at most; the rest wait for the next turn (CC.3). */
        const val MAX_SUMMARIES_PER_TURN = 2

        /** Turn-group vectors kept for the CC.1 prune; older ones are embedded again when needed. */
        const val PRUNE_CACHE_MAX = 512

        /** Rough size estimate: ~4 characters per token. */
        fun estimateTokens(history: List<ChatMsg>): Int = history.sumOf { it.content.length } / 4 + 1
    }
}

/**
 * The frame [id] may see, or null. On-device engines always get it; Open WebUI gets it only after the
 * user agreed. A blank frame is never attached.
 */
internal fun frameBlockFor(id: EngineId, frame: String?, cloudOk: Boolean): String? =
    frame?.takeIf { it.isNotBlank() && (id != EngineId.OWUI || cloudOk) }

/**
 * Off-device tools (MCP, and the gate web_search and fetch_url check) may join this turn: not private, no screen
 * text, no local-only history row, no picture and no reply made from one (picture turns never leave the phone,
 * Chi 2026-12-17; found by the cloud-boundary table, hardening H7), and no local-only memory value in the prompt.
 */
internal fun RouteRequest.offDeviceToolsAllowed(): Boolean =
    !private && screen == null &&
        history.none { it.localOnly || it.imageDerived || it.attachments.isNotEmpty() } &&
        memory?.localOnlyValues.isNullOrEmpty()

/**
 * Closed while any turn that must stay on the phone is running. MCP tool runners check it before
 * every call, so a tool name the model invents or an engine that ignores the offered list still
 * cannot send that turn's content off the phone.
 */
object OffDeviceToolGate {
    private val closedBy = java.util.concurrent.atomic.AtomicInteger(0)
    fun enter() { closedBy.incrementAndGet() }
    fun exit() { closedBy.updateAndGet { (it - 1).coerceAtLeast(0) } }
    val open: Boolean get() = closedBy.get() == 0
}
