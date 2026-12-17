package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultLabelStyle
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.ColdOccultPanelShape
import dev.lattice.edge.ui.theme.ColdOccultTileShape
import dev.lattice.edge.ui.theme.coldOccultPanel
import dev.lattice.edge.ui.theme.coldOccultPrimaryGlow
import dev.lattice.edge.ui.theme.coldOccultWell
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.AnnotatedString
import dev.lattice.edge.ui.theme.signalBorder
import kotlinx.coroutines.delay
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.hash.sha256
import kotlinx.coroutines.Dispatchers
import java.util.UUID
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.height
import dev.lattice.edge.ui.components.MoreButton
import dev.lattice.edge.chat.EditRefused
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role as SemRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import android.provider.Settings
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.screen.LocalOnlyRows
import dev.lattice.edge.service.AssistantService
import dev.lattice.edge.overlay.AvatarOverlay
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.AeroPanelShape
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.HellscapeChipShape
import dev.lattice.edge.ui.theme.HellscapePanelShape
import dev.lattice.edge.ui.theme.HellscapeTileShape
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.hellscapeGlassCard
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.prismEdge
import dev.lattice.edge.chat.StreamingReply
import dev.lattice.edge.chat.ToolCallRecord
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.ui.theme.CodeStyle
import kotlinx.serialization.json.Json
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.OwuiModel
import dev.lattice.edge.model.ChatPreset
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.chat.switchReasonOf
import dev.lattice.edge.chat.memoryNoteOf
import dev.lattice.edge.chat.summaryNoteOf
import dev.lattice.edge.chat.ChatReactions
import dev.lattice.edge.chat.RetryGate
import dev.lattice.edge.chat.gatedEffectKeys
import dev.lattice.edge.chat.newestAssistantId
import dev.lattice.edge.chat.retryBlockReason
import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.ReactionEffect
import dev.lattice.edge.ui.memory.MemoryProposal
import dev.lattice.edge.ui.memory.humanMessage
import dev.lattice.edge.ui.components.CopiedToast
import dev.lattice.edge.ui.components.CopyButton
import dev.lattice.edge.ui.components.EngineSigil
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.RouteBadge
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.tts.PlaybackState
import dev.lattice.edge.tts.SpeechController
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.launch
import dev.lattice.edge.ui.theme.InstrumentSize

@Composable
fun ChatScreen(
    graph: AppGraph,
    prefillInput: String? = null,
    onConsumedPrefill: () -> Unit = {},
    /** Propose memory effect: opens the Memory editor prefilled from a reply (AppRoot shows it). */
    onProposeMemory: (MemoryProposal) -> Unit = {},
    /** Opens the decision helper's own screen (AppRoot shows it). */
    onOpenDecide: () -> Unit = {},
) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val messages by graph.chat.messages.collectAsStateWithLifecycle(initialValue = emptyList())
    val streaming by graph.chat.streaming.collectAsStateWithLifecycle()
    val queuedConfirmations by graph.broker.queuedRequests.collectAsStateWithLifecycle()
    val sessions by graph.chat.sessionList.collectAsStateWithLifecycle(initialValue = emptyList())
    val current by graph.chat.currentSession.collectAsStateWithLifecycle(initialValue = null)
    var models by remember { mutableStateOf<List<OwuiModel>>(emptyList()) }
    val localModelError by graph.coordinator.localModelError.collectAsStateWithLifecycle()
    val decision by graph.router.lastDecision.collectAsStateWithLifecycle(initialValue = null)
    val context = LocalContext.current
    val playback by graph.speech.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val sessionId by graph.chat.currentSessionId.collectAsStateWithLifecycle(initialValue = 0L)
    val reactionsByMessage by remember(sessionId) { graph.reactions.observeSession(sessionId) }
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val lexicon by remember { graph.reactions.observeLexicon() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val useCounts by remember { graph.reactions.observeUseCounts() }.collectAsStateWithLifecycle(initialValue = emptyMap())
    var ask by remember { mutableStateOf<ReactionAsk?>(null) }
    var reactionNote by remember { mutableStateOf<String?>(null) }
    // Every turn Chat starts holds this while it runs, so a Retry never doubles a turn (see RetryGate).
    val retryGate = remember { RetryGate() }
    val currentMessages by rememberUpdatedState(messages)
    // The turn that is running now, so the user can stop it (UI.1).
    var turnJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // App scope: the reply keeps streaming if the user switches tabs.
    // A new turn stops read-aloud; with auto-speak on (off by default) the reply is read sentence by sentence as it streams (#126).
    // Remembered (like the reaction callbacks below) so streamed tokens do not hand every row a new lambda.
    val send: (String) -> Unit = remember(graph) {
        { text ->
            graph.speech.stopAll()
            retryGate.beginSend()
            // The job is kept so the user can stop this turn: cancelling it ends the turn at the engine.
            turnJob = graph.appScope.launch {
                try {
                    graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.send(text) }
                } finally {
                    retryGate.end()
                }
            }
        }
    }
    // Retry effect: re-sends the last user turn, only from the newest reply and only while nothing streams
    // or is starting; otherwise it is dropped with a short note. ChatRepository.send always stores the
    // text it sends, so the retried turn appears again as a new user row (same text) followed by the new
    // reply; the earlier user row and reply stay as they were.
    val retry: (Long) -> Unit = remember(graph) {
        { messageId ->
            when (val d = retryGate.tryRetry(currentMessages, messageId, graph.chat.streaming.value != null)) {
                is RetryGate.Decision.Blocked -> {
                    reactionNote = d.reason
                }
                is RetryGate.Decision.Go -> {
                    graph.speech.stopAll()
                    turnJob = graph.appScope.launch {
                        try {
                            graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.send(d.text) }
                        } finally {
                            retryGate.end()
                        }
                    }
                }
            }
        }
    }
    // Explain effect: "Explain your last answer." as a new user turn, under the same gate as Retry.
    val explain: (Long) -> Unit = remember(graph) {
        { messageId ->
            when (val d = retryGate.tryExplain(currentMessages, messageId, graph.chat.streaming.value != null)) {
                is RetryGate.Decision.Blocked -> {
                    reactionNote = d.reason
                }
                is RetryGate.Decision.Go -> {
                    graph.speech.stopAll()
                    turnJob = graph.appScope.launch {
                        try {
                            graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.send(d.text) }
                        } finally {
                            retryGate.end()
                        }
                    }
                }
            }
        }
    }
    // Regenerate / edit / delete (UI.2): one at a time under the same gate as a send, never while a
    // reply streams. A refusal (not the newest reply, row gone) shows as a short note.
    val runEdit: (suspend () -> Unit) -> Unit = remember(graph) {
        { op ->
            if (graph.chat.streaming.value != null) {
                reactionNote = RetryGate.WAIT
            } else {
                graph.speech.stopAll()
                retryGate.beginSend()
                graph.appScope.launch {
                    try {
                        op()
                    } catch (e: EditRefused) {
                        reactionNote = e.message
                    } finally {
                        retryGate.end()
                    }
                }
            }
        }
    }
    val regenerate: (Long) -> Unit = remember(graph) {
        { id -> runEdit { graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.regenerate(id) } } }
    }
    val editMessage: (Long, String) -> Unit = remember(graph) {
        { id, text -> runEdit { graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.edit(id, text) } } }
    }
    val deleteMessage: (Long) -> Unit = remember(graph) {
        { id -> runEdit { graph.chat.deleteMessage(id) } }
    }
    val proposeMemory by rememberUpdatedState(onProposeMemory)
    // Runs one effect for [messageId] through dispatchReactionEffects, which holds the precedence:
    // [replyText] is the reply as it was when Chi tapped, read from the row by its id at the tap,
    // before any effect runs, so a Pin or Propose memory never reads a regenerated reply.
    val effectHandlers = remember(graph) {
        ReactionEffectHandlers(
            retry = { id -> retry(id) },
            explain = { id -> explain(id) },
            pin = { id, text ->
                graph.appScope.launch {
                    val noteId = graph.scratchPad.pin(id, text)
                    reactionNote = if (noteId != null) "Pinned to the scratch pad." else "Already on the scratch pad."
                }
            },
            propose = { id, text -> proposeMemory(MemoryProposal.fromReply(id, text)) },
            note = { reactionNote = it },
        )
    }
    val runEffect: (Long, String?, ReactionEffect) -> Unit = remember(graph) {
        { messageId, replyText, effect -> dispatchReactionEffects(messageId, replyText, listOf(effect), effectHandlers) }
    }
    val palette = remember(lexicon, useCounts) { reactionPalette(lexicon.map { it.emoji }, useCounts) }
    val retryKeys = remember(lexicon) { gatedEffectKeys(lexicon) }
    val onToggleReaction: (Long, String) -> Unit = remember(graph, scope) {
        { messageId, emoji ->
            // Read now, at the tap: the reply text for Pin and Propose memory.
            val replyText = currentMessages.firstOrNull { it.id == messageId }?.content
            scope.launch {
                val r = graph.reactions.toggle(messageId, emoji)
                if (r is ChatReactions.Toggle.Added) {
                    if (r.ask) {
                        ask = ReactionAsk(r.key, messageId, replyText = replyText)
                    } else {
                        r.entry?.effect?.let { runEffect(messageId, replyText, it) }
                    }
                }
            }
        }
    }
    val onRowOpened: () -> Unit = remember(graph) { { graph.appScope.launch { graph.reactions.seedDefaultsOnce() } } }
    val onSaveMeaning: (ReactionAsk, String, ReactionEffect) -> Unit = remember(graph, scope) {
        { a, meaning, effect ->
            ask = a.copy(saving = true, error = null)
            scope.launch {
                when (val res = graph.reactions.saveMeaning(a.key, meaning, effect)) {
                    is MemoryResult.Success -> {
                        ask = null
                        runEffect(a.messageId, a.replyText, effect)
                    }
                    is MemoryResult.Failure -> {
                        ask = a.copy(saving = false, error = humanMessage(res.failure))
                    }
                }
            }
        }
    }
    val onSkipMeaning: (ReactionAsk) -> Unit = remember(graph, scope) {
        { a ->
            ask = null
            scope.launch { graph.reactions.skip(a.key) }
        }
    }
    val onNoteShown: () -> Unit = remember { { reactionNote = null } }
    val reactionsUi = remember(reactionsByMessage, palette, ask, retryKeys, reactionNote) {
        ChatReactionsUi(
            byMessage = reactionsByMessage,
            palette = palette,
            ask = ask,
            onToggle = onToggleReaction,
            onRowOpened = onRowOpened,
            onSaveMeaning = onSaveMeaning,
            onSkipMeaning = onSkipMeaning,
            retryKeys = retryKeys,
            note = reactionNote,
            onNoteShown = onNoteShown,
        )
    }

    // Picks up the migrated "First chat" (or makes one) so Chat never shows a session-less view.
    LaunchedEffect(Unit) { graph.chat.ensureSession() }
    LaunchedEffect(Unit) { models = runCatching { graph.owui.listModels() }.getOrDefault(emptyList()) }

    // The context size the user set for this chat, and the window the chosen engine really has.
    val contextCap = current?.id?.let { sid -> settings.genDefaults.overriddenBy(settings.chatGenOptions[sid]).contextTokens }
    val engineWindow: Int? = when (val c = settings.choice) {
        is ModelChoice.Local -> when (c.engine) {
            EngineId.GEMMA -> if (graph.gemma.isLoaded) graph.gemma.contextTokens else null
            EngineId.GGUF -> if (graph.gguf.isLoaded) graph.gguf.contextTokens else null
            else -> null
        }
        else -> null
    }

    ChatContent(
        messages = messages,
        streaming = streaming,
        routeMode = settings.routeMode,
        privateMode = settings.privateMode,
        choice = settings.choice,
        models = models,
        onRouteMode = { m -> scope.launch { graph.settings.setRouteMode(m) } },
        onPrivate = { v -> scope.launch { graph.settings.setPrivate(v) } },
        onPick = { c -> scope.launch { graph.settings.setChoice(c) } },
        onSend = send,
        // Stop the running turn (UI.1): cancelling the job ends it at the engine, and the
        // read-aloud of the reply stops with it.
        onStop = { turnJob?.cancel(); graph.speech.stopAll() },
        // The window an on-device turn will really use: the engine's own, shrunk by the user's size.
        contextWindow = engineWindow?.let { w -> contextCap?.let { minOf(w, it) } ?: w },
        playback = playback,
        onSpeak = { text, onDeviceOnly -> graph.speech.toggle(SpeechController.chatId(text), text, onDeviceOnly) },
        onStopSpeech = { graph.speech.stopAll() },
        queuedConfirmations = queuedConfirmations,
        onAnswerConfirmation = { id, allow -> graph.broker.answer(id, allow) },
        prefillInput = prefillInput,
        onConsumedPrefill = onConsumedPrefill,
        localModelError = localModelError,
        owuiPausedNote = settings.owuiPaused && (settings.routeMode == RouteMode.REMOTE || settings.choice is ModelChoice.Remote),
        onSaveToLibrary = { title, body, tags, allowCloud ->
            val now = System.currentTimeMillis()
            scope.launch(Dispatchers.IO) {
                graph.imeDb.dao().upsertPrompt(
                    SavedPromptEntity(
                        id = UUID.randomUUID().toString(),
                        title = title,
                        body = body,
                        tags = tags,
                        allowCloud = allowCloud,
                        createdAt = now,
                        updatedAt = now,
                        sourceHash = sha256(body),
                    ),
                )
            }
        },
        sessions = ChatSessionsUi(
            current = current,
            list = sessions,
            defaults = FallbackUi(settings.fallbackEnabled, settings.fallbackPin, settings.fallbackWaitSeconds),
        ),
        sessionActions = ChatSessionActions(
            onNew = { scope.launch { graph.chat.newSession() } },
            onSwitch = { id -> scope.launch { graph.chat.switchTo(id) } },
            onRename = { id, t -> scope.launch { graph.chat.rename(id, t) } },
            onClear = { id -> scope.launch { graph.chat.clear(id) } },
            onDelete = { id -> scope.launch { graph.chat.delete(id) } },
            onFallback = { id, o -> scope.launch { graph.chat.setSessionFallback(id, o?.enabled, o?.let { it.pin?.name ?: "AUTO" }, o?.waitSeconds) } },
        ),
        gen = current?.id?.let { sid ->
            ChatGenUi(settings.chatGenOptions[sid], settings.genDefaults, { o ->
                scope.launch { graph.settings.setChatGenOptions(sid, o) }
            }, { v ->
                // The context size is one field of this chat's own options; the rest is kept.
                val kept = settings.chatGenOptions[sid] ?: GenerationOptions()
                scope.launch { graph.settings.setChatGenOptions(sid, kept.copy(contextTokens = v)) }
            })
        },
        reactions = reactionsUi,
        decideOn = current?.id?.let { settings.chatPresets[it] == ChatPreset.DECISION } == true,
        onDecide = { on ->
            current?.id?.let { sid ->
                scope.launch { graph.settings.setChatPreset(sid, if (on) ChatPreset.DECISION else null) }
            }
        },
        onOpenDecide = onOpenDecide,
        decision = decision,
        overlayActive = settings.avatarOverlay,
        companionName = settings.companionName,
        onToggleOverlay = {
            val next = !settings.avatarOverlay
            scope.launch {
                graph.settings.setAvatarOverlay(next)
                if (next && !AssistantService.running.value) {
                    graph.settings.setServiceEnabled(true)
                    runCatching { AssistantService.start(context) }
                }
                if (next && !Settings.canDrawOverlays(context)) {
                    runCatching { context.startActivity(AvatarOverlay.permissionIntent(context)) }
                }
            }
        },
        onRetry = retry,
        onRegenerate = regenerate,
        onEditMessage = editMessage,
        onDeleteMessage = deleteMessage,
        onSendToInbox = { messageId, text, isUser ->
            scope.launch {
                val id = if (isUser) {
                    graph.scratchPad.add(text, settings.privateMode)
                } else {
                    graph.scratchPad.pin(messageId, text)
                }
                reactionNote = if (id != null) "Sent to Inbox." else "Already in Inbox."
            }
        },
    )
}

/** React row emoji: the five defaults, then other lexicon entries, most used first, at most [max]. */
internal fun reactionPalette(lexiconKeys: List<String>, useCounts: Map<String, Int>, max: Int = 8): List<String> {
    val defaults = EmojiLexicon.DEFAULT_EMOJIS
    val defaultKeys = defaults.map(EmojiKey::normalize).toSet()
    val extra = lexiconKeys.filter { it !in defaultKeys }.distinct()
        .sortedWith(compareByDescending<String> { useCounts[it] ?: 0 }.thenBy { it })
        .map(EmojiKey::display)
    return (defaults + extra).take(max)
}

/** This chat's sampling override (#52), the Settings defaults under it, and how to save a new override. */
data class ChatGenUi(
    val chat: GenerationOptions?,
    val defaults: GenerationOptions,
    val onSave: (GenerationOptions) -> Unit,
    /** Saves the context size for this chat; null means the app default. */
    val onContextSize: (Int?) -> Unit = {},
) {
    /** True when thinking is off for this chat: its own choice if it has one, else the app default. */
    fun thinkingOff(): Boolean = defaults.overriddenBy(chat).thinking == false

    /** The context size in force for this chat: its own choice, else the app default. */
    fun contextSize(): Int? = defaults.overriddenBy(chat).contextTokens

    /** This chat's options after one tap on the thinking toggle; the other options are kept. */
    fun thinkingToggled(): GenerationOptions = (chat ?: GenerationOptions()).copy(thinking = thinkingOff())
}

/** Label of the sampling button in the Chat settings sheet; marked when this chat has its own options. */
internal fun samplingLabel(chatHasOptions: Boolean): String = if (chatHasOptions) "Sampling (set)" else "Sampling"

/** Stateless chat screen; [ChatScreen] wires it to the app graph. */
@Composable
fun ChatContent(
    messages: List<MessageEntity>,
    streaming: StreamingReply?,
    routeMode: RouteMode,
    privateMode: Boolean,
    choice: ModelChoice,
    models: List<OwuiModel>,
    onRouteMode: (RouteMode) -> Unit,
    onPrivate: (Boolean) -> Unit,
    onPick: (ModelChoice) -> Unit,
    onSend: (String) -> Unit,
    sessions: ChatSessionsUi = ChatSessionsUi(),
    sessionActions: ChatSessionActions = ChatSessionActions(),
    initialInput: String = "",
    initialOverlay: ChatOverlay = ChatOverlay.NONE,
    initialCopied: Boolean = false,
    queuedConfirmations: List<ConfirmationBroker.Request> = emptyList(),
    onAnswerConfirmation: (Long, Boolean) -> Unit = { _, _ -> },
    prefillInput: String? = null,
    onConsumedPrefill: () -> Unit = {},
    onSaveToLibrary: (title: String, body: String, tags: String, allowCloud: Boolean) -> Unit = { _, _, _, _ -> },
    localModelError: String? = null,
    /** Open WebUI is paused while this chat asks for it (Remote mode or a cloud model): say so above the composer. */
    owuiPausedNote: Boolean = false,
    gen: ChatGenUi? = null,
    /** Read-aloud state (#112): the reply being read shows Stop instead of Speak. */
    playback: PlaybackState = PlaybackState.Idle,
    /**
     * Speak/Stop on an assistant reply, given its text and whether its row is marked on-device only
     * (a screen or image turn, which no remote voice may read); null hides the control.
     */
    onSpeak: ((String, Boolean) -> Unit)? = null,
    /** Stop on the streaming reply while it is read aloud (#126); null hides the control. */
    onStopSpeech: (() -> Unit)? = null,
    /** Emoji reactions on assistant replies; null hides the react key. */
    reactions: ChatReactionsUi? = null,
    /** Decision helper switched on for this chat: its instruction joins the system text of every turn. */
    decideOn: Boolean = false,
    /** Turns the decision helper on or off for this chat (the Decide pill sits in the Params row). */
    onDecide: (Boolean) -> Unit = {},
    /** Opens the Decide screen; offered on the empty chat while Decide is on. */
    onOpenDecide: () -> Unit = {},
    /** Latest Router telemetry decision (null before first route). */
    decision: RouteDecision? = null,
    /** Whether the floating Val/HexCore overlay is currently enabled. */
    overlayActive: Boolean = false,
    /** Display name of the floating companion (e.g. pHi or Val). */
    companionName: String = CompanionName.HEXCORE_DEFAULT,
    /** Toggles the Val/HexCore overlay via AssistantService + SettingsRepository. */
    onToggleOverlay: (() -> Unit)? = null,
    /** One-tap local retry for failed OWUI / empty replies, routed through RetryGate. */
    onRetry: ((Long) -> Unit)? = null,
    /** Regenerate the newest reply (UI.2); null hides it. */
    onRegenerate: ((Long) -> Unit)? = null,
    /** Replace one of Chi's messages and everything after it, then send the new text (UI.2); null hides it. */
    onEditMessage: ((Long, String) -> Unit)? = null,
    /** Delete a reply, or a message of Chi's with its replies (UI.2); null hides it. */
    onDeleteMessage: ((Long) -> Unit)? = null,
    /** Sends a message to the persistent ScratchPad Inbox. */
    onSendToInbox: ((messageId: Long, text: String, isUser: Boolean) -> Unit)? = null,
    /** Stops the running turn (UI.1); null hides the control. */
    onStop: (() -> Unit)? = null,
    /** The context window an on-device turn will really use, in tokens; null shows nothing. */
    contextWindow: Int? = null,
) {
    var editingGen by remember { mutableStateOf(false) }
    // UI.2 dialogs: the row being edited (with its draft) and the row waiting for a delete confirmation.
    var editTarget by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<MessageEntity?>(null) }
    editTarget?.let { m ->
        EditMessageDialog(
            original = m.content,
            onDismiss = { editTarget = null },
            onSend = { text -> editTarget = null; onEditMessage?.invoke(m.id, text) },
        )
    }
    deleteTarget?.let { m ->
        DeleteMessageDialog(
            withReplies = m.role == Role.USER.name,
            onDismiss = { deleteTarget = null },
            onConfirm = { deleteTarget = null; onDeleteMessage?.invoke(m.id) },
        )
    }
    var input by rememberSaveable { mutableStateOf(initialInput) }
    LaunchedEffect(prefillInput) {
        if (!prefillInput.isNullOrBlank()) {
            input = prefillInput
            onConsumedPrefill()
        }
    }
    var overlay by remember { mutableStateOf(initialOverlay) }
    var copied by remember { mutableStateOf(initialCopied) }
    var savePromptDraft by remember { mutableStateOf<String?>(null) }
    val onSavePromptRow: (String) -> Unit = remember { { txt -> savePromptDraft = txt } }
    val newestAssistant = remember(messages) { newestAssistantId(messages) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copy: (String) -> Unit = { t ->
        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
        if (cm != null) {
            val clip = android.content.ClipData.newPlainText("Lattice Edge", t)
            // Private-mode text is marked sensitive so the system clipboard preview hides it.
            // ClipDescription.EXTRA_IS_SENSITIVE is API 33+; the same key is a no-op on 31-32.
            if (privateMode) clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            cm.setPrimaryClip(clip)
        } else clipboard.setText(AnnotatedString(t))
        copied = true
    }
    if (copied && !LocalInspectionMode.current) {
        LaunchedEffect(Unit) { delay(1500); copied = false }
    }
    val listState = rememberLazyListState()
    val reduced = rememberReducedMotion()

    // Follow the reply only while the reader is at the bottom. Dragging up stops following until they
    // scroll back to the end or send a new message; following keeps the reply's END in view (offset
    // past the item clamps to the bottom), never jumping back to the top of a long streaming reply.
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState.isScrollInProgress) {
        if (!listState.isScrollInProgress) follow = !listState.canScrollForward
    }
    LaunchedEffect(messages.size) { follow = true }
    LaunchedEffect(messages.size, streaming?.text?.length) {
        val count = messages.size + if (streaming != null) 1 else 0
        if (count > 0 && follow && !listState.isScrollInProgress) {
            if (reduced) listState.scrollToItem(count - 1, Int.MAX_VALUE / 2)
            else listState.animateScrollToItem(count - 1, Int.MAX_VALUE / 2)
        }
    }

    val useAeroGlass = isAero()
    val useHellscapeGlass = isHellscape()
    Box(
        Modifier
            .fillMaxSize()
            .then(
                when {
                    useAeroGlass -> Modifier.background(AeroPalette.deepGunmetal)
                    useHellscapeGlass -> Modifier.background(HellscapePalette.deepCinder)
                    else -> Modifier
                },
            ),
    ) {
    Column(Modifier.fillMaxSize().imePadding()) {
        ChatTelemetryStrip(
            decision = decision,
            streaming = streaming,
            routeMode = routeMode,
            privateMode = privateMode,
            localModelError = localModelError,
            overlayActive = overlayActive,
            companionName = companionName,
            onToggleOverlay = onToggleOverlay,
            useAeroGlass = useAeroGlass,
            useHellscapeGlass = useHellscapeGlass,
        )
        SessionBar(
            title = sessions.current?.title ?: "New chat",
            open = overlay == ChatOverlay.SESSIONS,
            onOpen = { overlay = if (overlay == ChatOverlay.SESSIONS) ChatOverlay.NONE else ChatOverlay.SESSIONS },
            onNew = { overlay = ChatOverlay.NONE; sessionActions.onNew() },
            contextWindow = contextWindow,
        ) {
            if (gen != null) {
                // Decision preset for this chat; thinking and sampling live in Chat settings.
                PillButton(if (decideOn) "Decide on" else "Decide", { onDecide(!decideOn) }, filled = decideOn)
            }
            PrivatePill(privateMode, onPrivate)
        }
        // Control deck: the header is two 48dp rows. Route mode, privacy and the model stay visible
        // because they change what every message does. Everything else (fallback order, sampling, the
        // thinking toggle) lives in the settings sheet behind the tune key at the end of this row.
        Row(
            Modifier.fillMaxWidth().padding(start = InstrumentSpacing.md, end = InstrumentSpacing.md, top = InstrumentSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
        ) {
            PillSegments(
                options = RouteMode.entries, selected = routeMode,
                label = { it.name.lowercase().replaceFirstChar(Char::uppercase) },
                onSelect = onRouteMode, modifier = Modifier.weight(1f),
            )
            ModelPicker(choice, models, onPick, Modifier.widthIn(max = ModelPickerMaxWidth))
            ChatSettingsKey(onClick = { overlay = ChatOverlay.DECK })
        }
        if (gen != null && editingGen) {
            GenerationOptionsDialog(
                title = "Sampling for this chat",
                initial = gen.chat ?: GenerationOptions(),
                inherited = gen.defaults,
                onDismiss = { editingGen = false },
                onSave = { gen.onSave(it); editingGen = false },
            )
        }

        if (overlay == ChatOverlay.SESSIONS) {
            SessionsPanel(sessions, sessionActions, onClose = { overlay = ChatOverlay.NONE }, modifier = Modifier.weight(1f))
        } else if (overlay == ChatOverlay.DECK) {
            ChatDeckPanel(
                sessions, sessionActions, gen,
                onEditSampling = { overlay = ChatOverlay.NONE; editingGen = true },
                onClose = { overlay = ChatOverlay.NONE },
                modifier = Modifier.weight(1f),
            )
        } else if (messages.isEmpty() && streaming == null) {
            ChatEmptyState(
                privateMode = privateMode,
                decideOn = decideOn,
                onSuggestion = { input = it },
                onOpenDecide = onOpenDecide,
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = InstrumentSpacing.lg, end = InstrumentSpacing.lg, top = InstrumentSpacing.lg, bottom = InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.lg),
            ) {
                items(messages, key = { it.id }) {
                    // Each row gets only its own reactions and a remembered ReactTarget, so a streamed
                    // token (which recomposes this screen) leaves the finished rows to skip.
                    val rx = reactions
                    val retryBlocked = retryBlockReason(newestAssistant, it.id, streaming != null)
                    val react = if (rx == null || it.isError) null else {
                        remember(it.id, rx.palette, rx.retryKeys, retryBlocked, rx.onToggle, rx.onRowOpened) {
                            val id = it.id
                            val toggle = rx.onToggle
                            ReactTarget(
                                palette = rx.palette,
                                onPick = { e -> toggle(id, e) },
                                onRowOpened = rx.onRowOpened,
                                retryKeys = rx.retryKeys,
                                retryBlocked = retryBlocked,
                            )
                        }
                    }
                    Message(
                        it, copy, onSavePrompt = onSavePromptRow,
                        speaking = playback.isActive(SpeechController.chatId(it.content)), onSpeak = onSpeak,
                        reactions = rx?.byMessage?.get(it.id).orEmpty(),
                        react = react,
                        onRetry = if (onRetry != null && isRetryableFailureMessage(it) && retryBlocked == null) {
                            { onRetry(it.id) }
                        } else {
                            null
                        },
                        onSendToInbox = onSendToInbox?.let { sendInbox ->
                            { txt -> sendInbox(it.id, txt, it.role == Role.USER.name) }
                        },
                        // UI.2: nothing while a reply streams; Regenerate on the newest reply only.
                        actions = if (streaming != null) emptyList() else buildList {
                            val isUser = it.role == Role.USER.name
                            if (!isUser && it.id == newestAssistant && onRegenerate != null) add("Regenerate" to { onRegenerate(it.id) })
                            if (isUser && onEditMessage != null) add("Edit" to { editTarget = it })
                            if (onDeleteMessage != null) add("Delete" to { deleteTarget = it })
                        },
                    )
                }
                streaming?.let { s ->
                    item(key = "streaming") {
                        AssistantBlock(
                            text = s.text, engine = s.engine, fallbackFrom = s.fallbackFrom,
                            failed = false, live = true, toolNote = s.toolNote,
                            reasoning = s.reasoning.takeIf { it.isNotBlank() },
                            toolCalls = s.toolCalls,
                            switchReason = s.switchReason, onCopy = null,
                            // The reply read aloud while it streams (#126) can be stopped from here.
                            speaking = playback.busy,
                            onSpeak = if (playback.busy && onStopSpeech != null) { _ -> onStopSpeech() } else null,
                        )
                    }
                }
            }
        }

        if (localModelError != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.xs)
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    localModelError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        if (owuiPausedNote) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.xs)
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    OWUI_PAUSED_NOTE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        if (queuedConfirmations.isNotEmpty()) {
            PendingConfirmationBanner(
                requests = queuedConfirmations,
                onAnswer = onAnswerConfirmation,
            )
        }
        Composer(
            value = input,
            onValueChange = { input = it },
            canSend = input.isNotBlank() && streaming == null,
            onSend = { val t = input.trim(); input = ""; onSend(t) },
            // While a turn runs the composer shows Stop next to Send (UI.1).
            onStop = onStop?.takeIf { streaming != null },
        )
    }
    CopiedToast(copied, Modifier.align(Alignment.BottomCenter).padding(bottom = COMPOSER_STRIP_HEIGHT))
    val reactUi = reactions
    val note = reactUi?.note
    if (reactUi != null && note != null) {
        LaunchedEffect(note) {
            delay(2_500)
            reactUi.onNoteShown()
        }
        Text(
            note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = COMPOSER_STRIP_HEIGHT + InstrumentSpacing.xxxl, start = InstrumentSpacing.xl, end = InstrumentSpacing.xl)
                .background(MaterialTheme.colorScheme.inverseSurface)
                .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.sm),
        )
    }
    val pendingAsk = reactUi?.ask
    if (reactUi != null && pendingAsk != null) {
        ReactionMeaningSheet(
            ask = pendingAsk,
            onSave = { meaning, effect -> reactUi.onSaveMeaning(pendingAsk, meaning, effect) },
            onSkip = { reactUi.onSkipMeaning(pendingAsk) },
        )
    }
    savePromptDraft?.let { body ->
        SavePromptDialog(
            initialBody = body,
            onDismiss = { savePromptDraft = null },
            onSave = { title, savedBody, tags, allowCloud ->
                onSaveToLibrary(title, savedBody, tags, allowCloud)
                savePromptDraft = null
            },
        )
    }
    }
}

/** Private toggle as a pill: emerald (on-device) when on. */
@Composable
private fun PrivatePill(on: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val interaction = remember { MutableInteractionSource() }
    val ink = when {
        cold -> if (on) ColdOccultPalette.goldPale else cs.onSurfaceVariant
        on -> SignalKind.LOCAL.ink()
        else -> cs.onSurfaceVariant
    }
    val shape: Shape = when {
        cold -> ColdOccultChipShape
        isHellscape() -> HellscapeChipShape
        else -> RectangleShape
    }
    Row(
        Modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .pressFeedback(interaction)
            .then(if (!cold && on) Modifier.signalBorder(SignalKind.LOCAL, shape) else Modifier)
            .clip(shape)
            .background(
                when {
                    cold -> if (on) ColdOccultPalette.wine else ColdOccultPalette.raised
                    on -> cs.surfaceContainerHigh
                    else -> cs.surfaceContainerLowest
                },
            )
            .border(
                1.dp,
                when {
                    cold -> if (on) ColdOccultPalette.ember else ColdOccultPalette.outline
                    on -> ink
                    else -> cs.outlineVariant
                },
                shape,
            )
            .clickable(interaction, null, role = SemRole.Switch) { onChange(!on) }
            .semantics { contentDescription = if (on) "Private on" else "Private off" }
            .padding(horizontal = InstrumentSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LockGlyph(ink, closed = on)
        Spacer(Modifier.width(InstrumentSpacing.sm))
        Text(
            if (cold) "PRIVATE" else "Private",
            style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.labelLarge,
            color = ink,
        )
    }
}

@Composable
private fun LockGlyph(color: androidx.compose.ui.graphics.Color, closed: Boolean) {
    Canvas(Modifier.size(12.dp, 14.dp)) {
        val w = size.width; val h = size.height; val s = w * 0.16f
        drawRoundRect(color, topLeft = Offset(0f, h * 0.45f), size = androidx.compose.ui.geometry.Size(w, h * 0.55f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.18f))
        val right = if (closed) w * 0.8f else w * 1.05f
        drawLine(color, Offset(w * 0.2f, h * 0.48f), Offset(w * 0.2f, h * 0.25f), s, StrokeCap.Round)
        drawArc(color, 180f, 180f, false, topLeft = Offset(w * 0.2f, h * 0.02f),
            size = androidx.compose.ui.geometry.Size(w * 0.6f, h * 0.46f), style = androidx.compose.ui.graphics.drawscope.Stroke(s))
        drawLine(color, Offset(w * 0.8f, h * 0.25f), Offset(right, if (closed) h * 0.48f else h * 0.3f), s, StrokeCap.Round)
    }
}

/** The model picker shares the mode row with Auto/Local/Remote and the tune key; past this it ellipsizes. */
private val ModelPickerMaxWidth = 112.dp

@Composable
private fun ModelPicker(choice: ModelChoice, models: List<OwuiModel>, onPick: (ModelChoice) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val (engine, label) = when (choice) {
        ModelChoice.Auto -> null to "Auto"
        is ModelChoice.Local -> choice.engine to choice.engine.label
        is ModelChoice.Remote -> EngineId.OWUI to (models.firstOrNull { it.id == choice.modelId }?.name ?: choice.modelId)
    }
    val cold = isColdOccult()
    val triggerShape: Shape = if (cold) ColdOccultChipShape else RectangleShape
    Box(modifier) {
        Row(
            Modifier
                .heightIn(min = InstrumentSpacing.minTouchTarget)
                .then(
                    if (cold) {
                        Modifier
                            .clip(triggerShape)
                            .background(ColdOccultPalette.raised, triggerShape)
                            .border(InstrumentSize.hairline, ColdOccultPalette.outline, triggerShape)
                    } else {
                        Modifier.clip(triggerShape)
                    },
                )
                .clickable(role = SemRole.DropdownList, onClickLabel = "Choose model") { open = true }
                .semantics { contentDescription = "Model: $label" }
                .padding(horizontal = if (cold) InstrumentSpacing.md else InstrumentSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val halo = when (engine) { null -> SignalKind.CAUTION; EngineId.OWUI -> SignalKind.REMOTE; else -> SignalKind.LOCAL }
            EngineSigil(engine, halo.ink(), 9.dp)
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Text(label, style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(InstrumentSpacing.sm))
            val chev = cs.onSurfaceVariant
            Canvas(Modifier.size(10.dp, 6.dp)) {
                drawLine(chev, Offset(0f, 0f), Offset(size.width / 2, size.height), 3f, StrokeCap.Round)
                drawLine(chev, Offset(size.width / 2, size.height), Offset(size.width, 0f), 3f, StrokeCap.Round)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Auto (router decides)") }, onClick = { open = false; onPick(ModelChoice.Auto) })
            listOf(EngineId.NANO, EngineId.GEMMA, EngineId.GGUF).forEach { e ->
                DropdownMenuItem(
                    leadingIcon = { EngineSigil(e, SignalKind.LOCAL.ink(), 9.dp) },
                    text = { Text("${e.label} (on-device)") }, onClick = { open = false; onPick(ModelChoice.Local(e)) },
                )
            }
            if (models.isEmpty()) {
                DropdownMenuItem(text = { Text("No OWUI models (check Settings)") }, onClick = { open = false }, enabled = false)
            }
            models.forEach { m ->
                DropdownMenuItem(
                    leadingIcon = { EngineSigil(EngineId.OWUI, SignalKind.REMOTE.ink(), 9.dp) },
                    text = {
                        Column(Modifier.widthIn(max = 300.dp)) {
                            Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (m.name != m.id) {
                                Text(m.id, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    onClick = { open = false; onPick(ModelChoice.Remote(m.id)) },
                )
            }
        }
    }
}

@Composable
private fun Message(
    m: MessageEntity, onCopy: (String) -> Unit, onSavePrompt: ((String) -> Unit)? = null,
    speaking: Boolean = false, onSpeak: ((String, Boolean) -> Unit)? = null,
    /** This row's reactions, oldest first. */
    reactions: List<String> = emptyList(),
    /** This row's react key; null hides it. */
    react: ReactTarget? = null,
    onRetry: (() -> Unit)? = null,
    onSendToInbox: ((String) -> Unit)? = null,
    /** Regenerate / Edit / Delete (UI.2), shown in this row's "More" menu; empty hides the menu. */
    actions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    if (m.role == Role.USER.name) {
        UserBubble(m.content, onCopy, onSavePrompt, onSendToInbox, actions)
    } else {
        val engine = m.engine?.let { runCatching { EngineId.valueOf(it) }.getOrNull() }
        val from = m.fallbackFrom?.let { runCatching { EngineId.valueOf(it) }.getOrNull() }
        val toolCalls = remember(m.toolCallsJson) {
            m.toolCallsJson?.let { raw ->
                runCatching { Json.decodeFromString<List<ToolCallRecord>>(raw) }.getOrNull()
            }.orEmpty()
        }
        AssistantBlock(
            text = m.content, engine = engine, fallbackFrom = from,
            failed = m.isError, live = false,
            reasoning = m.reasoning, toolCalls = toolCalls,
            switchReason = switchReasonOf(m.routeReason), memoryNote = memoryNoteOf(m.routeReason), summaryNote = summaryNoteOf(m.routeReason),
            onCopy = onCopy, onSavePrompt = onSavePrompt,
            onSendToInbox = onSendToInbox,
            onRetry = onRetry,
            // Error rows are not read aloud.
            speaking = speaking,
            onSpeak = if (m.isError) null else onSpeak?.let { speak ->
                { text: String -> speak(text, LocalOnlyRows.isMarked(m.routeReason)) }
            },
            reactions = reactions,
            // Error rows take no reactions.
            react = if (m.isError) null else react,
            actions = actions,
        )
    }
}

/** A row's "More" key (three dots) and its menu: Regenerate, Edit, Delete (UI.2). */
@Composable
private fun MessageActions(actions: List<Pair<String, () -> Unit>>) {
    if (actions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        MoreButton { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { (label, run) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; run() })
            }
        }
    }
}

@Composable
private fun EditMessageDialog(original: String, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var draft by rememberSaveable(original) { mutableStateOf(original) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit message") },
        text = {
            Column {
                Text(
                    "Sending replaces this message and everything after it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(InstrumentSpacing.sm))
                OutlinedTextField(draft, { draft = it }, modifier = Modifier.fillMaxWidth(), maxLines = 8)
            }
        },
        confirmButton = { TextButton(onClick = { onSend(draft) }, enabled = draft.isNotBlank()) { Text("Send") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DeleteMessageDialog(withReplies: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete message?") },
        text = { Text(if (withReplies) "This message and the replies to it are deleted. This cannot be undone." else "This reply is deleted. This cannot be undone.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun UserBubble(
    text: String,
    onCopy: (String) -> Unit,
    onSavePrompt: ((String) -> Unit)? = null,
    onSendToInbox: ((String) -> Unit)? = null,
    actions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val cs = MaterialTheme.colorScheme
    val useAeroGlass = isAero()
    val useHellscapeGlass = isHellscape()
    val useCold = isColdOccult()
    Row(Modifier.fillMaxWidth().padding(start = InstrumentSpacing.lg), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Bottom) {
        MessageActions(actions)
        if (onSendToInbox != null && text.isNotBlank()) {
            ActionTagChip("Inbox") { onSendToInbox(text) }
            Spacer(Modifier.width(InstrumentSpacing.xs))
        }
        if (onSavePrompt != null && text.isNotBlank()) {
            SavePromptChip { onSavePrompt(text) }
            Spacer(Modifier.width(InstrumentSpacing.xs))
        }
        CopyButton { onCopy(text) }
        Spacer(Modifier.width(InstrumentSpacing.xs))
        SelectionContainer(
            modifier = Modifier
                .weight(1f, fill = false)
                .then(
                    when {
                        useCold -> Modifier.coldOccultPanel(ColdOccultPanelShape)
                        useAeroGlass -> Modifier.aeroGlassCard(shape = AeroPanelShape, edgeOnRight = true)
                        useHellscapeGlass -> Modifier.hellscapeGlassCard(shape = HellscapePanelShape, edgeOnRight = true)
                        else -> Modifier
                            .clip(RectangleShape)
                            .background(cs.surfaceContainerHigh)
                            .border(InstrumentSize.hairline, cs.outlineVariant, RectangleShape)
                    },
                )
                .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
                color = if (useAeroGlass) AeroPalette.iceText else cs.onSurface,
            )
        }
    }
}

/**
 * Assistant reply: a raised slab with the route badge riding its top edge, so every answer says
 * which engine produced it before you read it.
 */
@Composable
private fun AssistantBlock(
    text: String, engine: EngineId?, fallbackFrom: EngineId?, failed: Boolean, live: Boolean,
    toolNote: String? = null, reasoning: String? = null, toolCalls: List<ToolCallRecord> = emptyList(),
    switchReason: String? = null, onCopy: ((String) -> Unit)?, onSavePrompt: ((String) -> Unit)? = null,
    onSendToInbox: ((String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    speaking: Boolean = false, onSpeak: ((String) -> Unit)? = null,
    /** "memory: N" when the answering engine was given N Memory Store records and lexicon entries. */
    memoryNote: String? = null,
    /** CC.3: "N older" when older exchanges reached the engine as an on-phone summary. */
    summaryNote: String? = null,
    /** Emoji on this reply, oldest first. */
    reactions: List<String> = emptyList(),
    /** React key and row; null hides them (streaming and error rows). */
    react: ReactTarget? = null,
    /** Regenerate / Delete (UI.2) in a "More" menu; empty hides it (and the streaming reply). */
    actions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val cs = MaterialTheme.colorScheme
    var reactOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(end = InstrumentSpacing.xxl)) {
        // AUD-006: the badge side is weighted, so Compose measures the actions first at full size and
        // the badge and memory note take what is left (ellipsized) instead of squeezing the last action.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                RouteBadge(engine, fallbackFrom = fallbackFrom, failed = failed, live = live, modifier = Modifier.padding(start = InstrumentSpacing.md))
                memoryNote?.let {
                    Text(
                        it, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = InstrumentSpacing.sm),
                    )
                }
            }
            if (onRetry != null) {
                ActionTagChip(
                    "Retry",
                    accent = when {
                        isAero() -> AeroPalette.aqua
                        isHellscape() -> HellscapePalette.sulfur
                        else -> cs.primary
                    },
                    onClick = onRetry,
                )
                Spacer(Modifier.width(InstrumentSpacing.xs))
            }
            if (onSendToInbox != null && text.isNotBlank()) {
                ActionTagChip("Inbox") { onSendToInbox(text) }
                Spacer(Modifier.width(InstrumentSpacing.xs))
            }
            if (onSavePrompt != null && text.isNotBlank()) {
                SavePromptChip { onSavePrompt(text) }
                Spacer(Modifier.width(InstrumentSpacing.xs))
            }
            if (react != null && text.isNotBlank()) {
                ReactButton(reactOpen) {
                    if (!reactOpen) react.onRowOpened()
                    reactOpen = !reactOpen
                }
            }
            if (onSpeak != null && text.isNotBlank()) SpeakButton(speaking) { onSpeak(text) }
            if (onCopy != null && text.isNotEmpty()) CopyButton { onCopy(text) }
            MessageActions(actions)
        }
        switchReason?.let {
            Text(
                "Switched because $it",
                style = MaterialTheme.typography.bodySmall, color = SignalKind.CAUTION.ink(),
                modifier = Modifier.padding(start = InstrumentSpacing.lg, top = InstrumentSpacing.xs),
            )
        }
        summaryNote?.let {
            Text(
                "Earlier messages were summarised on this phone to fit ($it)",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(start = InstrumentSpacing.md + InstrumentSpacing.xxs, top = InstrumentSpacing.xs),
            )
        }
        val useAeroGlass = isAero()
        val useHellscapeGlass = isHellscape()
        val useCold = isColdOccult()
        Column(
            Modifier
                .padding(top = InstrumentSpacing.sm)
                .then(if (onCopy != null && text.isNotEmpty()) Modifier.combinedClickable(onLongClickLabel = "Copy", onLongClick = { onCopy(text) }, onClick = {}) else Modifier)
                .then(
                    when {
                        useCold -> Modifier.coldOccultPanel(
                            ColdOccultPanelShape,
                            edge = if (failed) ColdOccultPalette.fault else ColdOccultPalette.hairline,
                        )
                        useAeroGlass -> Modifier.aeroGlassCard(shape = AeroPanelShape, edgeOnRight = false, failed = failed)
                        useHellscapeGlass -> Modifier.hellscapeGlassCard(shape = HellscapePanelShape, edgeOnRight = false, failed = failed)
                        else -> Modifier
                            .clip(RectangleShape)
                            // Dark themes: Low, not Lowest, so inline code (surfaceContainerLowest in MarkdownText) still stands out.
                            .background(if (failed) cs.errorContainer else if (LocalInstrumentColors.current.dark) cs.surfaceContainerLow else cs.surfaceContainerLowest)
                            // Instrument Dark: the Prism holographic edge on replies (not on failed ones).
                            .then(if (failed) Modifier else Modifier.prismEdge())
                    },
                )
                .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
        ) {
            if (!reasoning.isNullOrBlank() || toolCalls.isNotEmpty()) {
                ReasoningAndToolsCard(reasoning = reasoning, toolCalls = toolCalls, live = live)
            } else {
                toolNote?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.sm))
                }
            }
            SelectionContainer {
                val bodyStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp)
                if (failed || text.isEmpty()) {
                    Text(
                        text.ifEmpty { if (engine == null) "Choosing an engine" else "Thinking" },
                        style = bodyStyle,
                        color = when { failed -> cs.onErrorContainer; text.isEmpty() -> cs.onSurfaceVariant; else -> cs.onSurface },
                    )
                } else {
                    MarkdownContent(text, cs.onSurface, bodyStyle, live = live)
                }
            }
        }
        if (react != null && reactOpen) {
            ReactionRow(react.palette, reactions, react.onPick, react.retryKeys, react.retryBlocked)
        }
        ReactionChips(reactions, onRemove = react?.onPick)
    }
}

/** What the react key of one reply needs; remembered per row so it stays the same instance between tokens. */
@Immutable
private class ReactTarget(
    val palette: List<String>,
    val onPick: (String) -> Unit,
    val onRowOpened: () -> Unit,
    /** Normalised keys of Retry emoji. */
    val retryKeys: Set<String> = emptySet(),
    /** Why Retry is not offered on this reply, or null when it is. */
    val retryBlocked: String? = null,
)

/** Speak / Stop key next to Copy (#112): a speaker glyph, or a stop square while this reply is read aloud. */
@Composable
private fun SpeakButton(speaking: Boolean, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.requiredSize(InstrumentSpacing.minTouchTarget).clip(RectangleShape)
            .clickable(role = SemRole.Button, onClick = onClick)
            .semantics { contentDescription = if (speaking) "Stop reading aloud" else "Read aloud" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(15.dp)) {
            val w = size.width
            if (speaking) {
                drawRect(ink, topLeft = Offset(w * 0.18f, w * 0.18f), size = androidx.compose.ui.geometry.Size(w * 0.64f, w * 0.64f))
            } else {
                val cone = Path().apply {
                    moveTo(0f, w * 0.35f); lineTo(w * 0.22f, w * 0.35f); lineTo(w * 0.5f, w * 0.1f)
                    lineTo(w * 0.5f, w * 0.9f); lineTo(w * 0.22f, w * 0.65f); lineTo(0f, w * 0.65f); close()
                }
                drawPath(cone, ink)
                drawArc(
                    ink, startAngle = -50f, sweepAngle = 100f, useCenter = false,
                    topLeft = Offset(w * 0.3f, w * 0.2f), size = androidx.compose.ui.geometry.Size(w * 0.6f, w * 0.6f),
                    style = Stroke(width = w * 0.11f, cap = StrokeCap.Round),
                )
            }
        }
    }
}

/** Empty chat: explains the three engines as the actual routing map, then offers starters. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatEmptyState(privateMode: Boolean, decideOn: Boolean, onSuggestion: (String) -> Unit, onOpenDecide: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val suggestionShape: Shape = when {
        cold -> ColdOccultChipShape
        isHellscape() -> MaterialTheme.shapes.small
        else -> RectangleShape
    }
    Column(modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.xl), verticalArrangement = Arrangement.Center) {
        Text(if (decideOn) "What are you deciding?" else "Ask anything.", style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, letterSpacing = (-0.8).sp), color = cs.onSurface)
        Text(
            "Each reply is tagged with the engine that wrote it.",
            style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.sm, bottom = InstrumentSpacing.xl),
        )
        RouteLine(EngineId.NANO, "Short questions", "On this phone", enabled = true)
        RouteLine(EngineId.GEMMA, "Timers, links, notes", "On this phone", enabled = true)
        RouteLine(EngineId.OWUI, "Long chats, cloud models", if (privateMode) "Off while Private is on" else "Your home server", enabled = !privateMode, last = true)
        Spacer(Modifier.padding(top = InstrumentSpacing.xl))
        if (decideOn) {
            // The decision helper's own screen: tabs, bars, threshold, options and photos.
            PillButton("Open the Decide screen", onOpenDecide, filled = true)
            Spacer(Modifier.padding(top = InstrumentSpacing.md))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            val suggestions = if (decideOn) {
                listOf("Help me choose between two options", "Should I do it now or wait?", "What am I missing about this choice?")
            } else {
                listOf("Set a 10 minute timer", "Remember my locker is 214", "Explain this error")
            }
            suggestions.forEach { s ->
                Text(
                    s,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurface,
                    modifier = Modifier
                        .clip(suggestionShape)
                        .background(if (cold) ColdOccultPalette.raised else cs.surfaceContainerHigh, suggestionShape)
                        .then(if (cold) Modifier.border(InstrumentSize.hairline, ColdOccultPalette.outline, suggestionShape) else Modifier)
                        .clickable(role = SemRole.Button) { onSuggestion(s) }
                        .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
                )
            }
        }
    }
}

/** One stop on the route map: sigil on a vertical rail, task on the left, where it runs on the right. */
@Composable
private fun RouteLine(engine: EngineId, task: String, where: String, enabled: Boolean, last: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val halo = if (engine.local) SignalKind.LOCAL else SignalKind.REMOTE
    Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.padding(top = InstrumentSpacing.xs)) { EngineSigil(engine, halo.ink(), 12.dp) }
            if (!last) Box(Modifier.padding(vertical = InstrumentSpacing.xs).width(2.dp).heightIn(min = 30.dp).background(cs.outlineVariant))
        }
        Spacer(Modifier.width(InstrumentSpacing.lg))
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else InstrumentSpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(engine.label, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Text(where, style = MaterialTheme.typography.labelSmall, color = halo.ink())
            }
            Text(task, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

/** The room the composer takes, so the toast and the note above it clear it (UI.4). */
private val COMPOSER_STRIP_HEIGHT = InstrumentSpacing.xxl * 2

/** Pill composer with a round send key, like the keyboard mockups' enter key. */

/**
 * The row at the base of the chat. [onStop] is offered while a turn runs (UI.1): tapping it ends
 * that turn at the engine. The row is kept short (UI.4) so the message list keeps the screen with
 * the keyboard up.
 */
@Composable
private fun Composer(value: String, onValueChange: (String) -> Unit, canSend: Boolean, onSend: () -> Unit, onStop: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    val useAeroGlass = isAero()
    val useHellscapeGlass = isHellscape()
    val useCold = isColdOccult()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = InstrumentSpacing.md, end = InstrumentSpacing.md, top = InstrumentSpacing.xs, bottom = InstrumentSpacing.xs)
            .then(
                when {
                    useCold -> Modifier.coldOccultWell(ColdOccultChipShape, ColdOccultPalette.outline)
                    useAeroGlass -> Modifier.aeroGlassCard(shape = AeroPanelShape, edgeOnRight = false)
                    useHellscapeGlass -> Modifier.hellscapeGlassCard(shape = HellscapePanelShape, edgeOnRight = false)
                    else -> Modifier
                        .clip(RectangleShape)
                        .background(cs.surfaceContainerHigh)
                        .border(InstrumentSize.hairline, cs.outlineVariant, RectangleShape)
                },
            )
            .padding(start = InstrumentSpacing.lg, end = InstrumentSpacing.xs, top = InstrumentSpacing.xs, bottom = InstrumentSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = InstrumentSpacing.sm)) {
            if (value.isEmpty()) Text("Message", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
            BasicTextField(
                value, onValueChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Message" },
            )
        }
        Spacer(Modifier.width(InstrumentSpacing.sm))
        // Stop sits next to Send while a turn runs (UI.1). The turn ends at the engine when it is tapped.
        if (onStop != null) {
            val stopInteraction = remember { MutableInteractionSource() }
            Row(
                Modifier
                    .heightIn(min = InstrumentSpacing.minTouchTarget)
                    .clip(RectangleShape)
                    .background(cs.errorContainer)
                    .clickable(stopInteraction, null, role = SemRole.Button, onClick = onStop)
                    .padding(horizontal = InstrumentSpacing.md)
                    .semantics { contentDescription = "Stop the running turn" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Stop", style = CodeStyle, color = cs.onErrorContainer)
            }
            Spacer(Modifier.width(InstrumentSpacing.sm))
        }
        val interaction = remember { MutableInteractionSource() }
        val sendShape: Shape = when {
            useCold -> ColdOccultChipShape
            useHellscapeGlass -> HellscapeTileShape
            else -> RectangleShape
        }
        Box(
            Modifier
                .size(InstrumentSpacing.minTouchTarget)
                .pressFeedback(interaction)
                .then(if (useCold && canSend) Modifier.coldOccultPrimaryGlow(sendShape) else Modifier)
                .then(if (!useCold && canSend) Modifier.signalBorder(SignalKind.REMOTE, sendShape) else Modifier)
                .clip(sendShape)
                .then(
                    if (useCold) {
                        Modifier
                            .background(
                                SolidColor(if (canSend) ColdOccultPalette.ember else ColdOccultPalette.raised),
                                sendShape,
                            )
                            .border(InstrumentSize.hairline, if (canSend) ColdOccultPalette.emberHot else ColdOccultPalette.outline, sendShape)
                    } else {
                        Modifier.background(if (canSend) cs.primary else cs.surfaceContainerHighest)
                    },
                )
                .clickable(interaction, null, enabled = canSend, role = SemRole.Button, onClick = onSend)
                .semantics { contentDescription = "Send" },
            contentAlignment = Alignment.Center,
        ) {
            val ink = when {
                canSend -> cs.onPrimary
                useCold -> ColdOccultPalette.outline
                else -> cs.outline
            }
            Canvas(Modifier.size(18.dp)) {
                val w = size.width; val sw = w * 0.13f
                drawLine(ink, Offset(w / 2, w * 0.85f), Offset(w / 2, w * 0.15f), sw, StrokeCap.Round)
                drawLine(ink, Offset(w / 2, w * 0.15f), Offset(w * 0.18f, w * 0.47f), sw, StrokeCap.Round)
                drawLine(ink, Offset(w / 2, w * 0.15f), Offset(w * 0.82f, w * 0.47f), sw, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun ReasoningAndToolsCard(
    reasoning: String?,
    toolCalls: List<ToolCallRecord>,
    live: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    var expanded by rememberSaveable(live) { mutableStateOf(live) }
    val header = buildList {
        if (!reasoning.isNullOrBlank()) add("Reasoning (${reasoning.length} chars)")
        if (toolCalls.isNotEmpty()) add("Tools (${toolCalls.size})")
    }.joinToString(" • ")
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = InstrumentSpacing.sm)
            .background(cs.surfaceContainerLow, RectangleShape)
            .border(InstrumentSize.hairline, cs.outline, RectangleShape)
            .clickable { expanded = !expanded }
            .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(header, style = CodeStyle, color = cs.primary, modifier = Modifier.weight(1f))
            Text(if (expanded) "Hide" else "Show", style = CodeStyle, color = cs.onSurfaceVariant)
        }
        if (expanded) {
            if (!reasoning.isNullOrBlank()) {
                Text(
                    reasoning.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = InstrumentSpacing.sm),
                )
            }
            toolCalls.forEach { tc ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = InstrumentSpacing.sm)
                        .background(cs.surfaceContainerLowest, RectangleShape)
                        .border(InstrumentSize.hairline, cs.outlineVariant, RectangleShape)
                        .padding(InstrumentSpacing.sm),
                ) {
                    Text("CALL ${tc.name}" + (tc.server?.let { " · via $it" } ?: ""), style = CodeStyle, color = cs.tertiary)
                    if (tc.arguments.isNotBlank() && tc.arguments != "{}") {
                        Text(tc.arguments, style = CodeStyle, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs))
                    }
                    tc.result?.let { out -> ToolResultText(out) }

                }
            }
        }
    }
}

@Composable
private fun ToolResultText(out: String) {
    val cs = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val text = remember(out, cs.primary) {
        val urlPattern = Regex("https?://\\S+")
        buildAnnotatedString {
            append("RESULT: ")
            var last = 0
            for (match in urlPattern.findAll(out)) {
                append(out.substring(last, match.range.first))
                val url = match.value.trimEnd('.', ',', ';', ':', ')')
                val styles = TextLinkStyles(SpanStyle(color = cs.primary, textDecoration = TextDecoration.Underline))
                val listener = LinkInteractionListener { link ->
                    (link as? LinkAnnotation.Url)?.let { runCatching { uriHandler.openUri(it.url) } }
                }
                withLink(LinkAnnotation.Url(url, styles, listener)) { append(url) }
                last = match.range.first + url.length
            }
            append(out.substring(last))
        }
    }
    Text(text, style = CodeStyle, color = cs.onSurface, modifier = Modifier.padding(top = InstrumentSpacing.xs))
}

@Composable
private fun PendingConfirmationBanner(
    requests: List<ConfirmationBroker.Request>,
    onAnswer: (Long, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.xs)
            .background(cs.surfaceContainerHigh, RectangleShape)
            .border(InstrumentSize.hairline, cs.primary, RectangleShape)
            .padding(InstrumentSpacing.md),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
    ) {
        requests.forEach { req ->
            Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                Text("APPROVAL REQUIRED: ${req.tool}", style = CodeStyle, color = cs.primary)
                Text(req.summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    Box(
                        Modifier
                            .background(cs.primary, RectangleShape)
                            .clickable(role = SemRole.Button) { onAnswer(req.id, true) }
                            .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.sm),
                    ) { Text("Allow", style = MaterialTheme.typography.labelLarge, color = cs.onPrimary) }
                    Box(
                        Modifier
                            .background(cs.surfaceContainerLow, RectangleShape)
                            .border(InstrumentSize.hairline, cs.outline, RectangleShape)
                            .clickable(role = SemRole.Button) { onAnswer(req.id, false) }
                            .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.sm),
                    ) { Text("Deny", style = MaterialTheme.typography.labelLarge, color = cs.onSurface) }
                }
            }
        }
    }
}

@Composable
private fun SavePromptChip(onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val shape: Shape = when {
        cold -> ColdOccultChipShape
        isHellscape() -> HellscapeTileShape
        else -> RectangleShape
    }
    // F-02: the chip keeps its look; the touch target is reserved to 48 dp around it.
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(if (cold) ColdOccultPalette.raised else cs.surfaceContainerLow, shape)
            .border(InstrumentSize.hairline, if (cold) ColdOccultPalette.outline else cs.outline, shape)
            .clickable(role = SemRole.Button, onClick = onClick)
            .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
    ) {
        Text(
            if (cold) "SAVE" else "Save",
            style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.labelSmall,
            color = cs.primary,
        )
    }
}


/** True when an assistant reply contains a retryable failure marker (`OWUI failed` or `[error] no reply`). */
internal fun isRetryableFailureMessage(m: MessageEntity): Boolean {
    if (m.role == Role.USER.name) return false
    return m.content.contains("OWUI failed") ||
        m.content.contains("[error] no reply") ||
        (m.routeReason?.contains("OWUI failed") == true)
}

/**
 * Aero 2000 glass card (Aero theme only; Instrument themes use plain surface tokens): layered
 * gunmetal gradient, metallic border and a vertical aqua-to-violet edge glow, all from AeroPalette.
 */
private fun Modifier.aeroGlassCard(
    shape: Shape = AeroPanelShape,
    edgeOnRight: Boolean = false,
    failed: Boolean = false,
): Modifier = this
    .clip(shape)
    .drawWithCache {
        val fill = if (failed) {
            Brush.verticalGradient(listOf(AeroPalette.failTop, AeroPalette.failBottom))
        } else {
            Brush.verticalGradient(listOf(AeroPalette.panelTop, AeroPalette.panelBottom))
        }
        val edgeGlow = if (failed) {
            Brush.verticalGradient(listOf(AeroPalette.rose, AeroPalette.violet))
        } else {
            Brush.verticalGradient(listOf(AeroPalette.aqua, AeroPalette.violet))
        }
        val stripW = 3.dp.toPx()
        val bloomW = 14.dp.toPx()
        val bloom = if (edgeOnRight) {
            Brush.horizontalGradient(
                0f to Color.Transparent,
                0.65f to AeroPalette.violet.copy(alpha = 0.08f),
                1f to AeroPalette.aqua.copy(alpha = 0.22f),
                startX = size.width - bloomW,
                endX = size.width,
            )
        } else {
            Brush.horizontalGradient(
                0f to AeroPalette.aqua.copy(alpha = 0.24f),
                0.35f to AeroPalette.violet.copy(alpha = 0.08f),
                1f to Color.Transparent,
                startX = 0f,
                endX = bloomW,
            )
        }
        val one = 1.dp.toPx()
        onDrawBehind {
            drawRect(fill)
            drawRect(
                brush = bloom,
                topLeft = Offset(if (edgeOnRight) size.width - bloomW else 0f, 0f),
                size = Size(bloomW, size.height),
            )
            // Top ice highlight and bottom gunmetal shadow
            drawRect(AeroPalette.ice.copy(alpha = 0.14f), size = Size(size.width, one))
            drawRect(AeroPalette.deepGunmetal.copy(alpha = 0.75f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            // Vertical Cyber Cyan -> Violet Glow edge strip
            drawRect(
                brush = edgeGlow,
                topLeft = Offset(if (edgeOnRight) size.width - stripW else 0f, 0f),
                size = Size(stripW, size.height),
            )
        }
    }
    .border(InstrumentSize.hairline, if (failed) AeroPalette.rose.copy(alpha = 0.65f) else AeroPalette.borderMetal, shape)

@Composable
private fun ChatTelemetryStrip(
    decision: RouteDecision?,
    streaming: StreamingReply?,
    routeMode: RouteMode,
    privateMode: Boolean,
    localModelError: String?,
    overlayActive: Boolean,
    companionName: String,
    onToggleOverlay: (() -> Unit)?,
    useAeroGlass: Boolean,
    useHellscapeGlass: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val activeEngine = streaming?.engine ?: decision?.order?.firstOrNull()
    val signalRoute = routeOf(activeEngine)
    val signalKind = when {
        localModelError != null -> SignalKind.FAULT
        streaming != null -> if (activeEngine == EngineId.OWUI) SignalKind.REMOTE else SignalKind.LOCAL
        decision == null -> null
        decision.order.isEmpty() -> SignalKind.CAUTION
        activeEngine == EngineId.OWUI -> SignalKind.REMOTE
        else -> SignalKind.LOCAL
    }
    val routeSummary = when {
        streaming != null -> "LIVE · ${streaming.engine?.short ?: routeMode.name.lowercase()}"
        decision != null -> {
            val head = decision.order.firstOrNull()?.short ?: "NONE"
            "$head · ${decision.reason}"
        }
        else -> "Route: awaiting turn (${routeMode.name.lowercase()})"
    }
    val statusBadge = when {
        localModelError != null -> "FAULT"
        streaming != null -> "STREAM"
        privateMode -> "PRIVATE"
        decision != null && decision.order.isNotEmpty() -> "READY"
        else -> "IDLE"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = InstrumentSpacing.md, end = InstrumentSpacing.md, top = InstrumentSpacing.xs)
            .then(
                when {
                    cold -> Modifier.coldOccultPanel(
                        ColdOccultTileShape,
                        edge = if (localModelError != null) ColdOccultPalette.fault else ColdOccultPalette.hairline,
                    )
                    useAeroGlass -> Modifier.aeroGlassCard(shape = AeroTileShape, edgeOnRight = false, failed = localModelError != null)
                    useHellscapeGlass -> Modifier.hellscapeGlassCard(shape = HellscapeTileShape, edgeOnRight = false, failed = localModelError != null)
                    else -> Modifier
                        .clip(RectangleShape)
                        .background(cs.surfaceContainerLow)
                        .border(InstrumentSize.hairline, cs.outlineVariant, RectangleShape)
                },
            )
            .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Led(signal = signalKind, route = signalRoute, busy = streaming != null, size = 8.dp)
        Spacer(Modifier.width(InstrumentSpacing.sm))
        Text(
            text = routeSummary,
            style = if (cold) ColdOccultLabelStyle else CodeStyle,
            color = if (useAeroGlass) AeroPalette.iceText else cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(InstrumentSpacing.sm))
        Text(
            text = statusBadge,
            style = if (cold) ColdOccultLabelStyle.copy(fontWeight = FontWeight.Bold) else CodeStyle.copy(fontWeight = FontWeight.Bold),
            color = when {
                localModelError != null -> cs.error
                useAeroGlass -> AeroPalette.aqua
                useHellscapeGlass -> HellscapePalette.ember
                cold -> when {
                    streaming != null -> ColdOccultPalette.ember
                    statusBadge == "READY" -> ColdOccultPalette.goldPale
                    else -> cs.onSurfaceVariant
                }
                else -> cs.primary
            },
        )
        if (onToggleOverlay != null) {
            Spacer(Modifier.width(InstrumentSpacing.sm))
            ActionTagChip(
                label = if (overlayActive) "$companionName ON" else companionName,
                accent = if (overlayActive) (if (useAeroGlass) AeroPalette.aqua else cs.primary) else cs.onSurfaceVariant,
                onClick = onToggleOverlay,
            )
        }
    }
}

@Composable
private fun ActionTagChip(label: String, accent: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val useAeroGlass = isAero()
    val useHellscapeGlass = isHellscape()
    val cold = isColdOccult()
    val shape = when {
        cold -> ColdOccultChipShape
        useHellscapeGlass && !useAeroGlass -> HellscapeTileShape
        else -> AeroTileShape
    }
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(
                when {
                    cold -> ColdOccultPalette.raised
                    useAeroGlass -> AeroPalette.panelBottom
                    useHellscapeGlass -> HellscapePalette.glassBottom
                    else -> cs.surfaceContainerLow
                },
            )
            .border(
                1.dp,
                when {
                    cold -> if (accent == cs.primary) ColdOccultPalette.ember else ColdOccultPalette.outline
                    useAeroGlass -> AeroPalette.borderMetal
                    useHellscapeGlass -> HellscapePalette.borderMetal
                    else -> cs.outline
                },
                shape,
            )
            .clickable(role = SemRole.Button, onClick = onClick)
            .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
    ) {
        Text(
            if (cold) label.uppercase() else label,
            style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.labelSmall,
            color = accent, maxLines = 1,
        )
    }
}

/** Shown in Chat when Open WebUI is paused but the chat asks for it. */
internal const val OWUI_PAUSED_NOTE =
    "Open WebUI is paused, so replies run on this phone. Turn it back on in Settings > Models > Open WebUI."
