package dev.lattice.edge.ui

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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.lattice.edge.ui.theme.pressFeedback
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

/** Compact MD3 app bar for Chat: 64dp tall, titleMedium title, labelMedium subtitle, 48dp icon buttons. */
@Composable
internal fun ChatAppBar(
    title: String,
    subtitle: String,
    statusColor: Color,
    open: Boolean,
    onOpen: () -> Unit,
    onNew: () -> Unit,
    onSettings: (() -> Unit)? = null,
    contextWindow: Int? = null,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(RectangleShape)
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = "Chats. Current: $title" }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(statusColor))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = subtitle + (contextWindow?.let { " · ctx ${it / 1000}k" } ?: ""),
                        style = CodeStyle,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics {
                            if (contextWindow != null) contentDescription = "Context window $contextWindow tokens"
                        },
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(if (open) "Close" else "Chats", style = MaterialTheme.typography.labelLarge, color = cs.primary)
        }
        if (onSettings != null) {
            AppBarIconButton("Chat settings", onSettings) { GearGlyph(cs.onSurface) }
        }
        AppBarIconButton("New chat", onNew) { PlusGlyph(cs.onSurface) }
    }
}

@Composable
private fun AppBarIconButton(description: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.size(48.dp).clickable(interaction, null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).pressFeedback(interaction), contentAlignment = Alignment.Center) { icon() }
    }
}

@Composable
private fun GearGlyph(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = size.minDimension * 0.28f
        val stroke = size.minDimension * 0.09f
        drawCircle(color, radius = r, center = c, style = Stroke(width = stroke))
        drawCircle(color, radius = r * 0.32f, center = c)
        for (i in 0 until 8) {
            val a = Math.toRadians((i * 45).toDouble())
            val dx = kotlin.math.cos(a).toFloat()
            val dy = kotlin.math.sin(a).toFloat()
            drawLine(
                color,
                Offset(c.x + dx * r * 1.15f, c.y + dy * r * 1.15f),
                Offset(c.x + dx * r * 1.75f, c.y + dy * r * 1.75f),
                stroke,
                StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun PlusGlyph(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val s = size.minDimension * 0.09f
        drawLine(color, Offset(size.width / 2f, size.height * 0.18f), Offset(size.width / 2f, size.height * 0.82f), s, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, size.height / 2f), Offset(size.width * 0.82f, size.height / 2f), s, StrokeCap.Round)
    }
}

@Composable
internal fun SessionsPanel(ui: ChatSessionsUi, a: ChatSessionActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var renaming by remember { mutableStateOf<SessionSummary?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, SessionSummary>?>(null) }
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
            .border(1.dp, if (current) cs.primary.copy(alpha = 0.6f) else cs.outlineVariant.copy(alpha = 0.7f), shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 18.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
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
    /** The Decide preset for this chat; it left the header row to keep the header short (UI.4). */
    decideOn: Boolean = false,
    onDecide: ((Boolean) -> Unit)? = null,
    overlayActive: Boolean = false,
    companionName: String = "",
    onToggleOverlay: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val id = ui.current?.id
    val o = ui.override
    val thinkingOff = gen?.thinkingOff() == true
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (gen != null) {
            Panel {
                Text("Context size", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Spacer(Modifier.height(10.dp))
                Text(
                    "The window an on-device turn may use. The engine's own window is the limit; a smaller one is honoured.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            Spacer(Modifier.height(10.dp))
            ToggleRow(
                "Use the app default",
                if (o == null) "Set in Settings. Change it there for every chat." else "This chat has its own rule.",
                o == null,
                { useDefault -> if (id != null) a.onFallback(id, if (useDefault) null else ui.defaults) },
            )
            if (o != null && id != null) {
                Spacer(Modifier.height(14.dp))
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
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton(if (thinkingOff) "Think off" else "Think", {
                        gen.onSave(gen.thinkingToggled())
                    }, filled = thinkingOff)
                    Spacer(Modifier.width(8.dp))
                    PillButton(samplingLabel(gen.chat != null), onEditSampling, filled = gen.chat != null)
                    if (onDecide != null) {
                        Spacer(Modifier.width(8.dp))
                        PillButton(if (decideOn) "Decide on" else "Decide", { onDecide(!decideOn) }, filled = decideOn)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Thinking and sampling apply to this chat only; the app defaults are in Settings.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
        }
        if (onToggleOverlay != null) {
            Panel {
                ToggleRow(
                    "$companionName overlay",
                    "Show $companionName on top of other apps.",
                    overlayActive,
                    { onToggleOverlay() },
                )
            }
        }
        PillButton("Done", onClose, filled = true)
    }
}
