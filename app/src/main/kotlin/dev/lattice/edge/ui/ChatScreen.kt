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
import kotlinx.coroutines.launch
import java.util.UUID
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
import dev.lattice.edge.chat.StreamingReply
import dev.lattice.edge.chat.ToolCallRecord
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.ui.theme.CodeStyle
import kotlinx.serialization.json.Json
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.engine.OwuiModel
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.chat.switchReasonOf
import dev.lattice.edge.ui.components.CopiedToast
import dev.lattice.edge.ui.components.CopyButton
import dev.lattice.edge.ui.components.EngineSigil
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.RouteBadge
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.LocalExtendedColors
import dev.lattice.edge.ui.theme.bevel
import dev.lattice.edge.ui.theme.halo
import dev.lattice.edge.ui.theme.pressFeedback
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    graph: AppGraph,
    prefillInput: String? = null,
    onConsumedPrefill: () -> Unit = {},
    onSaveToLibrary: (title: String, body: String, tags: String) -> Unit = { _, _, _ -> },
) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val messages by graph.chat.messages.collectAsStateWithLifecycle(initialValue = emptyList())
    val streaming by graph.chat.streaming.collectAsStateWithLifecycle()
    val queuedConfirmations by graph.broker.queuedRequests.collectAsStateWithLifecycle()
    val sessions by graph.chat.sessionList.collectAsStateWithLifecycle(initialValue = emptyList())
    val current by graph.chat.currentSession.collectAsStateWithLifecycle(initialValue = null)
    var models by remember { mutableStateOf<List<OwuiModel>>(emptyList()) }
    val scope = rememberCoroutineScope()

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
        // App scope: the reply keeps streaming if the user switches tabs.
        onSend = { text -> graph.appScope.launch { graph.chat.send(text) } },
        queuedConfirmations = queuedConfirmations,
        onAnswerConfirmation = { id, allow -> graph.broker.answer(id, allow) },
        prefillInput = prefillInput,
        onConsumedPrefill = onConsumedPrefill,
        onSaveToLibrary = { title, body, tags ->
            val now = System.currentTimeMillis()
            scope.launch(Dispatchers.IO) {
                graph.imeDb.dao().upsertPrompt(
                    SavedPromptEntity(
                        id = UUID.randomUUID().toString(),
                        title = title,
                        body = body,
                        tags = tags,
                        allowCloud = false,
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
    )
}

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
    queuedConfirmations: List<ConfirmationBroker.Request> = emptyList(),
    onAnswerConfirmation: (Long, Boolean) -> Unit = { _, _ -> },
    sessions: ChatSessionsUi = ChatSessionsUi(),
    sessionActions: ChatSessionActions = ChatSessionActions(),
    initialInput: String = "",
    initialOverlay: ChatOverlay = ChatOverlay.NONE,
    initialCopied: Boolean = false,
    prefillInput: String? = null,
    onConsumedPrefill: () -> Unit = {},
    onSaveToLibrary: (title: String, body: String, tags: String) -> Unit = { _, _, _ -> },
) {
    val scope/ready