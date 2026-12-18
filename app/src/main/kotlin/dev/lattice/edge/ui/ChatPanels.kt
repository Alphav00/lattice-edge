package dev.lattice.edge.ui

import androidx.compose.ui.graphics.Color
import dev.lattice.edge.ui.components.ControlIconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.data.SessionSummary
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.ui.components.FallbackControls
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.SignalKind
import java.text.DateFormat
import java.util.Date
import dev.lattice.edge.ui.theme.InstrumentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap

enum class ChatOverlay { NONE, SESSIONS, DECK }

data class FallbackUi(val enabled: Boolean = true, val pin: EngineId? = null, val waitSeconds: Int = 20)

/** Sessions for the switcher plus the app-wide fallback defaults a chat inherits. */
data class ChatSessionsUi(
    val current: SessionEntity? = null,
    val list: List<SessionSummary> = emptyList(),
    val defaults: FallbackUi = FallbackUi(),
) {
    /** This chat's override, or null when it follows the app default. */
    val override: FallbackUi?
        get() = current?.takeIf { it.fallbackEnabled != null }?.let {
            FallbackUi(
                it.fallbackEnabled ?: defaults.enabled,
                it.pin?.takeIf { p -> p != "AUTO" }?.let { p -> runCatching { EngineId.valueOf(p) }.getOrNull() },
                it.waitSeconds ?: defaults.waitSeconds,
            )
        }

    fun effective(): FallbackUi = override ?: defaults
}

class ChatSessionActions(
    val onNew: () -> Unit = {},
    val onSwitch: (Long) -> Unit = {},
    val onRename: (Long, String) -> Unit = { _, _ -> },
    val onClear: (Long) -> Unit = {},
    val onDelete: (Long) -> Unit = {},
    /** null = follow the app default again. */
    val onFallback: (Long, FallbackUi?) -> Unit = { _, _ -> },
)

/**
 * Top line of Chat (one row): the chat's name with a chevron opens the switcher, [status] is one line under
 * the name while a reply runs or a model fails, [trailing] holds Private, and the square key starts a new chat.
 * Decide lives in the chat settings sheet (UI-59), so the name keeps the row.
 */
@Composable
internal fun SessionBar(
    title: String,
    open: Boolean,
    onOpen: () -> Unit,
    onNew: () -> Unit,
    /** Opens this chat's settings sheet; null hides the button (the mode row's tune key carries it). */
    onSettings: (() -> Unit)? = null,
    /** The context window an on-device turn will really use, in tokens; null shows nothing (UI.3). */
    contextWindow: Int? = null,
    /** One line under the title (UI-60); null when idle. */
    status: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = InstrumentSpacing.sm, end = InstrumentSpacing.lg, top = InstrumentSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
    ) {
        Row(
            Modifier.weight(1f).clip(RectangleShape).clickable(role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = "Chats. Current: $title" }
                .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f, fill = false)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(InstrumentSpacing.xs))
                    ChevronGlyph(cs.primary, up = open)
                }
                // UI-103 / PH-18: the live line's height is always reserved, so the list never jumps when a reply starts.
                if (status != null) status() else Text("", style = MaterialTheme.typography.labelMedium, modifier = Modifier.clearAndSetSemantics { })
            }
        }
        // The window the next on-device turn will really use (UI.3), next to the title.
        if (contextWindow != null) {
            Text(
                text = "ctx ${contextWindow / 1000}k",
                style = CodeStyle,
                color = cs.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = "Context window $contextWindow tokens" },
            )
        }
        if (onSettings != null) ChatSettingsKey(onSettings)
        trailing()
        ControlIconButton("New chat", onNew) { ink -> PlusGlyph(ink) }
    }
}

/** Small chevron after the chat name: down opens the chat list, up closes it. */
@Composable
private fun ChevronGlyph(ink: Color, up: Boolean) {
    Canvas(Modifier.size(InstrumentSize.iconSm)) {
        val w = size.width
        val stroke = w * 0.12f
        val (yEdge, yTip) = if (up) w * 0.65f to w * 0.35f else w * 0.35f to w * 0.65f
        drawLine(ink, Offset(w * 0.2f, yEdge), Offset(w / 2, yTip), stroke, StrokeCap.Round)
        drawLine(ink, Offset(w / 2, yTip), Offset(w * 0.8f, yEdge), stroke, StrokeCap.Round)
    }
}

/** "+" drawn as two rounded strokes so it sits on the same optical centre as the other glyphs. */
@Composable
private fun PlusGlyph(ink: Color) {
    Canvas(Modifier.size(InstrumentSize.iconMd)) {
        val w = size.width
        val stroke = w * 0.1f
        drawLine(ink, Offset(w * 0.15f, w / 2), Offset(w * 0.85f, w / 2), stroke, StrokeCap.Round)
        drawLine(ink, Offset(w / 2, w * 0.15f), Offset(w / 2, w * 0.85f), stroke, StrokeCap.Round)
    }
}

/**
 * Tune key (three sliders) that opens the chat's settings sheet ([ChatDeckPanel]): the shared
 * icon control, so it matches New chat and the mode row. It sits at the end of the mode row.
 */
@Composable
internal fun ChatSettingsKey(onClick: () -> Unit) {
    ControlIconButton("Chat settings", onClick) { ink ->
        Canvas(Modifier.size(InstrumentSize.iconMd)) {
            val w = size.width
            val stroke = w * 0.09f
            val knob = w * 0.12f
            listOf(0.2f to 0.32f, 0.5f to 0.68f, 0.8f to 0.45f).forEach { (y, x) ->
                drawLine(ink, Offset(0f, w * y), Offset(w, w * y), stroke, StrokeCap.Round)
                drawCircle(ink, knob, Offset(w * x, w * y))
            }
        }
    }
}

@Composable
internal fun SessionsPanel(ui: ChatSessionsUi, a: ChatSessionActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var renaming by remember { mutableStateOf<SessionSummary?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, SessionSummary>?>(null) }
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = InstrumentSpacing.lg, end = InstrumentSpacing.lg, top = InstrumentSpacing.lg, bottom = InstrumentSpacing.md),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
    ) {
        if (ui.list.isEmpty()) {
            item {
                Panel {
                    Text("No chats yet", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text("Your first message starts one.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(ui.list, key = { it.id }) { s ->
            SessionRow(
                s, current = s.id == ui.current?.id,
                onOpen = { a.onSwitch(s.id); onClose() },
                onRename = { renaming = s },
                onClear = { confirm = "clear" to s },
                onDelete = { confirm = "delete" to s },
            )
        }
    }
    renaming?.let { s ->
        var text by remember(s.id) { mutableStateOf(s.title) }
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = { renaming = null },
            title = { Text("Rename chat") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { a.onRename(s.id, text); renaming = null }, enabled = text.isNotBlank()) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    confirm?.let { (what, s) ->
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = { confirm = null },
            title = { Text(if (what == "delete") "Delete \"${s.title}\"?" else "Clear \"${s.title}\"?") },
            text = {
                Text(
                    if (what == "delete") "The chat and its ${s.messageCount} messages are removed from this phone. This can't be undone."
                    else "Its ${s.messageCount} messages are removed. The chat stays in the list. This can't be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = { if (what == "delete") a.onDelete(s.id) else a.onClear(s.id); confirm = null }) {
                    Text(if (what == "delete") "Delete" else "Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SessionRow(s: SessionSummary, current: Boolean, onOpen: () -> Unit, onRename: () -> Unit, onClear: () -> Unit, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val shape = RectangleShape
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (current) cs.primaryContainer else panelColor())
            .border(InstrumentSize.hairline, if (current) cs.primary.copy(alpha = 0.6f) else cs.outlineVariant.copy(alpha = 0.7f), shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = InstrumentSpacing.lgPlus, end = InstrumentSpacing.xs, top = InstrumentSpacing.md, bottom = InstrumentSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.title, style = MaterialTheme.typography.titleSmall, color = if (current) cs.onPrimaryContainer else cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${s.messageCount} messages, " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.updatedAt)),
                style = MaterialTheme.typography.bodySmall, color = if (current) cs.onPrimaryContainer else cs.onSurfaceVariant,
            )
        }
        Box {
            Box(
                Modifier.size(InstrumentSpacing.minTouchTarget).clip(RectangleShape).clickable(role = Role.Button) { menu = true }
                    .semantics { contentDescription = "More for ${s.title}" },
                contentAlignment = Alignment.Center,
            ) { Text("•••", style = MaterialTheme.typography.labelLarge, color = if (current) cs.onPrimaryContainer else cs.onSurfaceVariant) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; onRename() })
                DropdownMenuItem({ Text("Clear messages") }, { menu = false; onClear() })
                DropdownMenuItem({ Text("Delete chat", color = cs.error) }, { menu = false; onDelete() })
            }
        }
    }
}

/**
 * The chat's settings sheet: everything that is not the route mode, the privacy toggle or the model
 * picker. One card per topic, so the sheet reads as a short list instead of a row of loose controls.
 */
@Composable
internal fun ChatDeckPanel(
    ui: ChatSessionsUi,
    a: ChatSessionActions,
    gen: ChatGenUi?,
    onEditSampling: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Per-chat switches shown beside the sheet's title (Decide, companion); UI-59. */
    topActions: @Composable RowScope.() -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val id = ui.current?.id
    val o = ui.override
    val thinkingOff = gen?.thinkingOff() == true
    // UI-65: Done sits outside the scroll, so it stays whole however long the cards get.
    Column(modifier.fillMaxWidth()) {
    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            Text("Chat settings", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
            topActions()
        }
        if (gen != null) {
            Panel {
                Text("Context size", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Spacer(Modifier.height(InstrumentSpacing.md))
                Text(
                    "How much of the chat an on-device reply can see. The model's own limit still applies; a smaller size you set here is used as it is.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(InstrumentSpacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    PillButton("Default", { gen.onContextSize(null) }, filled = gen.contextSize() == null)
                    PillButton("4k", { gen.onContextSize(4096) }, filled = gen.contextSize() == 4096)
                    PillButton("8k", { gen.onContextSize(8192) }, filled = gen.contextSize() == 8192)
                    PillButton("16k", { gen.onContextSize(16384) }, filled = gen.contextSize() == 16384)
                    PillButton("32k", { gen.onContextSize(32768) }, filled = gen.contextSize() == 32768)
                }
            }
        }
        Panel(accent = SignalKind.REMOTE) {
            Text("Fallback for this chat", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
            Spacer(Modifier.height(InstrumentSpacing.md))
            ToggleRow(
                "Use the app default",
                if (o == null) "Set in Settings. Change it there for every chat." else "This chat has its own rule.",
                o == null,
                { useDefault -> if (id != null) a.onFallback(id, if (useDefault) null else ui.defaults) },
            )
            if (o != null && id != null) {
                Spacer(Modifier.height(InstrumentSpacing.lg))
                FallbackControls(
                    o.enabled, o.pin, o.waitSeconds,
                    onEnabled = { a.onFallback(id, o.copy(enabled = it)) },
                    onPin = { a.onFallback(id, o.copy(pin = it)) },
                    onWait = { a.onFallback(id, o.copy(waitSeconds = it)) },
                )
            }
            if (id == null) {
                Text("Send a message first; the rule applies to a chat.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        if (gen != null) {
            Panel {
                Text("Reply", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Spacer(Modifier.height(InstrumentSpacing.md))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton(if (thinkingOff) "Think off" else "Think", {
                        gen.onSave(gen.thinkingToggled())
                    }, filled = thinkingOff)
                    Spacer(Modifier.width(InstrumentSpacing.sm))
                    PillButton(samplingLabel(gen.chat != null), onEditSampling, filled = gen.chat != null)
                }
                Spacer(Modifier.height(InstrumentSpacing.sm))
                Text(
                    "Thinking and sampling apply to this chat only; the app defaults are in Settings.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
        }
    }
    PillButton("Done", onClose, Modifier.padding(start = InstrumentSpacing.lg, end = InstrumentSpacing.lg, bottom = InstrumentSpacing.lg), filled = true)
    }
}
