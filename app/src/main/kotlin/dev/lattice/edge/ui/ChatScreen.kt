package dev.lattice.edge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.AnnotatedString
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
import dev.lattice.edge.ime.sha256
import kotlinx.coroutines.Dispatchers
import java.util.UUID
import androidx.compose.material3.DropdownMenu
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
import dev.lattice.edge.service.AssistantService
import dev.lattice.edge.overlay.AvatarOverlay
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.SignalKind
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.AeroPanelShape
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.chat.StreamingReply
import dev.lattice.edge.chat.ToolCallRecord
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.ui.theme.CodeStyle
import kotlinx.serialization.json.Json
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.OwuiModel
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.chat.switchReasonOf
import dev.lattice.edge.chat.memoryNoteOf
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
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.LocalExtendedColors
import dev.lattice.edge.ui.theme.bevel
import dev.lattice.edge.ui.theme.halo
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.tts.PlaybackState
import dev.lattice.edge.tts.SpeechController
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    graph: AppGraph,
    prefillInput: String? = null,
    onConsumedPrefill: () -> Unit = {},
    /** Propose memory effect: opens the Memory editor prefilled from a reply (AppRoot shows it). */
    onProposeMemory: (MemoryProposal) -> Unit = {},
) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings))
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

    // App scope: the reply keeps streaming if the user switches tabs.
    // A new turn stops read-aloud; with auto-speak on (off by default) the finished reply is read.
    // Remembered (like the reaction callbacks below) so streamed tokens do not hand every row a new lambda.
    val send: (String) -> Unit = remember(graph) {
        { text ->
            graph.speech.stopAll()
            retryGate.beginSend()
            graph.appScope.launch {
                try {
                    val reply = graph.chat.send(text)
                    graph.speech.autoSpeak(SpeechController.chatId(reply.content), reply)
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
                    graph.appScope.launch {
                        try {
                            val reply = graph.chat.send(d.text)
                            graph.speech.autoSpeak(SpeechController.chatId(reply.content), reply)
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
                    graph.appScope.launch {
                        try {
                            val reply = graph.chat.send(d.text)
                            graph.speech.autoSpeak(SpeechController.chatId(reply.content), reply)
                        } finally {
                            retryGate.end()
                        }
                    }
                }
            }
        }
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
                        ask = ReactionAsk(s.key, messageId, replyText = replyText)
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
            scope.launch { graph.reactions.skip(i.key) }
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
        playback = playback,
        onSpeak = { text -> graph.speech.toggle(SpeechController.chatId(text), text) },
        queuedConfirmations = queuedConfirmations,
        onAnswerConfirmation = { id, allow -> graph.broker.answer(id, allow) },
        prefillInput = prefillInput,
        onConsumedPrefill = onConsumedPrefill,
        localModelError = localModelError,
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
            onTelete = { id -> scope.launch { graph.chat.delete(id) } },
            onFallback = { id, o -> scope.launch { graph.chat.setSessionFallback(id, o?.enabled, o?.let { it.pin?.name ?: "AUTO" }, o?.waitSeconds) } },
        ),
        gen = current?.id?.let { sid ->
            ChatGenUi(settings.chatGenOptions[sid], settings.genTefaults) { o ->
                scope.launch { graph.settings.setChatGenOptions(sid, o) }
            }
        },
        reactions = reactionsUi,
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
        onSendToInbox = { messageId, text, isUser ->
            scope.launch {
                val id = if (isUser) {
                    graph.scratchPad.add(text, settings.privateMode)
                } else {
                    graph.scratchPad.pin(messageId, ^
BˆBˆ™XXÝ[Û“›ÝHHYˆ
YOH[
H”Ù[È[˜›Þˆˆ[ÙH[™XYH[ˆ[˜›Þˆ‚ˆBˆKˆ
BŸB‚‹ÊŠˆ™XXÝ›ÝÈ[[ÚšNˆHš]™HY˜][Ë[ˆÝ\ˆ^XÛÛˆ[šY\Ë[ÜÝ\ÙYš\œÝ][ÜÝÛX^Kˆ
‹Âš[\›˜[[ˆ™XXÝ[Û”[]J^XÛÛ’Ù^\Îˆ\ÝÝš[™Ï‹\ÙPÛÝ[ÎˆX\Ýš[™Ë[‹X^ˆ[H
Nˆ\ÝÝš[™ÏˆÂˆ˜[Y˜][ÈH[[ÚšS^XÛÛ‹‘QUSÑSSÒ’TÂˆ˜[Y˜][Ù^\ÈHY˜][Ë›X\
[[ÚšRÙ^NŽ››Ü›X[^™JKÔÙ]

Bˆ˜[^˜HH^XÛÛ’Ù^\Ë™š[\ˆÈ]Z[ˆY˜][Ù^\ÈK™\Ý[˜Ý

BˆœÛÜYÚ]
ÛÛ\\™PžQ\ØÙ[™[™ÏÝš[™ÏˆÈ\ÙPÛÝ[ÖÚ]HÎˆK[žHÈ]JBˆ›X\
[[ÚšRÙ^NŽ™\Ü^JBˆ™]\›ˆ
Y˜][È
È^˜JKZÙJX^
BŸB‚‹ÊŠˆ\ÈÚ]	ÜÈØ[\[™ÈÝ™\œšYH
ÍLŠKHÙ][™ÜÈY˜][È[™\ˆ][™ÝÈÈØ]™HH™]ÈÝ™\œšYKˆ
‹Â™]HÛ\ÜÈÚ]Ù[•ZJˆ˜[Ú]ˆÙ[™\˜][Û“Ü[ÛœÏËˆ˜[Y˜][ÎˆÙ[™\˜][Û“Ü[ÛœËˆ˜[Û”Ø]™Nˆ
Ù[™\˜][Û“Ü[ÛœÊHOˆ[š]ŠB‚‹ÊŠˆÝ][\ÜÈÚ]ØÜ™Y[ŽÈÐÚ]ØÜ™Y[—HÚ\™\È]ÈH\Ü˜\ˆ
‹ÂÛÛ\ÜØX›B™[ˆÚ]ÛÛ[
ˆY\ÜØYÙ\Îˆ\ÝY\ÜØYÙQ[]O‹ˆÝ™X[Z[™ÎˆÝ™X[Z[™Ô™\OËˆ›Ý]S[ÙNˆ›Ý]S[ÙKˆš]˜]S[ÙNˆ›ÛÛX[‹ˆÚÚXÙNˆ[Ù[ÚÚXÙKˆ[Ù[Îˆ\ÝÝÝZS[Ù[‹ˆÛ”›Ý]S[ÙNˆ
›Ý]S[ÙJHOˆ[š]ˆÛ”š]˜]Nˆ
›ÛÛX[ŠHOˆ[š]ˆÛ”XÚÎˆ
[Ù[ÚÚXÙJHOˆ[š]ˆÛ”Ù[™ˆ
Ýš[™ÊHOˆ[š]ˆÙ\ÜÚ[ÛœÎˆÚ]Ù\ÜÚ[ÛœÕZHHÚ]Ù\ÜÚ[ÛœÕZJ
KˆÙ\ÜÚ[ÛXÝ[ÛœÎˆÚ]Ù\ÜÚ[ÛXÝ[ÛœÈHÚ]Ù\ÜÚ[ÛXÝ[ÛœÊ
Kˆ[š]X[[œ]ˆÝš[™ÈHˆ‹ˆ[š]X[Ý™\›^NˆÚ]Ý™\›^HHÚ]Ý™\›^K““Ó‘Kˆ[š]X[ÛÜYYˆ›ÛÛX[ˆH˜[ÙKˆ]Y]YYÛÛ™š\›X][ÛœÎˆ\ÝÛÛ™š\›X][Ûœ›ÚÙ\‹”™\]Y\ÝˆH[\S\Ý

KˆÛ[œÝÙ\ÛÛ™š\›X][ÛŽˆ
Û™Ë›ÛÛX[ŠHOˆ[š]HÈËÈOˆKˆ™Yš[[œ]ˆÝš[™ÏÈH[ˆÛÛÛœÝ[YY™Yš[ˆ

HOˆ[š]HßKˆÛ”Ø]™UÓXœ˜\žNˆ
]NˆÝš[™Ë›ÙNˆÝš[™ËYÜÎˆÝš[™Ë[ÝÐÛÝYˆ›ÛÛX[ŠHOˆ[š]HÈËËËÈOˆKˆØØ[[Ù[\œ›ÜŽˆÝš[™ÏÈH[ˆÙ[ŽˆÚ]Ù[•ZOÈH[ˆÊŠˆ™XYX[ÝYÝ]H
ÌLLŠNˆH™\H™Z[™È™XYÚÝÜÈÝÜ[œÝXYÙˆÜXZËˆ
‹Âˆ^X˜XÚÎˆ^X˜XÚÔÝ]HH^X˜XÚÔÝ]K’YKˆÊŠˆÜXZËÔÝÜÛˆ[ˆ\ÜÚ\Ý[™\KÚ]™[ˆ]È^È[Y\ÈHÛÛ›Ûˆ
‹ÂˆÛ”ÜXZÎˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÊŠˆ[[ÚšH™XXÝ[ÛœÈÛˆ\ÜÚ\Ý[™\Y\ÎÈ[Y\ÈH™XXÝÙ^Kˆ
‹Âˆ™XXÝ[ÛœÎˆÚ]™XXÝ[ÛœÕZOÈH[ˆÊŠˆ]\Ý›Ý]\ˆ[[Y]žHXÚ\Ú[Ûˆ
[™Y›Ü™Hš\œÝ›Ý]JKˆ
‹ÂˆXÚ\Ú[ÛŽˆ›Ý]QXÚ\Ú[ÛÈH[ˆÊŠˆÚ]\ˆH›Ø][™È˜[Ò^ÛÜ™HÝ™\›^H\ÈÝ\œ™[H[˜X›Yˆ
‹ÂˆÝ™\›^PXÝ]™Nˆ›ÛÛX[ˆH˜[ÙKˆÊŠˆ\Ü^H˜[YHÙˆH›Ø][™ÈÛÛ\[š[Ûˆ
K™ËˆHÜˆ˜[
Kˆ
‹ÂˆÛÛ\[š[Û“˜[YNˆÝš[™ÈHÛÛ\[š[Û“˜[YK’VÓÔ‘WÑQUSˆÊŠˆÙÙÛ\ÈH˜[Ò^ÛÜ™HÝ™\›^HšXH\ÜÚ\Ý[Ù\šXÙH
ÈÙ][™ÜÔ™\ÜÚ]ÜžKˆ
‹ÂˆÛ•ÙÙÛSÝ™\›^Nˆ


HOˆ[š]
OÈH[ŠHÊŠˆÛ™K]\ØØ[™]žH›Üˆ˜Z[YÕÕRHÈ[\H™\Y\Ë›Ý]Y›ÝYÚ™]žQØ]Kˆ
‹ÂˆÛ”™]žNˆ

Û™ÊHOˆ[š]
OÈH[ˆÊŠˆÙ[™ÈHY\ÜØYÙHÈH\œÚ\Ý[ØÜ˜]ÚY[˜›Þˆ
‹ÂˆÛ”Ù[™Ò[˜›Þˆ

Y\ÜØYÙRYˆÛ™Ë^ˆÝš[™Ë\Õ\Ù\Žˆ›ÛÛX[ŠHOˆ[š]
OÈH[ŠHÂˆ˜\ˆY][™ÑÙ[ˆžH™[Y[X™\ˆÈ]]X›TÝ]SÙŠ˜[ÙJHBˆ˜\ˆ[œ]žH™[Y[X™\”Ø]™XX›HÈ]]X›TÝ]SÙŠ[š]X[[œ]
HBˆ][˜ÚYY™™XÝ
™Yš[[œ]
HÂˆYˆ
\™Yš[[œ]š\Ó[Ü›[šÊ
JHÂˆ[œ]H™Yš[[œ]ˆÛÛÛœÝ[YY™Yš[

BˆBˆBˆ˜\ˆÝ™\›^HžH™[Y[X™\ˆÈ]]X›TÝ]SÙŠ[š]X[Ý™\›^JHBˆ˜\ˆÛÜYYžH™[Y[X™\ˆÈ]]X›TÝ]SÙŠ[š]X[ÛÜYY
HBˆ˜\ˆØ]™T›Û\˜YžH™[Y[X™\ˆÈ]]X›TÝ]SÙÝš[™ÏÏŠ[
HBˆ˜[Û”Ø]™T›Û\›ÝÎˆ
Ýš[™ÊHOˆ[š]H™[Y[X™\ˆÈÈOˆØ]™T›Û\˜YHHBˆ˜[™]Ù\Ý\ÜÚ\Ý[H™[Y[X™\ŠY\ÜØYÙ\ÊHÈ™]Ù\Ý\ÜÚ\Ý[Y
Y\ÜØYÙ\ÊHBˆ˜[Û\›Ø\™HØØ[Û\›Ø\™X[˜YÙ\‹˜Ý\œ™[ˆ˜[ÛÛ^HØØ[ÛÛ^˜Ý\œ™[ˆ˜[ÛÜNˆ
Ýš[™ÊHOˆ[š]HÈO‚ˆ˜[ÛHHÛÛ^™Ù]Þ\Ý[TÙ\šXÙJ[™›ÚY˜ÛÛ[Û\›Ø\™X[˜YÙ\ŽŽ˜Û\ÜËš˜]˜JBˆYˆ
ÛHOH[
HÂˆ˜[Û\H[™›ÚY˜ÛÛ[Û\]K›™]ÔZ[•^
“]XÙHYÙH‹
BˆËÈš]˜]K[[ÙH^\ÈX\šÙYÙ[œÚ]]™HÛÈHÞ\Ý[HÛ\›Ø\™™]šY]ÈY\È]‚ˆËÈÛ\\ØÜš\[Û‹‘VWÒT×ÔÑS”ÒUU‘H\ÈTHÌÊÎÈHØ[YHÙ^H\ÈH›Ë[ÜÛˆÌKLÌ‹‚ˆYˆ
š]˜]S[ÙJHÛ\™\ØÜš\[Û‹™^˜\ÈH[™›ÚY›ÜË”\œÚ\ÝX›P[™J
K˜\HÂˆ]›ÛÛX[Š˜[™›ÚY˜ÛÛ[™^˜K’T×ÔÑS”ÒUU‘H‹YJBˆBˆÛKœÙ]š[X\žPÛ\
Û\
BˆH[ÙHÛ\›Ø\™œÙ]^
[››Ý]YÝš[™Ê
JBˆÛÜYYHYBˆBˆYˆ
ÛÜYY	‰ˆSØØ[[œÜXÝ[Û“[ÙK˜Ý\œ™[
HÂˆ][˜ÚYY™™XÝ
[š]
HÈ[^JML
NÈÛÜYYH˜[ÙHBˆBˆ˜[˜[˜XÚÈHÙ\ÜÚ[ÛœË™Y™™XÝ]™J
Bˆ˜[\ÝÝ]HH™[Y[X™\“^žS\ÝÝ]J
Bˆ˜[™YXÙYH™[Y[X™\”™YXÙY[Ý[ÛŠ
B‚ˆ][˜ÚYY™™XÝ
Y\ÜØYÙ\ËœÚ^™KÝ™X[Z[™ÏË^Ë›[™Ý
HÂˆ˜[ÛÝ[HY\ÜØYÙ\ËœÚ^™H
ÈYˆ
Ý™X[Z[™ÈOH[
HH[ÙHˆYˆ
ÛÝ[ˆ
HÂˆYˆ
™YXÙY
H\ÝÝ]KœØÜ›ÛÒ][JÛÝ[HJH[ÙH\ÝÝ]K˜[š[X]TØÜ›ÛÒ][JÛÝ[HJBˆBˆB‚ˆ˜[\ÙPY\›ÑÛ\ÜÈH\ÐY\›Ê
HØØ[^[™YÛÛÜœË˜Ý\œ™[™\šÂˆ›Þ
ˆ[ÙYšY\‚ˆ™š[X^Ú^™J
Bˆ[ŠYˆ
\ÙPY\›ÑÛ\ÜÊH[ÙYšY\‹˜˜XÚÙÜ›Ý[™
Y\›ÐÚ]Y\Ý[›Y][
H[ÙH[ÙYšY\ŠKˆ
HÂˆÛÛ[[Š[ÙYšY\‹™š[X^Ú^™J
Kš[YTY[™Ê
JHÂˆÚ][[Y]žTÝš\
ˆXÚ\Ú[ÛˆHXÚ\Ú[Û‹ˆÝ™X[Z[™ÈHÝ™X[Z[™Ëˆ›Ý]S[ÙHH›Ý]S[ÙKˆš]˜]S[ÙHHš]˜]S[ÙKˆØØ[[Ù[\œ›ÜˆHØØ[[Ù[\œ›Ü‹ˆÝ™\›^PXÝ]™HHÝ™\›^PXÝ]™KˆÛÛ\[š[Û“˜[YHHÛÛ\[š[Û“˜[YKˆÛ•ÙÙÛSÝ™\›^HHÛ•ÙÙÛSÝ™\›^Kˆ\ÙPY\›ÑÛ\ÜÈH\ÙPY\›ÑÛ\ÜËˆ
BˆÙ\ÜÚ[Û˜\Šˆ]HHÙ\ÜÚ[ÛœË˜Ý\œ™[Ë]HÎˆ“™]ÈÚ]‹ˆÜ[ˆHÝ™\›^HOHÚ]Ý™\›^K”ÑTÔÒSÓ”ËˆÛ“Ü[ˆHÈÝ™\›^HHYˆ
Ý™\›^HOHÚ]Ý™\›^K”ÑTÔÒSÓ”ÊHÚ]Ý™\›^K““Ó‘H[ÙHÚ]Ý™\›^K”ÑTÔÒSÓ”ÈKˆÛ“™]ÈHÈÝ™\›^HHÚ]Ý™\›^K““Ó‘NÈÙ\ÜÚ[ÛXÝ[ÛœË›Û“™]Ê
HKˆ
BˆËÈÛÛ›ÛXÚÎˆ›Ý]H[ÙH
Èš]˜XÞHÛˆÛ™H[™K[Ù[[™˜[˜XÚÈ[™\ˆ]‚ˆ›ÝÊ[ÙYšY\‹™š[X^ÚY

KœY[™ÊÝ\HM‹™[™HM‹™ÜH‹™
K™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[JHÂˆ[ÙYÛY[ÊˆÜ[ÛœÈH›Ý]S[ÙK™[šY\ËÙ[XÝYH›Ý]S[ÙKˆX™[HÈ]›˜[YK›ÝÙ\˜Ø\ÙJ
Kœ™\XÙQš\œÝÚ\ŠÚ\ŽŽ\\˜Ø\ÙJHKˆÛ”Ù[XÝHÛ”›Ý]S[ÙK[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠKˆ
BˆÜXÙ\Š[ÙYšY\‹ÚY
L™
JBˆš]˜]T[
š]˜]S[ÙKÛ”š]˜]JBˆBˆ›ÝÊ[ÙYšY\‹™š[X^ÚY

KœY[™ÊÝ\HM‹™[™HM‹™ÜH™
K™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[JHÂˆ[Ù[XÚÙ\ŠÚÚXÙK[Ù[ËÛ”XÚÊBˆÜXÙ\Š[ÙYšY\‹ÙZYÚ
YŠJBˆ˜[˜XÚÔ[
˜[˜XÚËÙ\ÜÚ[ÛœË˜Ý\œ™[Ë›]È]™˜[˜XÚÑ[˜X›YOH[HOHYJHÂˆÝ™\›^HHYˆ
Ý™\›^HOHÚ]Ý™\›^K‘SPÒÊHÚ]Ý™\›^K““Ó‘H[ÙHÚ]Ý™\›^K‘SPÒÂˆBˆBˆYˆ
Ù[ˆOH[
HÂˆËÈÙ[™\˜][Ûˆ›ÝÎˆ]ZXÚÈ[šÚ[™ÈÙÙÛH
ÍLJH[™\‹XÚ]Ø[\[™È
ÍLŠK‚ˆ˜[[šÚ[™ÓÙ™ˆHÙ[‹™Y˜][Ë›Ý™\œšY[žJÙ[‹˜Ú]
K[šÚ[™ÈOH˜[ÙBˆ›ÝÊ[ÙYšY\‹™š[X^ÚY

KœY[™ÊÝ\HM‹™[™HM‹™ÜH™
K™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[JHÂˆÜXÙ\Š[ÙYšY\‹ÙZYÚ
YŠJBˆ[]ÛŠYˆ
[šÚ[™ÓÙ™ŠH•[šÈÙ™ˆˆ[ÙH•[šÈ‹ÂˆÙ[‹›Û”Ø]™J
Ù[‹˜Ú]ÎˆÙ[™\˜][Û“Ü[ÛœÊ
JK˜ÛÜJ[šÚ[™ÈH[šÚ[™ÓÙ™ŠJBˆKš[YH[šÚ[™ÓÙ™ŠBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆ[]ÛŠYˆ
Ù[‹˜Ú]OH[
H”\˜[\Êˆˆ[ÙH”\˜[\È‹ÈY][™ÑÙ[ˆHYHKš[YHÙ[‹˜Ú]OH[
BˆBˆBˆYˆ
Ù[ˆOH[	‰ˆY][™ÑÙ[ŠHÂˆÙ[™\˜][Û“Ü[ÛœÑX[ÙÊˆ]HH”Ø[\[™È›Üˆ\ÈÚ]‹ˆ[š]X[HÙ[‹˜Ú]ÎˆÙ[™\˜][Û“Ü[ÛœÊ
Kˆ[š\š]YHÙ[‹™Y˜][ËˆÛ‘\ÛZ\ÜÈHÈY][™ÑÙ[ˆH˜[ÙHKˆÛ”Ø]™HHÈÙ[‹›Û”Ø]™J]
NÈY][™ÑÙ[ˆH˜[ÙHKˆ
BˆB‚ˆYˆ
Ý™\›^HOHÚ]Ý™\›^K”ÑTÔÒSÓ”ÊHÂˆÙ\ÜÚ[ÛœÔ[™[
Ù\ÜÚ[ÛœËÙ\ÜÚ[ÛXÝ[ÛœËÛÛÜÙHHÈÝ™\›^HHÚ]Ý™\›^K““Ó‘HK[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠJBˆH[ÙHYˆ
Ý™\›^HOHÚ]Ý™\›^K‘SPÒÊHÂˆÚ]˜[˜XÚÔ[™[
Ù\ÜÚ[ÛœËÙ\ÜÚ[ÛXÝ[ÛœËÛÛÜÙHHÈÝ™\›^HHÚ]Ý™\›^K““Ó‘HK[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠJBˆH[ÙHYˆ
Y\ÜØYÙ\Ëš\Ñ[\J
H	‰ˆÝ™X[Z[™ÈOH[
HÂˆÚ][\TÝ]Jˆš]˜]S[ÙHHš]˜]S[ÙKˆÛ”ÝYÙÙ\Ý[ÛˆHÈ[œ]H]Kˆ[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠKˆ
BˆH[ÙHÂˆ^žPÛÛ[[ŠˆÝ]HH\ÝÝ]Kˆ[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠK™š[X^ÚY

KˆÛÛ[Y[™ÈHY[™Õ˜[Y\ÊÝ\HM‹™[™HM‹™ÜHM‹™›ÝÛHHL‹™
Kˆ™\XØ[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[œÜXÙYžJM™
Kˆ
HÂˆ][\ÊY\ÜØYÙ\ËÙ^HHÈ]šYJHÂˆËÈXXÚ›ÝÈÙ]ÈÛ›H]ÈÝÛˆ™XXÝ[ÛœÈ[™H™[Y[X™\™Y™XXÝ\™Ù]ÛÈHÝ™X[YYˆËÈÚÙ[ˆ
ÚXÚ™XÛÛ\ÜÙ\È\ÈØÜ™Y[ŠHX]™\ÈHš[š\ÚY›ÝÜÈÈÚÚ\‚ˆ˜[žH™XXÝ[ÛœÂˆ˜[™]žP›ØÚÙYH™]žP›ØÚÔ™X\ÛÛŠ™]Ù\Ý\ÜÚ\Ý[]šYÝ™X[Z[™ÈOH[
Bˆ˜[™XXÝHYˆ
žOH[]š\Ñ\œ›ÜŠH[[ÙHÂˆ™[Y[X™\Š]šYžœ[]Kžœ™]žRÙ^\Ë™]žP›ØÚÙYž›Û•ÙÙÛKž›Û”›ÝÓÜ[™Y
HÂˆ˜[YH]šYˆ˜[ÙÙÛHHž›Û•ÙÙÛBˆ™XXÝ\™Ù]
ˆ[]HHžœ[]KˆÛ”XÚÈHÈHOˆÙÙÛJYJHKˆÛ”›ÝÓÜ[™YHž›Û”›ÝÓÜ[™Yˆ™]žRÙ^\ÈHžœ™]žRÙ^\Ëˆ™]žP›ØÚÙYH™]žP›ØÚÙYˆ
BˆBˆBˆY\ÜØYÙJˆ]ÛÜKÛ”Ø]™T›Û\HÛ”Ø]™T›Û\›ÝËˆÜXZÚ[™ÈH^X˜XÚËš\ÐXÝ]™JÜYXÚÛÛ›Û\‹˜Ú]Y
]˜ÛÛ[
JKÛ”ÜXZÈHÛ”ÜXZËˆ™XXÝ[ÛœÈHžË˜žSY\ÜØYÙOË™Ù]
]šY
K›Ü‘[\J
Kˆ™XXÝH™XXÝˆÛ”™]žHHYˆ
Û”™]žHOH[	‰ˆ\Ô™]žXX›Q˜Z[\™SY\ÜØYÙJ]
H	‰ˆ™]žP›ØÚÙYOH[
HÂˆÈÛ”™]žJ]šY
HBˆH[ÙHÂˆ[ˆKˆÛ”Ù[™Ò[˜›ÞHÛ”Ù[™Ò[˜›ÞË›]ÈÙ[™[˜›ÞO‚ˆÈOˆÙ[™[˜›Þ
]šY]œ›ÛHOH›ÛK•TÑT‹›˜[YJHBˆKˆ
B‚ˆBˆÝ™X[Z[™ÏË›]ÈÈO‚ˆ][JÙ^HHœÝ™X[Z[™ÈŠHÂˆ\ÜÚ\Ý[›ØÚÊˆ^HË^[™Ú[™HHË™[™Ú[™K˜[˜XÚÑœ›ÛHHË™˜[˜XÚÑœ›ÛKˆ˜Z[YH˜[ÙK]™HHYKÛÛ›ÝHHËÛÛ›ÝKˆ™X\ÛÛš[™ÈHËœ™X\ÛÛš[™ËZÙRYˆÈ]š\Ó›Ý›[šÊ
HKˆÛÛØ[ÈHËÛÛØ[ËˆÝÚ]Ú™X\ÛÛˆHËœÝÚ]Ú™X\ÛÛ‹ÛÛÜHH[ˆ
BˆBˆBˆBˆB‚ˆYˆ
ØØ[[Ù[\œ›ÜˆOH[
HÂˆ›ÝÊˆ[ÙYšY\‚ˆ™š[X^ÚY

BˆœY[™ÊÜš^›Û[HM‹™™\XØ[H™
Bˆ˜˜XÚÙÜ›Ý[™
X]\šX[[YK˜ÛÛÜ”ØÚ[YK™\œ›ÜÛÛZ[™\ŠBˆœY[™ÊÜš^›Û[HL‹™™\XØ[H™
Kˆ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[Kˆ
HÂˆ^
ˆØØ[[Ù[\œ›Ü‹ˆÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙTÛX[ˆÛÛÜˆHX]\šX[[YK˜ÛÛÜ”ØÚ[YK›Û‘\œ›ÜÛÛZ[™\‹ˆ
BˆBˆBˆYˆ
]Y]YYÛÛ™š\›X][ÛœËš\Ó›Ý[\J
JHÂˆ[™[™ÐÛÛ™š\›X][Û˜[›™BŠˆ™\]Y\ÝÈH]Y]YYÛÛ™š\›X][ÛœËˆÛ[œÝÙ\ˆHÛ[œÝÙ\ÛÛ™š\›X][Û‹ˆ
BˆBˆÛÛ\ÜÙ\Šˆ˜[YHH[œ]ˆÛ•˜[YPÚ[™ÙHHÈ[œ]H]KˆØ[”Ù[™H[œ]š\Ó›Ý›[šÊ
H	‰ˆÝ™X[Z[™ÈOH[ˆÛ”Ù[™HÈ˜[H[œ]š[J
NÈ[œ]HˆŽÈÛ”Ù[™

HKˆ
BˆBˆÛÜYYØ\Ý
ÛÜYY[ÙYšY\‹˜[YÛŠ[YÛ›Y[›ÝÛPÙ[\ŠKœY[™Ê›ÝÛHHL‹™
JBˆ˜[™XXÝZHH™XXÝ[ÛœÂˆ˜[›ÝHH™XXÝZOË››ÝBˆYˆ
™XXÝZHOH[	‰ˆ›ÝHOH[
HÂˆ][˜ÚYY™™XÝ
›ÝJHÂˆ[^J—ÍL
Bˆ™XXÝZK›Û“›ÝTÚÝÛŠ
BˆBˆ^
ˆ›ÝKˆÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙTÛX[ˆÛÛÜˆHX]\šX[[YK˜ÛÛÜ”ØÚ[YKš[™\œÙSÛ”Ý\™˜XÙKˆ[ÙYšY\ˆH[ÙYšY\‚ˆ˜[YÛŠ[YÛ›Y[›ÝÛPÙ[\ŠBˆœY[™Ê›ÝÛHHM™Ý\H™[™H™
Bˆ˜˜XÚÙÜ›Ý[™
X]\šX[[YK˜ÛÛÜ”ØÚ[YKš[™\œÙTÝ\™˜XÙJBˆœY[™ÊÜš^›Û[HM™™\XØ[H™
Kˆ
BˆBˆ˜[[™[™Ð\ÚÈH™XXÝZOË˜\ÚÂˆYˆ
™XXÝZHOH[	‰ˆ[™[™Ð\ÚÈOH[
HÂˆ™XXÝ[Û“YX[š[™ÔÚY]
ˆ\ÚÈH[™[™Ð\ÚËˆÛ”Ø]™HHÈYX[š[™ËY™™XÝOˆ™XXÝZK›Û”Ø]™SYX[š[™Ê[™[™Ð\ÚËYX[š[™ËY™™XÝ
HKˆÛ”ÚÚ\HÈ™XXÝZK›Û”ÚÚ\YX[š[™Ê[™[™Ð\ÚÊHKˆ
BˆBˆØ]™T›Û\˜YË›]È›ÙHO‚ˆØ]™T›Û\X[ÙÊˆ[š]X[›ÙHH›ÙKˆÛ‘\ÛZ\ÜÈHÈØ]™T›Û\˜YH[KˆÛ”Ø]™HHÈ]KØ]™Y›ÙKYÜË[ÝÐÛÝYO‚ˆÛ”Ø]™UÓXœ˜\žJ]KØ]™Y›ÙKYÜË[ÝÐÛÝY
BˆØ]™T›Û\˜YH[ˆKˆ
BˆBˆBŸB‚‹ÊŠˆš]˜]HÙÙÛH\ÈH[ˆ[Y\˜[
Û‹Y]šXÙJHÚ[ˆÛ‹ˆ
‹ÂÛÛ\ÜØX›Bœš]˜]H[ˆš]˜]T[
ÛŽˆ›ÛÛX[‹ÛÚ[™ÙNˆ
›ÛÛX[ŠHOˆ[š]
HÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[[\˜XÝ[ÛˆH™[Y[X™\ˆÈ]]X›R[\˜XÝ[Û”ÛÝ\˜ÙJ
HBˆ˜[[šÈHYˆ
ÛŠH[Ë‘SQTSš[šÊ
H[ÙHÜË›Û”Ý\™˜XÙU˜\šX[ˆ›ÝÊˆ[ÙYšY\‚ˆšZYÚ[ŠZ[ˆH‹™
Bˆœ™\ÜÑ™YY˜XÚÊ[\˜XÝ[ÛŠBˆ[ŠYˆ
ÛŠH[ÙYšY\‹š[Ê[Ë‘SQTS™XÝ[™ÛTÚ\JH[ÙH[ÙYšY\ŠBˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
Yˆ
ÛŠHÜËœÝ\™˜XÙPÛÛZ[™\’YÚ[ÙHÜËœÝ\™˜XÙPÛÛZ[™\“ÝÙ\Ý
Bˆ˜›Ü™\ŠK™Yˆ
ÛŠH[šÈ[ÙHÜË›Ý][™U˜\šX[™XÝ[™ÛTÚ\JBˆ˜™]™[

Bˆ˜ÛXÚØX›J[\˜XÝ[Û‹[›ÛHHÙ[T›ÛK”ÝÚ]Ú
HÈÛÚ[™ÙJ[ÛŠHBˆœÙ[X[XÜÈÈÛÛ[\ØÜš\[ÛˆHYˆ
ÛŠH”š]˜]HÛˆˆ[ÙH”š]˜]HÙ™ˆˆBˆœY[™ÊÜš^›Û[HM™
Kˆ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[Kˆ
HÂˆØÚÑÛ\
[šËÛÜÙYHÛŠBˆÜXÙ\Š[ÙYšY\‹ÚY
Ë™
JBˆ^
”š]˜]H‹Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[\™ÙKÛÛÜˆH[šÊBˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆØÚÑÛ\
ÛÛÜŽˆ[™›ÚY˜ÛÛ\ÜÙKZK™Ü˜\XÜËÛÛÜ‹ÛÜÙYˆ›ÛÛX[ŠHÂˆØ[˜\Ê[ÙYšY\‹œÚ^™JL‹™M™
JHÂˆ˜[ÈHÚ^™KÚYÈ˜[HÚ^™KšZYÚÈ˜[ÈHÈ
ˆŒM™‚ˆ˜]Ô›Ý[™™XÝ
ÛÛÜ‹ÜYHÙ™œÙ]
‹
ˆYŠKÚ^™HH[™›ÚY˜ÛÛ\ÜÙKZK™Ù[ÛY]žK”Ú^™JË
ˆMYŠKˆÛÜ›™\”˜Y]\ÈH[™›ÚY˜ÛÛ\ÜÙKZK™Ù[ÛY]žKÛÜ›™\”˜Y]\ÊÈ
ˆŒNŠJBˆ˜[šYÚHYˆ
ÛÜÙY
HÈ
ˆŽˆ[ÙHÈ
ˆKŒY‚ˆ˜]Ó[™JÛÛÜ‹Ù™œÙ]
È
ˆŒ™‹
ˆŠKÙ™œÙ]
È
ˆŒ™‹
ˆŒYŠKËÝ›ÚÙPØ\”›Ý[™
Bˆ˜]Ð\˜ÊÛÛÜ‹N‹N‹˜[ÙKÜYHÙ™œÙ]
È
ˆŒ™‹
ˆŒ™ŠKˆÚ^™HH[™›ÚY˜ÛÛ\ÜÙKZK™Ù[ÛY]žK”Ú^™JÈ
ˆ™‹
ˆ™ŠKÝ[HH[™›ÚY˜ÛÛ\ÜÙKZK™Ü˜\XÜË™˜]ÜØÛÜK”Ý›ÚÙJÊJBˆ˜]Ó[™JÛÛÜ‹Ù™œÙ]
È
ˆŽ‹
ˆŒYŠKÙ™œÙ]
šYÚYˆ
ÛÜÙY
H
ˆˆ[ÙH
ˆŒÙŠKËÝ›ÚÙPØ\”›Ý[™
BˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆ[Ù[XÚÙ\ŠÚÚXÙNˆ[Ù[ÚÚXÙK[Ù[Îˆ\ÝÝÝZS[Ù[‹Û”XÚÎˆ
[Ù[ÚÚXÙJHOˆ[š]
HÂˆ˜\ˆÜ[ˆžH™[Y[X™\ˆÈ]]X›TÝ]SÙŠ˜[ÙJHBˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[
[™Ú[™KX™[
HHÚ[ˆ
ÚÚXÙJHÂˆ[Ù[ÚÚXÙK]]ÈOˆ[È]]È‚ˆ\È[Ù[ÚÚXÙK“ØØ[OˆÚÚXÙK™[™Ú[™HÈÚÚXÙK™[™Ú[™K›X™[ˆ\È[Ù[ÚÚXÙK”™[[ÝHOˆ[™Ú[™RY“ÕÕRILŒÈ
[Ù[Ë™š\œÝÜ“[ÈYšYOHÚÚXÙK›[Ù[YOË›˜[YHÎˆÚÚXÙK›[Ù[Y
BˆBˆ›ÞÂˆ›ÝÊˆ[ÙYšY\‚ˆšZYÚ[ŠZ[ˆHÍ‹™
BˆÚY[ŠX^HŒŒ™
Bˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK‘›ÜÝÛ“\Ý
HÈÜ[ˆHYHBˆœY[™ÊÜš^›Û[H™
Kˆ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[Kˆ
HÂˆ˜[[ÈHÚ[ˆ
[™Ú[™JHÈ[Oˆ[ËSP‘TŽÈ[™Ú[™RY“ÕÕRHOˆ[ËÖPSŽÈ[ÙHOˆ[Ë‘SQTSBˆ[™Ú[™TÚYÚ[
[™Ú[™K[Ëš[šÊ
KK™
BˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆ^
“[Ù[‹Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[\™ÙKÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[
Bˆ^
X™[Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[\™ÙKÛÛÜˆHÜË›Û”Ý\™˜XÙKX^[™\ÈHKÝ™\™›ÝÈH^Ý™\™›ÝË‘[\Ú\Ë[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
Y‹š[H˜[ÙJJBˆÜXÙ\Š[ÙYšY\‹ÚY
‹™
JBˆ˜[Ú]ˆHÜË›Û”Ý\™˜XÙU˜\šX[ˆØ[˜\Ê[ÙYšY\‹œÚ^™JL™‹™
JHÂˆ˜]Ó[™JÚ]‹Ù™œÙ]
‹ŠKÙ™œÙ]
Ú^™KÚYÈ‹Ú^™KšZYÚ
KÙ‹Ý›ÚÙPØ\”›Ý[™
Bˆ˜]Ó[™JÚ]‹Ù™œÙ]
Ú^™KÚYÈ‹Ú^™KšZYÚ
KÙ™œÙ]
Ú^™KÚYŠKÙ‹Ý›ÚÙPØ\”›Ý[™
BˆBˆBˆ›ÜÝÛ“Y[J^[™YHÜ[‹Û‘\ÛZ\ÜÔ™\]Y\ÝHÈÜ[ˆH˜[ÙHJHÂˆ›ÜÝÛ“Y[R][J^HÈ^
]]È
›Ý]\ˆXÚY\ÊHŠHKÛÛXÚÈHÈÜ[ˆH˜[ÙNÈÛ”XÚÊ[Ù[ÚÚXÙK]]ÊHJBˆ\ÝÙŠ[™Ú[™RY“S“Ë[™Ú[™RY‘ÑSSPK[™Ú[™RY‘ÑÕQŠK™›Ü‘XXÚÈHO‚ˆ›ÜÝÛ“Y[R][JˆXY[™ÒXÛÛˆHÈ[™Ú[™TÚYÚ[
K[Ë‘SQTSš[šÊ
KK™
HKˆ^HÈ^
‰ÙK›X™[H
Û‹Y]šXÙJHŠHKÛÛXÚÈHÈÜ[ˆH˜[ÙNÈÛ”XÚÊ[Ù[ÚÚXÙK“ØØ[
JJHKˆ
BˆBˆYˆ
[Ù[Ëš\Ñ[\J
JHÂˆ›ÜÝÛ“Y[R][J^HÈ^
“›ÈÕÕRH[Ù[È
ÚXÚÈÙ][™ÜÊHŠHKÛÛXÚÈHÈÜ[ˆH˜[ÙHK[˜X›YH˜[ÙJBˆBˆ[Ù[Ë™›Ü‘XXÚÈHO‚ˆ›ÜÝÛ“Y[R][JˆXY[™ÒXÛÛˆHÈ[™Ú[™TÚYÚ[
[™Ú[™RY“ÕÕRK[ËÖPS‹š[šÊ
KK™
HKˆ^HÂˆÛÛ[[Š[ÙYšY\‹ÚY[ŠX^HÌ™
JHÂˆ^
K›˜[YKX^[™\ÈHKÝ™\™›ÝÈH^Ý™\™›ÝË‘[\Ú\ÊBˆYˆ
K›˜[YHOHKšY
HÂˆ^
KšYÝ[HHX]\šX[[YK\ÙÜ˜\K›X™[ÛX[X^[™\ÈH‹Ý™\™›ÝÈH^Ý™\™›ÝË‘[\Ú\ÊBˆBˆBˆKˆÛÛXÚÈHÈÜ[ˆH˜[ÙNÈÛ”XÚÊ[Ù[ÚÚXÙK”™[[ÝJKšY
JHKˆ
BˆBˆBˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆY\ÜØYÙJˆNˆY\ÜØYÙQ[]KÛÛÜNˆ
Ýš[™ÊHOˆ[š]Û”Ø]™T›Û\ˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÜXZÚ[™Îˆ›ÛÛX[ˆH˜[ÙKÛ”ÜXZÎˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÊŠˆ\È›ÝÉÜÈ™XXÝ[ÛœËÛ\Ýš\œÝˆ
‹Âˆ™XXÝ[ÛœÎˆ\ÝÝš[™ÏˆH[\S\Ý

KˆÊŠˆ\È›ÝÉÜÈ™XXÝÙ^NÈÜˆÝÙ\ˆ›Üˆ›ÈÙ^Kˆ
‹Âˆ™XXÝˆ™XXÝ\™Ù]ÈH[ˆÛ”™]žNˆ


HOˆ[š]
OÈH[ˆÛÙ[™Ò[˜›Þˆ

Ýš[™ÊHOˆ[š]
OÈH[ŠHÂˆYˆ
Kœ›ÛHOH›ÛK•TÑT‹›˜[YJHÂˆ\Ù\X˜›JK˜ÛÛ[ÛÛÜKÛ”Ø]™T›Û\ÛÙ[™Ò[˜›Þ
BˆH[ÙHÂˆ˜[[™Ú[™HHK™[™Ú[™OË›]È[Ø]Ú[™ÈÈ[™Ú[™RY˜[YSÙŠ]
HK™Ù]Ü“[

HBˆ˜[œ›ÛHHK™˜[˜XÚÑœ›ÛOË›]È[Ø]Ú[™ÈÈ[™Ú[™RY˜[YSÙŠ]
HK™Ù]Ü“[

HBˆ˜[ÛÛØ[ÈH™[Y[X™\ŠKÛÛØ[ÒœÛÛŠHÂˆKÛÛØ[ÒœÛÛË›]È˜]ÈO‚ˆ[Ø]Ú[™ÈÈœÛÛ‹™XÛÙQœ›ÛTÝš[™Ï\ÝÛÛØ[™XÛÜ™Š˜]ÊHK™Ù]Ü“[

BˆK›Ü‘[\J
BˆBˆ\ÜÚ\Ý[›ØÚÊˆ^HK˜ÛÛ[[™Ú[™HH[™Ú[™K˜[˜XÚÑœ›ÛHHœ›ÛKˆ˜Z[YHKš\Ñ\œ›Ü‹]™HH˜[ÙKˆ™X\ÛÛš[™ÈHKœ™X\ÛÛš[™ËÛÛØ[ÈHÛÛØ[ËˆÝÚ]Ú™X\ÛÛˆHÝÚ]Ú™X\ÛÛ“ÙŠKœ›Ý]T™X\ÛÛŠKY[[ÜžS›ÝHHY[[ÜžS›ÝSÙŠKœ›Ý]T™X\ÛÛŠKˆÛÛÜHHÛÛÜKÛ”Ø]™T›Û\HÛ”Ø]™T›Û\ˆÛ”Ù[™Ò[˜›ÞHÛ”Ù[™Ò[˜›ÞˆÛ‘Y]žHHÛ”™]žKˆËÈ\œ›Üˆ›ÝÜÈ\™H›Ý™XY[ÝY‚ˆÜXZÚ[™ÈHÜXZÚ[™ËÛ”ÜXZÈHYˆ
Kš\Ñ\œ›ÜŠH[[ÙHÛ”ÜXZËˆ™XXÝ[ÛœÈH™XXÝ[ÛœËˆËÈ\œ›Üˆ›ÝÜÈZÙH›È™XXÝ[ÛœË‚ˆ™XXÝHYˆ
Kš\Ñ\œ›ÜŠH[[ÙH™XXÝˆ
BˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆ\Ù\X˜›Jˆ^ˆÝš[™ËˆÛÛÜNˆ
Ýš[™ÊHOˆ[š]ˆÛ”Ø]™T›Û\ˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÛ”Ù[™Ò[˜›Þˆ

Ýš[™ÊHOˆ[š]
OÈH[ŠHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[\ÙPY\›ÑÛ\ÜÈH\ÐY\›Ê
HØØ[^[™YÛÛÜœË˜Ý\œ™[™\šÂˆ›ÝÊ[ÙYšY\‹™š[X^ÚY

KœY[™ÊÝ\HM‹™
KÜš^›Û[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[‘[™™\XØ[[YÛ›Y[H[YÛ›Y[›ÝÛJHÂˆYˆ
Û”Ù[™Ò[˜›ÞOH[	‰ˆ^š\Ó›Ý›[šÊ
JHÂˆXÝ[Û•YÐÚ\
’[˜›ÞŠHÈÛ”Ù[™Ò[˜›Þ
^
HBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆBˆYˆ
Û”Ø]™T›Û\OH[	‰ˆ^š\Ó›Ý›[šÊ
JHÂˆØ]™T›Û\Ú\ÈÛ”Ø]™T›Û\
^
HBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆBˆÛÜP]ÛˆÈÛÛÜJ^
HBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆÙ[XÝ[ÛÛÛZ[™\Šˆ[ÙYšY\ˆH[ÙYšY\‚ˆÙZYÚ
Y‹š[H˜[ÙJBˆ[ŠˆYˆ
\ÙPY\›ÑÛ\ÜÊHÂˆ[ÙYšY\‹˜Y\›ÑÛ\ÜÐØ\™
Ú\HHY\›Ô[™[Ú\KYÙSÛ”šYÚHYJBˆH[ÙHÂˆ[ÙYšY\‚ˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\’YÚ
Bˆ˜›Ü™\ŠK™ÜË›Ý][™U˜\šX[™XÝ[™ÛTÚ\JBˆ˜™]™[

BˆKˆ
BˆœY[™ÊÜš^›Û[HM‹™™\XØ[HLK™
Kˆ
HÂˆ^
ˆ^ˆÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙS\™ÙK˜ÛÜJ[™RZYÚHŒ‹œÜ
KˆÛÛÜˆHYˆ
\ÙPY\›ÑÛ\ÜÊHY\›ÒXÙU^[ÙHÜË›Û”Ý\™˜XÙKˆ
BˆBˆBŸB‚‹ÊŠ‚ˆ
ˆ\ÜÚ\Ý[™\NˆH˜Z\ÙYÛXˆÚ]H›Ý]H˜YÙHšY[™È]ÈÜYÙKÛÈ]™\žH[œÝÙ\ˆØ^\Âˆ
ˆÚXÚ[™Ú[™H›ÙXÙY]™Y›Ü™H[ÝH™XY]‚ˆ
‹ÂÛÛ\ÜØX›Bœš]˜]H[ˆ\ÜÚ\Ý[›ØÚÊˆ^ˆÝš[™Ë[™Ú[™Nˆ[™Ú[™RYË˜[˜XÚÑœ›ÛNˆ[™Ú[™RYË˜Z[Yˆ›ÛÛX[‹]™Nˆ›ÛÛX[‹ˆÛÛ›ÝNˆÝš[™ÏÈH[™X\ÛÛš[™ÎˆÝš[™ÏÈH[ÛÛØ[Îˆ\ÝÛÛØ[™XÛÜ™ˆH[\S\Ý

KˆÝÚ]Ú™X\ÛÛŽˆÝš[™ÏÈH[ÛÛÜNˆ

Ýš[™ÊHOˆ[š]
OËÛØ]™T›Û\ˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÛ”Ù[™Ò[˜›Þˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÛ”™]žNˆ


HOˆ[š]
OÈH[ˆÜXZÚ[™Îˆ›ÛÛX[ˆH˜[ÙKÛ”ÜXZÎˆ

Ýš[™ÊHOˆ[š]
OÈH[ˆÊŠˆ›Y[[ÜžNˆˆˆÚ[ˆH[œÝÙ\š[™È[™Ú[™HØ\ÈÚ]™[ˆˆY[[ÜžHÝÜ™H™XÛÜ™È[™^XÛÛˆ[šY\Ëˆ
‹ÂˆY[[ÜžS›ÝNˆÝš[™ÏÈH[ˆÊŠˆ[[ÚšHÛˆ\È™\KÛ\Ýš\œÝˆ
‹Âˆ™XXÝ[ÛœÎˆ\ÝÝš[™ÏˆH[\S\Ý

KˆÊŠˆ™XXÝÙ^H[™›ÝÎÈ[Y\È[H
Ý™X[Z[™È[™\œ›Üˆ›ÝÜÊKˆ
‹Âˆ™XXÝˆ™XXÝ\™Ù]ÈH[ŠHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜\ˆ™XXÝÜ[ˆžH™[Y[X™\”Ø]™XX›HÈ]]X›TÝ]SÙŠ˜[ÙJHBˆÛÛ[[Š[ÙYšY\‹™š[X^ÚY

KœY[™Ê[™HŽ™
JHÂˆ›ÝÊ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[JHÂˆ›Ý]P˜YÙJ[™Ú[™K˜[˜XÚÑœ›ÛHH˜[˜XÚÑœ›ÛK˜Z[YH˜Z[Y]™HH]™K[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÝ\HL‹™
JBˆY[[ÜžS›ÝOË›]Âˆ^
]Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[ÛX[ÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÝ\H™
JBˆBˆÜXÙ\Š[ÙYšY\‹ÙZYÚ
YŠJBˆYˆ
Û”™]žHOH[
HÂˆXÝ[Û•YÐÚ\
”™]žH‹XØÙ[HY\›ÐÞX™\ÞX[‹ÛÛXÚÈHÛ”™]žJBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆBˆYˆ
Û”Ù[™Ò[˜›ÞOH[	‰ˆ^š\Ó›Ý›[šÊ
JHÂˆXÝ[Û•YÐÚ\
’[˜›ÞŠHÈÛ”Ù[™Ò[˜›Þ
^
HBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆBˆYˆ
Û”Ø]™T›Û\OH[	‰ˆ^š\Ó›Ý›[šÊ
JHÂˆØ]™T›Û\Ú\ÈÛ”Ø]™T›Û\
^
HBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆBˆYˆ
™XXÝOH[	‰ˆ^š\Ó›Ý›[šÊ
JHÂˆ™XXÝ]ÛŠ™XXÝÜ[ŠHÂˆYˆ
\™XXÝÜ[ŠH™XXÝ›Û”›ÝÓÜ[™Y

Bˆ™XXÝÜ[ˆH\™XXÝÜ[‚ˆBˆBˆYˆ
Û”ÜXZÈOH[	‰ˆ^š\Ó›Ý›[šÊ
JHÜÜXZÐ]ÛŠÜXZÚ[™ÊHÈÛ”ÜXZÊ^
HHBˆYˆ
ÛÛÜHOH[	‰ˆ^š\Ó›Ý[\J
JHÛÜP]ÛˆÈÛÛÜJ^
HBˆBˆÝÚ]Ú™X\ÛÛË›]Âˆ^
ˆ”ÝÚ]ÚY™XØ]\ÙH	]‹ˆÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙTÛX[ÛÛÜˆH[ËSP‘T‹š[šÊ
Kˆ[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÝ\HM™ÜH™
Kˆ
BˆBˆ˜[\ÙPY\›ÑÛ\ÜÈH\ÐY\›Ê
HØØ[^[™YÛÛÜœË˜Ý\œ™[™\šÂˆÛÛ[[Šˆ[ÙYšY\‚ˆœY[™ÊÜH‹™
Bˆ[ŠYˆ
ÛÛÜHOH[	‰ˆ^š\Ó›Ý[\J
JH[ÙYšY\‹˜ÛÛXš[™YÛXÚØX›JÛ“Û™ÐÛXÚÓX™[HÛÜH‹Û“Û™ÐÛXÚÈHÈÛÛÜJ^
HKÛÛXÚÈHßJH[ÙH[ÙYšY\ŠBˆ[ŠˆYˆ
\ÙPY\›ÑÛ\ÜÊHÂˆ[ÙYšY\‹˜Y\›ÑÛ\ÜÐØ\™
Ú\HHY\›Ô[™[Ú\KYÙSÛ”šYÚH˜[ÙK˜Z[YH˜Z[Y
BˆH[ÙHÂˆ[ÙYšY\‚ˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
Yˆ
˜Z[Y
HÜË™\œ›ÜÛÛZ[™\ˆ[ÙHÜËœÝ\™˜XÙPÛÛZ[™\“ÝÙ\Ý
Bˆ˜™]™[

BˆKˆ
BˆœY[™ÊÜš^›Û[HM‹™™\XØ[HL‹™
Kˆ
HÂˆYˆ
\™X\ÛÛš[™Ëš\Ó[Ü›[šÊ
HÛÛØ[Ëš\Ó›Ý[\J
JHÂˆ™X\ÛÛš[™Ð[™ÛÛÐØ\™
™X\ÛÛš[™ÈH™X\ÛÛš[™ËÛÛØ[ÈHÛÛØ[Ë]™HH]™JBˆH[ÙHÂˆÛÛ›ÝOË›]Âˆ^
]Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[ÛX[ÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[[ÙYšY\ˆH[ÙYšY\‹œY[™Ê›ÝÛHH‹™
JBˆBˆBˆÙ[XÝ[ÛÛÛZ[™\ˆÂˆ˜[›ÙTÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙS\™ÙK˜ÛÜJ[™RZYÚHŒ‹œÜ
BˆYˆ
˜Z[Y^š\Ñ[\J
JHÂˆ^
ˆ^šY‘[\HÈYˆ
[™Ú[™HOH[
HÚÛÜÚ[™È[ˆ[™Ú[™Hˆ[ÙH•[šÚ[™ÈˆKˆÝ[HH›ÙTÝ[KˆÛÛÜˆHÚ[ˆÈ˜Z[YOˆÜË›Û‘\œ›ÜÛÛZ[™\ŽÈ^š\Ñ[\J
HOˆÜË›Û”Ý\™˜XÙU˜\šX[È[ÙHOˆÜË›Û”Ý\™˜XÙHKˆ
BˆH[ÙHÂˆX\šÙÝÛÛÛ[
^ÜË›Û”Ý\™˜XÙK›ÙTÝ[K]™HH]™JBˆBˆBˆBˆYˆ
™XXÝOH[	‰ˆ™XXÝÜ[ŠHÂˆ™XXÝ[Û”›ÝÊ™XXÝœ[]K™XXÝ[ÛœË™XXÝ›Û”XÚË™XXÝœ™]žRÙ^\Ë™XXÝœ™]žP›ØÚÙY
BˆBˆ™XXÝ[ÛÚ\Ê™XXÝ[ÛœËÛ”™[[Ý™HH™XXÝË›Û”XÚÊBˆBŸB‚‹ÊŠˆÚ]H™XXÝÙ^HÙˆÛ™H™\H™YYÎÈ™[Y[X™\™Y\ˆ›ÝÈÛÈ]Ý^\ÈHØ[YH[œÝ[˜ÙH™]ÙY[ˆÚÙ[œËˆ
‹Â[[]]X›Bœš]˜]HÛ\ÜÈ™XXÝ\™Ù]
ˆ˜[[]Nˆ\ÝÝš[™Ï‹ˆ˜[Û”XÚÎˆ
Ýš[™ÊHOˆ[š]ˆ˜[Û”›ÝÓÜ[™Yˆ

HOˆ[š]ˆÊŠˆ›Ü›X[\ÙYÙ^\ÈÙˆ™]žH[[ÚšKˆ
‹Âˆ˜[™]žRÙ^\ÎˆÙ]Ýš[™ÏˆH[\TÙ]

KˆÊŠˆÚH™]žH\È›ÝÙ™™\™YÛˆ\È™\KÜˆ[Ú[ˆ]\Ëˆ
‹Âˆ˜[™]žP›ØÚÙYˆÝš[™ÏÈH[ŠB‚‹ÊŠˆÜXZÈÈÝÜÙ^H™^ÈÛÜH
ÌLLŠNˆHÜXZÙ\ˆÛ\ÜˆHÝÜÜ]X\™HÚ[H\È™\H\È™XY[ÝYˆ
‹ÂÛÛ\ÜØX›Bœš]˜]H[ˆÜXZÐ]ÛŠÜXZÚ[™Îˆ›ÛÛX[‹ÛÛXÚÎˆ

HOˆ[š]
HÂˆ˜[[šÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YK›Û”Ý\™˜XÙU˜\šX[ˆ›Þ
ˆ[ÙYšY\‹œÚ^™J™
K˜Û\
™XÝ[™ÛTÚ\JBˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK]Û‹ÛÛXÚÈHÛÛXÚÊBˆœÙ[X[XÜÈÈÛÛ[\ØÜš\[ÛˆHYˆ
ÜXZÚ[™ÊH”ÝÜ™XY[™È[ÝYˆ[ÙH”™XY[ÝYˆKˆÛÛ[[YÛ›Y[H[YÛ›Y[Ù[\‹ˆ
HÂˆØ[˜\Ê[ÙYšY\‹œÚ^™JMK™
JHÂˆ˜[ÈHÚ^™KÚYˆYˆ
ÜXZÚ[™ÊHÂˆ˜]Ô™XÝ
[šËÜYHÙ™œÙ]
È
ˆŒN‹È
ˆŒNŠKÚ^™HH[™›ÚY˜ÛÛ\ÜÙKZK™Ù[ÛY]žK”Ú^™JÈ
ˆ‹È
ˆŠJBˆH[ÙHÂˆ˜[ÛÛ™HH]

K˜\HÂˆ[Ý™UÊ‹È
ˆŒÍYŠNÈ[™UÊÈ
ˆŒŒ™‹È
ˆŒÍYŠNÈ[™UÊÈ
ˆY‹È
ˆŒYŠBˆ[™UÊÈ
ˆY‹È
ˆŽYŠNÈ[™UÊÈ
ˆŒŒ™‹È
ˆYŠNÈ[™UÊ‹È
ˆYŠNÈÛÜÙJ
BˆBˆ˜]Ô]
ÛÛ™K[šÊBˆ˜]Ð\˜Êˆ[šËÝ\[™ÛHHML‹ÝÙY\[™ÛHHL‹\ÙPÙ[\ˆH˜[ÙKˆÜYHÙ™œÙ]
È
ˆŒÙ‹È
ˆŒ™ŠKÚ^™HH[™›ÚY˜ÛÛ\ÜÙKZK™Ù[ÛY]žK”Ú^™JÈ
ˆ™‹È
ˆ™ŠKˆÝ[HHÝ›ÚÙJÚYHÈ
ˆŒLY‹Ø\HÝ›ÚÙPØ\”›Ý[™
Kˆ
BˆBˆBˆBŸB‚‹ÊŠˆ[\HÚ]ˆ^Z[œÈH™YH[™Ú[™\È\ÈHXÝX[›Ý][™ÈX\[ˆÙ™™\œÈÝ\\œËˆ
‹ÂÜ[Š^\š[Y[[^[Ý]\NŽ˜Û\ÜÊBÛÛ\ÜØX›Bœš]˜]H[ˆÚ][\TÝ]Jš]˜]S[ÙNˆ›ÛÛX[‹Û”ÝYÙÙ\Ý[ÛŽˆ
Ýš[™ÊHOˆ[š][ÙYšY\Žˆ[ÙYšY\ˆH[ÙYšY\ŠHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆÛÛ[[Š[ÙYšY\‹™š[X^ÚY

KœY[™ÊÜš^›Û[H™
K™\XØ[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[Ù[\ŠHÂˆ^
\ÚÈ[ž][™Ëˆ‹Ý[HHX]\šX[[YK\ÙÜ˜\K™\Ü^TÛX[˜ÛÜJ›ÛÚ^™HHÍœÜ]\”ÜXÚ[™ÈH
LŽ
KœÜ
KÛÛÜˆHÜË›Û”Ý\™˜XÙJBˆ^
ˆ‘XXÚ™\H\ÈYÙÙYÚ]H[™Ú[™H]Ü›ÝH]ˆ‹ˆÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙS\™ÙKÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[ˆ[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÜH‹™›ÝÛHHŒ‹™
Kˆ
Bˆ›Ý]S[™J[™Ú[™RY“S“Ë”ÚÜ]Y\Ý[ÛœÈ‹“Ûˆ\ÈÛ™H‹[˜X›YHYJBˆ›Ý]S[™J[™Ú[™RY‘ÑSSPK•[Y\œË[šÜË›Ý\È‹“Ûˆ\ÈÛ™H‹[˜X›YHYJBˆ›Ý]S[™J[™Ú[™RY“ÕÕRK“Û™ÈÚ]ËÛÝY[Ù[È‹Yˆ
š]˜]S[ÙJH“Ù™ˆÚ[Hš]˜]H\ÈÛˆˆ[ÙH–[Ý\ˆÛYHÙ\™\ˆ‹[˜X›YH\š]˜]S[ÙK\ÝHYJBˆÜXÙ\Š[ÙYšY\‹œY[™ÊÜHŒ‹™
JBˆ›ÝÔ›ÝÊÜš^›Û[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[œÜXÙYžJ™
K™\XØ[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[œÜXÙYžJ™
JHÂˆ\ÝÙŠ”Ù]HLZ[]H[Y\ˆ‹”™[Y[X™\ˆ^HØÚÙ\ˆ\ÈŒM‹‘^Z[ˆ\È\œ›ÜˆŠK™›Ü‘XXÚÈÈO‚ˆ^
ˆËˆÝ[HHX]\šX[[YK\ÙÜ˜\K›X™[\™ÙKˆÛÛÜˆHÜË›Û”Ý\™˜XÙKˆ[ÙYšY\ˆH[ÙYšY\‚ˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\’YÚ
Bˆ˜™]™[

Bˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK]ÛŠHÈÛ”ÝYÙÙ\Ý[ÛŠÊHBˆœY[™ÊÜš^›Û[HM™™\XØ[HL™
Kˆ
BˆBˆBˆBŸB‚‹ÊŠˆÛ™HÝÜÛˆH›Ý]HX\ˆÚYÚ[ÛˆH™\XØ[˜Z[\ÚÈÛˆHYÚ\™H][œÈÛˆHšYÚˆ
‹ÂÛÛ\ÜØX›Bœš]˜]H[ˆ›Ý]S[™J[™Ú[™Nˆ[™Ú[™RY\ÚÎˆÝš[™ËÚ\™NˆÝš[™Ë[˜X›Yˆ›ÛÛX[‹\Ýˆ›ÛÛX[ˆH˜[ÙJHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[[ÈHYˆ
[™Ú[™K›ØØ[
H[Ë‘SQTS[ÙH[ËÖPS‚ˆ›ÝÊ[ÙYšY\‹™š[X^ÚY

K˜[JYˆ
[˜X›Y
HYˆ[ÙHYŠK™\XØ[[YÛ›Y[H[YÛ›Y[•Ü
HÂˆÛÛ[[Š[ÙYšY\‹ÚY
N™
KÜš^›Û[[YÛ›Y[H[YÛ›Y[Ù[\’Üš^›Û[JHÂˆ›Þ
[ÙYšY\‹œY[™ÊÜHK™
JHÈ[™Ú[™TÚYÚ[
[™Ú[™K[Ëš[šÊ
KL‹™
HBˆYˆ
[\Ý
H›Þ
[ÙYšY\‹œY[™Ê™\XØ[H™
KÚY
‹™
KšZYÚ[ŠZ[ˆHÌ™
K˜˜XÚÙÜ›Ý[™
ÜË›Ý][™U˜\šX[
JBˆBˆÜXÙ\Š[ÙYšY\‹ÚY
M™
JBˆÛÛ[[Š[ÙYšY\‹ÙZYÚ
YŠKœY[™Ê›ÝÛHHYˆ
\Ý
H™[ÙHL™
JHÂˆ›ÝÊ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[JHÂˆ^
[™Ú[™K›X™[Ý[HHX]\šX[[YK\ÙÜ˜\K]TÛX[ÛÛÜˆHÜË›Û”Ý\™˜XÙJBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆ^
Ú\™KÝ[HHX]\šX[[YK\ÙÜ˜\K›X™[ÛX[ÛÛÜˆH[Ëš[šÊ
JBˆBˆ^
\ÚËÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙTÛX[ÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[
BˆBˆBŸB‚‹ÊŠˆ[ÛÛ\ÜÙ\ˆÚ]H›Ý[™Ù[™Ù^KZÙHHÙ^X›Ø\™[ØÚÝ\ÉÈ[\ˆÙ^Kˆ
‹ÂÛÛ\ÜØX›Bœš]˜]H[ˆÛÛ\ÜÙ\Š˜[YNˆÝš[™ËÛ•˜[YPÚ[™ÙNˆ
Ýš[™ÊHOˆ[š]Ø[”Ù[™ˆ›ÛÛX[‹Û”Ù[™ˆ

HOˆ[š]
HÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[\ÙPY\›ÑÛ\ÜÈH\ÐY\›Ê
HØØ[^[™YÛÛÜœË˜Ý\œ™[™\šÂˆ›ÝÊˆ[ÙYšY\‚ˆ™š[X^ÚY

BˆœY[™ÊÝ\HL‹™[™HL‹™ÜH‹™›ÝÛHHL™
Bˆ[ŠˆYˆ
\ÙPY\›ÑÛ\ÜÊHÂˆ[ÙYšY\‹˜Y\›ÑÛ\ÜÐØ\™
Ú\HHY\›Ô[™[Ú\KYÙSÛ”šYÚH˜[ÙJBˆH[ÙHÂˆ[ÙYšY\‚ˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\’YÚ
Bˆ˜›Ü™\ŠK™ÜË›Ý][™U˜\šX[™XÝ[™ÛTÚ\JBˆ˜™]™[

BˆKˆ
BˆœY[™ÊÝ\HŒ™[™H‹™ÜH‹™›ÝÛHH‹™
Kˆ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[Kˆ
HÂˆ›Þ
[ÙYšY\‹ÙZYÚ
YŠKœY[™Ê™\XØ[HL™
JHÂˆYˆ
˜[YKš\Ñ[\J
JH^
“Y\ÜØYÙH‹Ý[HHX]\šX[[YK\ÙÜ˜\K˜›ÙS\™ÙKÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[
Bˆ˜\ÚXÕ^šY[
ˆ˜[YKÛ•˜[YPÚ[™ÙKˆ^Ý[HHX]\šX[[YK\ÙÜ˜\K˜›ÙS\™ÙK˜ÛÜJÛÛÜˆHÜË›Û”Ý\™˜XÙJKˆÝ\œÛÜœ\ÚHÛÛYÛÛÜŠÜËœš[X\žJKˆX^[™\ÈHKˆ[ÙYšY\ˆH[ÙYšY\‹™š[X^ÚY

KœÙ[X[XÜÈÈÛÛ[\ØÜš\[ÛˆH“Y\ÜØYÙHˆKˆ
BˆBˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆ˜[[\˜XÝ[ÛˆH™[Y[X™\ˆÈ]]X›R[\˜XÝ[Û”ÛÝ\˜ÙJ
HBˆ›Þ
ˆ[ÙYšY\‚ˆœÚ^™J™
Bˆœ™\ÜÑ™YY˜XÚÊ[\˜XÝ[ÛŠBˆ[ŠYˆ
Ø[”Ù[™
H[ÙYšY\‹š[Ê[ËÖPS‹™XÝ[™ÛTÚ\JH[ÙH[ÙYšY\ŠBˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
Yˆ
Ø[”Ù[™
HÜËœš[X\žH[ÙHÜËœÝ\™˜XÙPÛÛZ[™\’YÚ\Ý
Bˆ˜™]™[
ÛÜÜÞHHØ[”Ù[™
Bˆ˜ÛXÚØX›J[\˜XÝ[Û‹[[˜X›YHØ[”Ù[™›ÛHHÙ[T›ÛK]Û‹ÛÛXÚÈHÛ”Ù[™
BˆœÙ[X[XÜÈÈÛÛ[\ØÜš\[ÛˆH”Ù[™ˆKˆÛÛ[[YÛ›Y[H[YÛ›Y[Ù[\‹ˆ
HÂˆ˜[[šÈHYˆ
Ø[”Ù[™
HÜË›Û”š[X\žH[ÙHÜË›Ý][™BˆØ[˜\Ê[ÙYšY\‹œÚ^™JN™
JHÂˆ˜[ÈHÚ^™KÚYÈ˜[ÝÈHÈ
ˆŒLÙ‚ˆ˜]Ó[™J[šËÙ™œÙ]
ÈÈ‹È
ˆŽYŠKÙ™œÙ]
ÈÈ‹È
ˆŒMYŠKÝËÝ›ÚÙPØ\”›Ý[™
Bˆ˜]Ó[™J[šËÙ™œÙ]
ÈÈ‹È
ˆŒMYŠKÙ™œÙ]
È
ˆŒN‹È
ˆÙŠKÝËÝ›ÚÙPØ\”›Ý[™
Bˆ˜]Ó[™J[šËÙ™œÙ]
ÈÈ‹È
ˆŒMYŠKÙ™œÙ]
È
ˆŽ™‹È
ˆÙŠKÝËÝ›ÚÙPØ\”›Ý[™
BˆBˆBˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆ™X\ÛÛš[™Ð[™ÛÛÐØ\™
ˆ™X\ÛÛš[™ÎˆÝš[™ÏËˆÛÛØ[Îˆ\ÝÛÛØ[™XÛÜ™‹ˆ]™Nˆ›ÛÛX[‹ŠHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜\ˆ^[™YžH™[Y[X™\”Ø]™XX›J]™JHÈ]]X›TÝ]SÙŠ]™JHBˆ˜[XY\ˆHZ[\ÝÂˆYˆ
\™X\ÛÛš[™Ëš\Ó[Ü›[šÊ
JHY
”™X\ÛÛš[™È
	Ü™X\ÛÛš[™Ë›[™ÝHÚ\œÊHŠBˆYˆ
ÛÛØ[Ëš\Ó›Ý[\J
JHY
•ÛÛÈ
	ÝÛÛØ[ËœÚ^™_JHŠBˆKš›Ú[•ÔÝš[™Êˆ8 (ˆŠBˆÛÛ[[Šˆ[ÙYšY\‚ˆ™š[X^ÚY

BˆœY[™Ê›ÝÛHH™
Bˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\“ÝË™XÝ[™ÛTÚ\JBˆ˜›Ü™\ŠK™ÜË›Ý][™K™XÝ[™ÛTÚ\JBˆ˜ÛXÚØX›HÈ^[™YHY^[™YBˆœY[™ÊÜš^›Û[HL™™\XØ[H™
Kˆ
HÂˆ›ÝÊ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[JHÂˆ^
XY\‹Ý[HHÛÙTÝ[KÛÛÜˆHÜËœš[X\žK[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠJBˆ^
Yˆ
^[™Y
H’YHˆ[ÙH”ÚÝÈ‹Ý[HHÛÙTÝ[KÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[
BˆBˆYˆ
^[™Y
HÂˆYˆ
\™X\ÛÛš[™Ëš\Ó[Ü›[šÊ
JHÂˆ^
ˆ™X\ÛÛš[™Ëš[J
KˆÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙTÛX[ˆÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[ˆ[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÜH‹™
Kˆ
BˆBˆÛÛØ[Ë™›Ü‘XXÚÈÈO‚ˆÛÛ[[Šˆ[ÙYšY\‚ˆ™š[X^ÚY

BˆœY[™ÊÜH‹™
Bˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\“ÝÙ\Ý™XÝ[™ÛTÚ\JBˆ˜›Ü™\ŠK™ÜË›Ý][™U˜\šX[™XÝ[™ÛTÚ\JBˆœY[™Ê™
Kˆ
HÂˆ^
ÐS	ÝË›˜[Y_H‹Ý[HHÛÙTÝ[KÛÛÜˆHÜË\X\žJBˆYˆ
Ë˜\™Ý[Y[Ëš\Ó›Ý›[šÊ
H	‰ˆË˜\™Ý[Y[ÈOHžßHŠHÂˆ^
Ë˜\™Ý[Y[ËÝ[HHÛÙTÝ[KÛÛÜˆHÜË›Û”Ý\™˜XÙU˜\šX[[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÜH‹™
JBˆBˆËœ™\Ý[Ë›]ÈÝ]O‚ˆ^
”‘TÕSˆ	Ý]‹Ý[HHÛÙTÝ[KÛÛÜˆHÜË›Û”Ý\™˜XÙK[ÙYšY\ˆH[ÙYšY\‹œY[™ÊÜH™
JBˆBˆBˆBˆBˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆ[™[™ÐÛÛ™š\›X][Û˜[›™\Šˆ™\]Y\ÝÎˆ\ÝÛÛ™š\›X][Ûœ›ÚÙ\‹”™\]Y\Ý‹ˆÛ[œÝÙ\Žˆ
Û™Ë›ÛÛX[ŠHOˆ[š]ŠHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆÛÛ[[Šˆ[ÙYšY\‚ˆ™š[X^ÚY

BˆœY[™ÊÜš^›Û[HL‹™™\XØ[H™
Bˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\’YÚ™XÝ[™ÛTÚ\JBˆ˜›Ü™\ŠK™ÜËœš[X\žK™XÝ[™ÛTÚ\JBˆœY[™ÊL‹™
Kˆ™\XØ[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[œÜXÙYžJ™
Kˆ
HÂˆ™\]Y\ÝË™›Ü‘XXÚÈ™\HO‚ˆÛÛ[[Š™\XØ[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[œÜXÙYžJ‹™
JHÂˆ^
T“ÕS‘TURT‘Qˆ	Ü™\KÛÛH‹Ý[HHÛÙTÝ[KÛÛÜˆHÜËœš[X\žJBˆ^
™\KœÝ[[X\žKÝ[HHX]\šX[[YK\ÙÜ˜\K˜›ÙTÛX[ÛÛÜˆHÜË›Û”Ý\™˜XÙJBˆ›ÝÊÜš^›Û[\œ˜[™Ù[Y[H\œ˜[™Ù[Y[œÜXÙYžJ™
JHÂˆ›Þ
ˆ[ÙYšY\‚ˆ˜˜XÚÙÜ›Ý[™
ÜËœš[X\žK™XÝ[™ÛTÚ\JBˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK]ÛŠHÈÛ[œÝÙ\Š™\KšYYJHBˆœY[™ÊÜš^›Û[HM™™\XØ[H™
Kˆ
HÈ^
[ÝÈ‹Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[\™ÙKÛÛÜˆHÜË›Û”š[X\žJHBˆ›Þ
ˆ[ÙYšY\‚ˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\“ÝË™XÝ[™ÛTÚ\JBˆ˜›Ü™\ŠK™ÜË›Ý][™K™XÝ[™ÛTÚ\JBˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK]ÛŠHÈÛ[œÝÙ\Š™\KšY˜[ÙJHBˆœY[™ÊÜš^›Û[HM™™\XØ[H™
Kˆ
HÈ^
‘[žH‹Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[\™ÙKÛÛÜˆHÜË›Û”Ý\™˜XÙJHBˆBˆBˆBˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆØ]™T›Û\Ú\
ÛÛXÚÎˆ

HOˆ[š]
HÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ›Þ
ˆ[ÙYšY\‚ˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\“ÝË™XÝ[™ÛTÚ\JBˆ˜›Ü™\ŠK™ÜË›Ý][™K™XÝ[™ÛTÚ\JBˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK]Û‹ÛÛXÚÈHÛÛXÚÊBˆœY[™ÊÜš^›Û[H™™\XØ[H™
Kˆ
HÂˆ^
”Ø]™H‹Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[ÛX[ÛÛÜˆHÜËœš[X\žJBˆBŸB‚‚œš]˜]H˜[Y\›ÑY\Ý[›Y][HÛÛÜŠ‘ŒŒLLPJBœš]˜]H˜[Y\›ÑÝ[›Y][HÛÛÜŠ‘ŒLLNLÊBœš]˜]H˜[Y\›Ô[™[ÜHÛÛÜŠ‘ŒNLÍŠBœš]˜]H˜[Y\›Ð›Ü™\“Y][HÛÛÜŠ‘Œ‘ÑNJBœš]˜]H˜[Y\›ÐÞX™\ÞX[ˆHÛÛÜŠ‘ŒÎ‘Ž
Bœš]˜]H˜[Y\›Õš[Û]ÛÝÈHÛÛÜŠ‘ÌÊBœš]˜]H˜[Y\›ÒXÙU^HÛÛÜŠ‘‘ŒQQŽJB‚‹ÊŠˆYHÚ[ˆ[ˆ\ÜÚ\Ý[™\HÛÛZ[œÈH™]žXX›H˜Z[\™HX\šÙ\ˆ
ÕÕRH˜Z[YÜˆÙ\œ›Ü—H›È™\X
Kˆ
‹Âš[\›˜[[ˆ\Ô™]žXX›Q˜Z[\™SY\ÜØYÙJNˆY\ÜØYÙQ[]JNˆ›ÛÛX[ˆÂˆYˆ
Kœ›ÛHOH›ÛK•TÑT‹›˜[YJH™]\›ˆ˜[ÙBˆ™]\›ˆK˜ÛÛ[˜ÛÛZ[œÊ“ÕÕRH˜Z[YŠHˆK˜ÛÛ[˜ÛÛZ[œÊ–Ù\œ›Ü—H›È™\HŠHˆ
Kœ›Ý]T™X\ÛÛË˜ÛÛZ[œÊ“ÕÕRH˜Z[YŠHOHYJBŸB‚‹ÊŠ‚ˆ
ˆ\šÈY\›ÈŒÛ\ÜÈØ\™ˆ^Y\™YÝ[›Y][Ü˜YY[
ÌNLÍˆOˆÌLLNLÈÝ™\ˆÌŒLLPJKˆ
ˆ™\Ý˜Z[™YÌ‘ÑNHY][XÈ›Ü™\‹[™H™\XØ[ÌÎ‘ŽOˆÐÌÈYÙHÛÝË‚ˆ
‹Âœš]˜]H[ˆ[ÙYšY\‹˜Y\›ÑÛ\ÜÐØ\™
ˆÚ\NˆÚ\HHY\›Ô[™[Ú\KˆYÙSÛ”šYÚˆ›ÛÛX[ˆH˜[ÙKˆ˜Z[Yˆ›ÛÛX[ˆH˜[ÙKŠNˆ[ÙYšY\ˆH\Âˆ˜Û\
Ú\JBˆ™˜]ÕÚ]ØXÚHÂˆ˜[š[HYˆ
˜Z[Y
HÂˆœ\Ú™\XØ[Ü˜YY[
\ÝÙŠÛÛÜŠ‘ŒŒMŒŒŠKÛÛÜŠ‘ŒPŒLN
JJBˆH[ÙHÂˆœ\Ú™\XØ[Ü˜YY[
\ÝÙŠY\›Ô[™[ÜY\›ÑÝ[›Y][
JBˆBˆ˜[YÙQÛÝÈHYˆ
˜Z[Y
HÂˆœ\Ú™\XØ[Ü˜YY[
\ÝÙŠÛÛÜŠ‘‘ÌNJKY\›Õš[Û]ÛÝÊJBˆH[ÙHÂˆœ\Ú™\XØ[Ü˜YY[
\ÝÙŠY\›ÐÞX™\ÞX[‹Y\›Õš[Û]ÛÝÊJBˆBˆ˜[Ýš\ÈHË™Ô

Bˆ˜[›ÛÛUÈHM™Ô

Bˆ˜[›ÛÛHHYˆ
YÙSÛ”šYÚ
HÂˆœ\ÚšÜš^›Û[Ü˜YY[
ˆˆÈÛÛÜ‹•˜[œÜ\™[ˆYˆÈY\›Õš[Û]ÛÝË˜ÛÜJ[HHŒŠKˆYˆÈY\›ÐÞX™\ÞX[‹˜ÛÜJ[HHŒŒ™ŠKˆÝ\HÚ^™KÚYH›ÛÛUËˆ[™HÚ^™KÚYˆ
BˆH[ÙHÂˆœ\ÚšÜš^›Û[Ü˜YY[
ˆˆÈY\›ÐÞX™\ÞX[‹˜ÛÜJ[HHŒŠKˆŒÍYˆÈY\›Õš[Û]ÛÝË˜ÛÜJ[HHŒŠKˆYˆÈÛÛÜ‹•˜[œÜ\™[ˆÝ\H‹ˆ[™H›ÛÛUËˆ
BˆBˆ˜[Û™HHK™Ô

BˆÛ‘˜]Ð™Z[™Âˆ˜]Ô™XÝ
š[
Bˆ˜]Ô™XÝ
ˆœ\ÚH›ÛÛKˆÜYHÙ™œÙ]
Yˆ
YÙSÛ”šYÚ
HÚ^™KÚYH›ÛÛUÈ[ÙH‹ŠKˆÚ^™HHÚ^™J›ÛÛUËÚ^™KšZYÚ
Kˆ
BˆËÈÜXÙHYÚYÚ[™›ÝÛHÝ[›Y][ÚYÝÂˆ˜]Ô™XÝ
Y\›Ô[]KšXÙK˜ÛÜJ[HHŒMŠKÚ^™HHÚ^™JÚ^™KÚYÛ™JJBˆ˜]Ô™XÝ
Y\›ÑY\Ý[›Y][˜ÛÜJ[HHÍYŠKÜYHÙ™œÙ]
‹Ú^™KšZYÚHÛ™JKÚ^™HHÚ^™JÚ^™KÚYÛ™JJBˆËÈ™\XØ[ÞX™\ˆÞX[ˆOˆš[Û]ÛÝÈYÙHÝš\ˆ˜]Ô™XÝ
ˆœ\ÚHYÙQÛÝËˆÜYHÙ™œÙ]
Yˆ
YÙSÛ”šYÚ
HÚ^™KÚYHÝš\È[ÙH‹ŠKˆÚ^™HHÚ^™JÝš\ËÚ^™KšZYÚ
Kˆ
BˆBˆBˆ˜›Ü™\ŠK™Yˆ
˜Z[Y
HÛÛÜŠ‘‘ÌNJK˜ÛÜJ[HHYŠH[ÙHY\›Ð›Ü™\“Y][Ú\JB‚ÛÛ\ÜØX›Bœš]˜]H[ˆÚ][[Y]žTÝš\
ˆXÚ\Ú[ÛŽˆ›Ý]QXÚ\Ú[ÛËˆÝ™X[Z[™ÎˆÝ™X[Z[™Ô™\OËˆ›Ý]S[ÙNˆ›Ý]S[ÙKˆš]˜]S[ÙNˆ›ÛÛX[‹ˆØØ[[Ù[\œ›ÜŽˆÝš[™ÏËˆÝ™\›^PXÝ]™Nˆ›ÛÛX[‹ˆÛÛ\[š[Û“˜[YNˆÝš[™ËˆÛÙÙÛSÝ™\›^Nˆ


HOˆ[š]
OËˆ\ÙPY\›ÑÛ\ÜÎˆ›ÛÛX[‹ŠHÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[XÝ]™Q[™Ú[™HHÝ™X[Z[™ÏË™[™Ú[™HÎˆXÚ\Ú[ÛË›Ü™\Ë™š\œÝÜ“[

Bˆ˜[ÚYÛ˜[›Ý]HH›Ý]SÙŠXÝ]™Q[™Ú[™JBˆ˜[ÚYÛ˜[Ú[™HÚ[ˆÂˆØØ[[Ù[\œ›ÜˆOH[OˆÚYÛ˜[Ú[™‘USˆÝ™X[Z[™ÈOH[OˆYˆ
XÝ]™Q[™Ú[™HOH[™Ú[™RY“ÕÕRJHÚYÛ˜[Ú[™”‘SSÕH[ÙHÚYÛ˜[Ú[™“ÐÐSˆXÚ\Ú[ÛˆOH[Oˆ[ˆXÚ\Ú[Û‹›Ü™\‹š\Ñ[\J
HOˆÚYÛ˜[Ú[™ÐUUSÓ‚ˆXÝ]™Q[™Ú[™HOH[™Ú[™RY“ÕÕRHOˆÚYÛ˜[Ú[™”‘SSÕBˆ[ÙHOˆÚYÛ˜[Ú[™“ÐÐSˆBˆ˜[›Ý]TÝ[[X\žHHÚ[ˆÂˆÝ™X[Z[™ÈOH[Oˆ“U‘H0­È	ÜÝ™X[Z[™Ë™[™Ú[™OËœÚÜÎˆ›Ý]S[ÙK›˜[YK›ÝÙ\˜Ø\ÙJ
_H‚ˆXÚ\Ú[ÛˆOH[OˆÂˆ˜[XYHXÚ\Ú[Û‹›Ü™\‹™š\œÝÜ“[

OËœÚÜÎˆ““Ó‘H‚ˆ‰XY0­È	ÙXÚ\Ú[Û‹œ™X\ÛÛŸH‚ˆBˆ[ÙHOˆ”›Ý]Nˆ]ØZ][™È\›ˆ
	Ü›Ý]S[ÙK›˜[YK›ÝÙ\˜Ø\ÙJ
_JH‚ˆBˆ˜[Ý]\Ð˜YÙHHÚ[ˆÂˆØØ[[Ù[\œ›ÜˆOH[Oˆ‘US‚ˆÝ™X[Z[™ÈOH[Oˆ”Õ‘PSH‚ˆš]˜]S[ÙHOˆ”’UUH‚ˆXÚ\Ú[ÛˆOH[	‰ˆXÚ\Ú[Û‹›Ü™\‹š\Ó›Ý[\J
HOˆ”‘PQH‚ˆ[ÙHOˆ’QH‚ˆBˆ›ÝÊˆ[ÙYšY\‚ˆ™š[X^ÚY

BˆœY[™ÊÝ\HL‹™[™HL‹™ÜH™
Bˆ[ŠˆYˆ
\ÙPY\›ÑÛ\ÜÊHÂˆ[ÙYšY\‹˜Y\›ÑÛ\ÜÐØ\™
Ú\HHY\›Õ[TÚ\KYÙSÛ”šYÚH˜[ÙK˜Z[YHØØ[[Ù[\œ›ÜˆOH[
BˆH[ÙHÂˆ[ÙYšY\‚ˆ˜Û\
™XÝ[™ÛTÚ\JBˆ˜˜XÚÙÜ›Ý[™
ÜËœÝ\™˜XÙPÛÛZ[™\“ÝÊBˆ˜›Ü™\ŠK™ÜË›Ý][™U˜\šX[™XÝ[™ÛTÚ\JBˆKˆ
BˆœY[™ÊÜš^›Û[HL‹™™\XØ[HË™
Kˆ™\XØ[[YÛ›Y[H[YÛ›Y[Ù[\•™\XØ[Kˆ
HÂˆY
ÚYÛ˜[HÚYÛ˜[Ú[™›Ý]HHÚYÛ˜[›Ý]K\ÞHHÝ™X[Z[™ÈOH[Ú^™HH™
BˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆ^
ˆ^H›Ý]TÝ[[X\žKˆÝ[HHÛÙTÝ[KˆÛÛÜˆHYˆ
\ÙPY\›ÑÛ\ÜÊHY\›ÒXÙU^[ÙHÜË›Û”Ý\™˜XÙKˆX^[™\ÈHKˆÝ™\™›ÝÈH^Ý™\™›ÝË‘[\Ú\Ëˆ[ÙYšY\ˆH[ÙYšY\‹ÙZYÚ
YŠKˆ
BˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆ^
ˆ^HÝ]\Ð˜YÙKˆÝ[HHÛÙTÝ[K˜ÛÜJ›ÛÙZYÚH›ÛÙZYÚ›Û
KˆÛÛÜˆHYˆ
ØØ[[Ù[\œ›ÜˆOH[
HÜË™\œ›Üˆ[ÙHY\›ÐÞX™\ÞX[‹ˆ
BˆYˆ
Û•ÙÙÛSÝ™\›^HOH[
HÂˆÜXÙ\Š[ÙYšY\‹ÚY
™
JBˆXÝ[Û•YÐÚ\
ˆX™[HYˆ
Ý™\›^PXÝ]™JH‰ÛÛ\[š[Û“˜[YHÓˆˆ[ÙHÛÛ\[š[Û“˜[YKˆXØÙ[HYˆ
Ý™\›^PXÝ]™JHY\›ÐÞX™\ÞX[ˆ[ÙHÜË›Û”Ý\™˜XÙU˜\šX[ˆÛÛXÚÈHÛ•ÙÙÛSÝ™\›^Kˆ
BˆBˆBŸB‚ÛÛ\ÜØX›Bœš]˜]H[ˆXÝ[Û•YÐÚ\
X™[ˆÝš[™ËXØÙ[ˆÛÛÜˆHX]\šX[[YK˜ÛÛÜ”ØÚ[YKœš[X\žKÛÛXÚÎˆ

HOˆ[š]
HÂˆ˜[ÜÈHX]\šX[[YK˜ÛÛÜ”ØÚ[YBˆ˜[\ÙPY\›ÑÛ\ÜÈH\ÐY\›Ê
HØØ[^[™YÛÛÜœË˜Ý\œ™[™\šÂˆ›Þ
ˆ[ÙYšY\‚ˆ˜Û\
Y\›Õ[TÚ\JBˆ˜˜XÚÙÜ›Ý[™
Yˆ
\ÙPY\›ÑÛ\ÜÊHY\›ÑÝ[›Y][[ÙHÜËœÝ\™˜XÙPÛÛZ[™\“ÝÊBˆ˜›Ü™\ŠK™Yˆ
\ÙPY\›ÑÛ\ÜÊHY\›Ð›Ü™\“Y][[ÙHÜË›Ý][™KY\›Õ[TÚ\JBˆ˜ÛXÚØX›J›ÛHHÙ[T›ÛK]Û‹ÛÛXÚÈHÛÛXÚÊBˆœY[™ÊÜš^›Û[H™™\XØ[H™
Kˆ
HÂˆ^
X™[Ý[HHX]\šX[[YK\ÙÜ˜\K›X™[ÛX[ÛÛÜˆHXØÙ[X^[™\ÈHJBˆBŸB