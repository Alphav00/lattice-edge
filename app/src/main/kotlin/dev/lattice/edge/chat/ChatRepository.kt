package dev.lattice.edge.chat

import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.MessageDao
import dev.lattice.edge.data.SessionDao
import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.data.SessionSummary
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.router.FallbackPolicy
import dev.lattice.edge.router.FirstTokenTimes
import dev.lattice.edge.router.FallbackWaits
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.decision.DecisionFrame
import dev.lattice.edge.dream.DreamLease
import dev.lattice.edge.debug.TurnRecorder
import dev.lattice.edge.model.ChatPreset
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.screen.LocalOnlyRows
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.screen.ScreenTurn
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import dev.lattice.edge.router.ReplyTracker
import dev.lattice.edge.router.StreamThrottle
import dev.lattice.edge.router.StoredReply
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ToolCallRecord(
    val id: String = "",
    val name: String,
    val arguments: String = "",
    val result: String? = null,
    /** Server name for an MCP tool call (Connections); null for local tools. */
    val server: String? = null,
)

data class StreamingReply(
    val text: String = "",
    val reasoning: String = "",
    val toolCalls: List<ToolCallRecord> = emptyList(),
    val engine: EngineId? = null,
    val fallbackFrom: EngineId? = null,
    val reason: String? = null,
    val toolNote: String? = null,
    /** Why the router switched engines, e.g. "Gemini Nano failed: no reply within 20 s". */
    val switchReason: String? = null,
    /**
     * This turn must stay on the phone (screen text or an image, or on-device rows in its history that
     * the answering engine saw): the same test as the mark on the stored row ([LocalOnlyRows.taints]).
     * It starts as `screen != null || historyHadMarked`, the only cases in which the reply can be
     * marked, and is worked out again once the answering engine is known.
     * Both voices run on the phone, so such a reply may be read aloud.
     */
    val onDeviceOnly: Boolean = false,
)

/** Fallback settings for one chat after merging its overrides with the app defaults. */
fun effectiveFallback(
    s: AppSettings, session: SessionEntity?, gemmaOnCpuFallback: Boolean = false,
    engineLoaded: (EngineId) -> Boolean = { true },
): FallbackPolicy {
    // #274: waits from measured first-token times; Gemma's fixed 60 s only while it has no measurement.
    val measured = FallbackWaits.measured(
        basePolicy(s, session), FirstTokenTimes.parse(s.ttftSamples), { id -> samplesBackend(id, s) }, engineLoaded,
    )
    return if (EngineId.GEMMA in measured.engineWaitMillis) measured
    else FallbackWaits.forGemma(measured, s.backend, gemmaOnCpuFallback)
}

/** The backend word turn samples are stored under: Gemma's chosen backend, none for the other engines. */
private fun samplesBackend(id: EngineId, s: AppSettings): String? = if (id == EngineId.GEMMA) s.backend.name else null

private fun basePolicy(s: AppSettings, session: SessionEntity?): FallbackPolicy = FallbackPolicy(
    enabled = session?.fallbackEnabled ?: s.fallbackEnabled,
    pin = when (val p = session?.pin) {
        null -> s.fallbackPin
        "AUTO" -> null
        else -> runCatching { EngineId.valueOf(p) }.getOrNull()
    },
    waitMillis = (session?.waitSeconds ?: s.fallbackWaitSeconds) * 1000L,
)

/** Pulls the "switched: ..." part out of a stored routeReason. */
fun switchReasonOf(routeReason: String?): String? =
    routeReason?.split("; ")?.firstOrNull { it.startsWith(SWITCH_PREFIX) }?.removePrefix(SWITCH_PREFIX)

private const val SWITCH_PREFIX = "switched: "

/**
 * The one conversation shared by every engine. Each send stores the user message, routes it,
 * streams the reply into [streaming], then stores the reply tagged with the engine that answered.
 * Switching engines never loses history because history is read from Room, not from an engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepository(
    private val dao: MessageDao,
    private val sessions: SessionDao,
    private val router: Router,
    private val settings: SettingsRepository,
    /** Debug panel (#61): timings and errors of each turn; never prompt or reply text. */
    private val debugLog: DebugLog? = null,
    /** True while Gemma runs on its internal CPU fallback (#68); read without blocking. */
    private val gemmaOnCpuFallback: () -> Boolean = { false },
    /** Memory Store context for each turn, when Settings > "Use memories in chat" is on; null = never. */
    private val memory: ChatMemory? = null,
    /** Cancels a dream that holds Gemma before this turn routes; null in tests that need no dreaming. */
    private val dreamLease: DreamLease? = null,
    /** The answering engine's model load time for the turn, by engine name (#144 loadMs). */
    private val loadMsOf: (String) -> Long? = { null },
    /** Whether the engine's model is loaded now (#274: a cold engine's wait includes its load time). */
    private val engineLoaded: (EngineId) -> Boolean = { true },
    /** The loaded on-device engine window that caps turn context, or null when none is loaded. */
    private val localWindowTokens: () -> Int? = { null },
    /** The open decision frame as stored JSON, or null; read fresh on every turn. */
    private val frameJson: suspend () -> String? = { null },
    /** The MCP server name for a qualified tool name, or null for a local tool. */
    private val mcpServerOf: (String) -> String? = { null },
    /**
     * Called after regenerate, edit or delete changed a session's stored history (UI.2), with the lock held.
     * The app uses it to drop anything it keyed on the old history.
     */
    private val onHistoryChanged: suspend (Long) -> Unit = {},
    /**
     * Called with the session after a turn's reply is stored without error and outside Private mode: the
     * background model forms memory proposals in the gap that follows (LiveMemoryFormer). Must return at once.
     */
    private val onTurnStored: (Long) -> Unit = {},
) {
    /** The current session id, or 0 before the first chat exists. */
    val currentSessionId: Flow<Long> = settings.flow.map { it.currentSessionId }.distinctUntilChanged()

    val messages: Flow<List<MessageEntity>> = currentSessionId.flatMapLatest { dao.observeSession(it) }
    val currentSession: Flow<SessionEntity?> = currentSessionId.flatMapLatest { sessions.observe(it) }
    val sessionList: Flow<List<SessionSummary>> = sessions.observeSummaries()

    /** Returns the current session, creating or adopting one when none is selected. */
    suspend fun ensureSession(): Long {
        val id = settings.snapshot().currentSessionId
        if (id != 0L && sessions.get(id) != null) return id
        val adopt = sessions.latestId() ?: sessions.insert(SessionEntity(title = "New chat"))
        settings.setCurrentSession(adopt)
        return adopt
    }

    suspend fun newSession(): Long {
        val id = sessions.insert(SessionEntity(title = "New chat"))
        settings.setCurrentSession(id)
        return id
    }

    suspend fun switchTo(id: Long) = settings.setCurrentSession(id)

    suspend fun rename(id: Long, title: String) {
        val s = sessions.get(id) ?: return
        sessions.update(s.copy(title = title.trim().ifBlank { s.title }.take(60)))
    }

    suspend fun clear(id: Long) = dao.clearSession(id)

    /** Deletes a session and its messages; the newest remaining session becomes current. */
    suspend fun delete(id: Long) {
        dao.clearSession(id)
        sessions.delete(id)
        settings.setChatPreset(id, null)
        if (settings.snapshot().currentSessionId == id) settings.setCurrentSession(sessions.latestId() ?: sessions.insert(SessionEntity(title = "New chat")))
    }

    /** Per-chat fallback override; pass null fields to inherit the app default. */
    suspend fun setSessionFallback(id: Long, enabled: Boolean?, pin: String?, waitSeconds: Int?) {
        val s = sessions.get(id) ?: return
        sessions.update(s.copy(fallbackEnabled = enabled, pin = pin, waitSeconds = waitSeconds))
    }

    private val _streaming = MutableStateFlow<StreamingReply?>(null)
    val streaming: StateFlow<StreamingReply?> = _streaming.asStateFlow()

    private val oneAtATime = Mutex()

    private val _finished = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
    /** One value per finished turn (app, notification or overlay): true when it was saved as an error row. */
    val finished: SharedFlow<Boolean> = _finished.asSharedFlow()

    /**
     * Sends [text] and returns the reply as saved (an error row when it did not finish).
     * [systemExtra] (#115: an overlay quick-macro instruction) is appended to the system header for this
     * turn only; it is not stored. Null leaves the request exactly as before.
     * [screen] (#123) is the visible text of the app Val was opened over, already redacted and checked against
     * the per-app SCREEN rule by the caller. It is turn-only like [systemExtra]: never stored, never in a stored row.
     * A turn with [screen] runs without tools, and on-device only unless the rule allowed the cloud ([ScreenTurn.attach]).
     */
    suspend fun send(text: String, systemExtra: String? = null, screen: ScreenContextBlocks? = null): StoredReply = oneAtATime.withLock {
        val session = ensureSession()
        val s = settings.snapshot()
        val sessionRow = sessions.get(session)
        // Private mode as this turn runs it: written on both rows so dreaming (phase 3) can leave them out.
        val turnPrivate = s.privateMode
        // A screen turn's rows stay on the phone (#123): marked now, and the Router keeps marked rows from reaching any web or MCP tool.
        val userId = dao.insert(MessageEntity(
            role = Role.USER.name, content = text, sessionId = session,
            routeReason = if (screen != null) LocalOnlyRows.MARKER else null,
            isPrivate = turnPrivate,
        ))
        // A new chat is named after its first message.
        if (sessionRow != null && sessionRow.title == "New chat") sessions.update(sessionRow.copy(title = text.trim().take(40)))
        sessions.touch(session)
        runTurn(session, s, userId, text, systemExtra, screen, turnPrivate)
    }

    /**
     * Regenerate (UI.2): answers the USER message before [replyId] again, replacing the newest reply.
     * The question keeps its marks: one asked privately or marked on-device only is answered privately
     * (web and MCP tools stay off) whatever Private mode says now. Throws [EditRefused] when [ChatEdits] refuses.
     */
    suspend fun regenerate(replyId: Long): StoredReply = oneAtATime.withLock {
        val session = ensureSession()
        val plan = ChatEdits.regenerate(dao.sessionRows(session), replyId)
        if (plan is ChatEdits.Plan.Refused) throw EditRefused(plan.reason)
        plan as ChatEdits.Plan.Go
        val user = requireNotNull(plan.user)
        applyEdit(session, "regenerate", plan.deleteIds, plan.rule)
        val s = settings.snapshot()
        runTurn(session, s, user.id, user.content, null, null, keepsPrivate(user, s))
    }

    /**
     * Edit (UI.2): replaces the USER message [userMsgId] and everything after it with [newText], sent as a
     * new turn. The new row keeps the old one's marks (private, on-device only). Throws [EditRefused].
     */
    suspend fun edit(userMsgId: Long, newText: String): StoredReply = oneAtATime.withLock {
        val session = ensureSession()
        val plan = ChatEdits.edit(dao.sessionRows(session), userMsgId, newText)
        if (plan is ChatEdits.Plan.Refused) throw EditRefused(plan.reason)
        plan as ChatEdits.Plan.Go
        val old = requireNotNull(plan.user)
        applyEdit(session, "edit", plan.deleteIds, plan.rule)
        val s = settings.snapshot()
        val private = keepsPrivate(old, s)
        val userId = dao.insert(MessageEntity(
            role = Role.USER.name, content = newText, sessionId = session,
            routeReason = LocalOnlyRows.MARKER.takeIf { LocalOnlyRows.isMarked(old.routeReason) },
            isPrivate = private,
        ))
        sessions.touch(session)
        runTurn(session, s, userId, newText, null, null, private)
    }

    /**
     * Delete (UI.2): a reply goes alone; a USER message goes with its replies. Returns the rows removed.
     * Waits for a running turn to finish (the UI offers Delete only when nothing streams). Throws [EditRefused] when [ChatEdits] refuses.
     */
    suspend fun deleteMessage(id: Long): Int = oneAtATime.withLock {
        val session = ensureSession()
        val plan = ChatEdits.delete(dao.sessionRows(session), id)
        if (plan is ChatEdits.Plan.Refused) throw EditRefused(plan.reason)
        plan as ChatEdits.Plan.Go
        applyEdit(session, "delete", plan.deleteIds, plan.rule)
        plan.deleteIds.size
    }

    private suspend fun applyEdit(session: Long, what: String, ids: List<Long>, rule: String) {
        dao.deleteMessages(ids)
        onHistoryChanged(session)
        // The rule that chose the rows is named, so the log says why rows went (#457). Never their text.
        debugLog?.add("history", detail = "$what: ${ids.size} rows removed; rule=$rule")
    }

    /** A question asked privately or marked on-device only stays private when answered again. */
    private fun keepsPrivate(user: MessageEntity, s: AppSettings): Boolean =
        s.privateMode || user.isPrivate || LocalOnlyRows.isMarked(user.routeReason)

    /** Routes the turn whose USER row [userId] is already stored, streams it and stores the reply. */
    private suspend fun runTurn(
        session: Long, s: AppSettings, userId: Long, text: String,
        systemExtra: String?, screen: ScreenContextBlocks?, turnPrivate: Boolean,
    ): StoredReply {
        // The open decision stays out of the stored rows. The Router attaches it to the engines that may
        // see it: on-device always. It goes in only when the chat
        // is the Decision helper, or the message points at the same decision (two points, not one word).
        val now = System.currentTimeMillis()
        val gen = s.genDefaults.overriddenBy(s.chatGenOptions[session])
        val window = ContextBudget.effectiveWindow(gen.contextTokens, localWindowTokens())
        val openFrame = DecisionFrame.decode(frameJson())
            ?.takeIf { it.isFresh(now) && (s.chatPresets[session] == ChatPreset.DECISION || it.relevantTo(text)) }
        // #483: bound systemPrompt plus AGENTS.md to the window so the current user turn is not starved.
        val systemHeader = ContextBudget.capSystemHeader(
            listOfNotNull(
                s.systemPrompt.trim().takeIf { it.isNotEmpty() },
                s.agentsMd.trim().takeIf { it.isNotEmpty() }?.let { "AGENTS.md:\n$it" },
                s.chatPresets[session]?.instruction,
                systemExtra?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString("\n\n"),
            ContextBudget.systemHeaderMaxChars(window),
        )
        val rows = dao.recentForHistory(session, HISTORY_LIMIT)
        val historyHadMarked = rows.any { LocalOnlyRows.isMarked(it.routeReason) }
        val dbHistory = rows.map {
            ChatMsg(
                Role.valueOf(it.role), it.content, it.engine?.let { e -> runCatching { EngineId.valueOf(e) }.getOrNull() },
                localOnly = LocalOnlyRows.isMarked(it.routeReason),
            )
        }
        val history = if (systemHeader.isNotEmpty()) listOf(ChatMsg(Role.SYSTEM, systemHeader)) + dbHistory else dbHistory
        // On-device-only until the answering engine is known (then: LocalOnlyRows.taints), so a remote voice
        // is never picked on an early guess.
        var reply = StreamingReply(onDeviceOnly = screen != null || historyHadMarked)
        val thinkingOff = gen.thinking == false
        val tracker = ReplyTracker(hideErrorText = screen != null)
        // Hardening H4/H3: thinking is appended to a builder, and token events publish the reply at most once per
        // StreamThrottle interval; any other event publishes at once with the text so far.
        val reasoning = StringBuilder()
        val throttle = StreamThrottle()
        val turnRecorder = debugLog?.let { TurnRecorder(it, maxErrorChars = if (screen != null) 0 else DebugLog.MAX_DETAIL, loadMsOf = loadMsOf) }
        var thrown: String? = null
        var cancelled = false
        lateinit var stored: StoredReply
        _streaming.value = reply
        var request: RouteRequest? = null
        // Chat wins the model: a running dream on Gemma is cancelled before the Router takes it.
        dreamLease?.chatStarted()
        // Messages the answering engine's window left out (#143), shown as "trimmed: N" in the route reason.
        var trimmed: Int? = null
        // Older exchanges that reached the model as a summary (CC.3), shown as "summarised: N" in the route reason.
        var summarised: Int? = null
        try {
            val base = RouteRequest(history, s.routeMode, turnPrivate, s.toolsEnabled, s.choice, effectiveFallback(s, sessions.get(session), gemmaOnCpuFallback(), engineLoaded),
                conversationId = "chat:$session", toolsWanted = s.chatPresets[session] == ChatPreset.DECISION,
                frame = openFrame?.render(now),
                // The context size the user set for this chat; the Router fits the history to it.
                contextTokens = window)
            val withMemory = memory?.attach(base, s.memoryInChat) ?: base
            val req = if (screen == null) withMemory else {
                debugLog?.add("screen", detail = screen.logWords())
                ScreenTurn.attach(withMemory, screen)
            }
            request = req
            router.run(req).collect { ev ->
                tracker.on(ev)
                turnRecorder?.on(ev)
                reply = when (ev) {
                    is RouterEvent.Started -> reply.copy(
                        engine = ev.engine, reason = ev.decision.reason,
                        onDeviceOnly = LocalOnlyRows.taints(screen != null, historyHadMarked),
                    )
                    is RouterEvent.ContextTrimmed -> { trimmed = ev.turns; summarised = ev.summarised.takeIf { it > 0 }; reply }
                    is RouterEvent.FellBack -> { trimmed = null; reasoning.setLength(0); reply.copy(
                        text = tracker.text, reasoning = "", toolCalls = emptyList(),
                        engine = ev.to, fallbackFrom = reply.fallbackFrom ?: ev.from,
                        onDeviceOnly = LocalOnlyRows.taints(screen != null, historyHadMarked),
                        switchReason = listOfNotNull(reply.switchReason, ev.reason.takeIf { screen == null }).joinToString(", then ").ifEmpty { null },
                    ) }
                    is RouterEvent.Event -> when (val e = ev.event) {
                        is ChatEvent.Token -> reply
                        // Thinking off (#51): no reasoning block is shown or stored.
                        is ChatEvent.Thinking -> { if (!thinkingOff) reasoning.append(e.text); reply }
                        is ChatEvent.ToolCall -> reply.copy(
                            toolCalls = reply.toolCalls + ToolCallRecord(e.id, e.name, e.argumentsJson, server = mcpServerOf(e.name)),
                            toolNote = listOfNotNull(reply.toolNote, e.name).joinToString(", "),
                        )
                        is ChatEvent.ToolResult -> {
                            val idx = reply.toolCalls.indexOfLast { (e.id.isNotBlank() && it.id == e.id) || (it.name == e.name && it.result == null) }
                            val updated = if (idx >= 0) {
                                reply.toolCalls.toMutableList().also { it[idx] = it[idx].copy(result = e.output) }
                            } else {
                                reply.toolCalls + ToolCallRecord(e.id, e.name, result = e.output, server = mcpServerOf(e.name))
                            }
                            reply.copy(toolCalls = updated)
                        }
                        is ChatEvent.Error -> reply
                        is ChatEvent.Working -> reply.copy(toolNote = reply.toolNote ?: e.note)
                        ChatEvent.Done -> reply
                    }
                }
                val streamed = ev is RouterEvent.Event && (ev.event is ChatEvent.Token || ev.event is ChatEvent.Thinking)
                if (!streamed) throttle.mark()
                if (!streamed || throttle.due()) {
                    reply = reply.copy(text = tracker.text, reasoning = reasoning.toString())
                    _streaming.value = reply
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true
            throw e
        } catch (e: Exception) {
            thrown = e.message ?: e.javaClass.simpleName
            debugLog?.add("error", detail = if (screen != null) "chat turn failed" else "chat turn failed: $thrown")
        } finally {
            withContext(NonCancellable) {
                dreamLease?.chatEnded()
                stored = tracker.finish(thrown, cancelled)
                // Records and lexicon entries the engine that answered was given (its own block: local-only ones
                // also keep off-device tools off). Not on an error row: there the engine is only the last one tried.
                val memoryUsed = reply.engine?.let { request?.memory?.forEngine(it) }?.let { it.used + it.lexiconUsed }?.takeIf { it > 0 && !stored.isError }
                val taint = LocalOnlyRows.taints(screen != null, historyHadMarked)
                // Read aloud by a remote voice never when the row is marked (the voice server would get the text).
                stored = stored.copy(onDeviceOnly = taint)
                if (taint && screen == null) dao.setRouteReason(userId, LocalOnlyRows.MARKER)
                dao.insert(
                    MessageEntity(
                        role = Role.ASSISTANT.name,
                        content = stored.content,
                        engine = reply.engine?.name,
                        fallbackFrom = reply.fallbackFrom?.name,
                        routeReason = listOfNotNull(
                            reply.reason, reply.switchReason?.let { SWITCH_PREFIX + it }, reply.toolNote?.let { "tools: $it" },
                            memoryUsed?.let { MEMORY_PREFIX + it }, trimmed?.let { "trimmed: $it" }, summarised?.let { SUMMARY_PREFIX + it },
                            LocalOnlyRows.MARKER.takeIf { taint },
                        ).joinToString("; "),
                        isError = stored.isError,
                        sessionId = session,
                        // From the builder, not [reply]: the last thinking tokens may not have been published yet.
                        reasoning = reasoning.toString().takeIf { it.isNotBlank() },
                        // The frame holds the user's own words and lives in the Decide store with its own
                        // TTL (#300). It is never copied into a message row: the tool name stays, the text does not.
                        toolCallsJson = reply.toolCalls.takeIf { it.isNotEmpty() }
                            ?.map { if (it.name == LocalTools.FRAME) it.copy(arguments = "", result = null) else it }
                            ?.let { Json.encodeToString(it) },
                        isPrivate = turnPrivate,
                    ),
                )
                _finished.tryEmit(stored.isError)
                _streaming.value = null
            }
        }
        if (!stored.isError && !turnPrivate) runCatching { onTurnStored(session) }
        runCatching { recordFirstToken(turnRecorder?.stats) }
        return stored
    }

    /** #274: keeps this turn's first-token and load time (numbers only) for the measured fallback waits. */
    private suspend fun recordFirstToken(stats: TurnStats?) {
        val st = stats ?: return
        val id = runCatching { EngineId.valueOf(st.engine) }.getOrNull() ?: return
        val s = settings.snapshot()
        val key = FirstTokenTimes.key(id, samplesBackend(id, s))
        val next = FirstTokenTimes.record(FirstTokenTimes.parse(s.ttftSamples), key, st.ttftMs, st.loadMs)
        settings.setTtftSamples(FirstTokenTimes.encode(next))
    }

    private companion object { const val HISTORY_LIMIT = 40 }

}
