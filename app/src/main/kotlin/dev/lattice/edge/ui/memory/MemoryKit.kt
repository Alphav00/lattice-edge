package dev.lattice.edge.ui.memory

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lattice.edge.data.memory.MemoryCheck
import dev.lattice.edge.data.memory.MemoryCheckResult
import dev.lattice.edge.data.memory.MemoryCheckState
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.theme.CodeStyle

// Memory Store building blocks (issue #124 item 4). Colours come from MaterialTheme roles only;
// every status is a shape plus a word, never colour alone. Minimum text is 12sp, minimum target 48dp.

/** Chat, notification replies and Val read memories (Settings > "Use memories in chat"); the keyboard does not yet. */
const val MemoryKeptCopy = "Stored on this phone. With \"Use memories in chat\" on, chats use them. Ones tagged local-only are not sent to Open WebUI."

/** Above this font scale, meta rows put their status on its own line (re-review N3). */
const val MemoryWrapFontScale = 1.3f

@Composable
fun memoryLargeText(): Boolean = LocalDensity.current.fontScale > MemoryWrapFontScale

/** Status of a check node or a record: decides both the shape and the word. */
enum class MemoryMark { PASSED, FAILED, NOT_RUN, PENDING, WARNING }

@Composable
fun MemoryMark.color(): Color {
    val cs = MaterialTheme.colorScheme
    return when (this) {
        MemoryMark.PASSED -> cs.secondary
        MemoryMark.FAILED -> cs.error
        MemoryMark.WARNING -> cs.tertiary
        MemoryMark.NOT_RUN, MemoryMark.PENDING -> cs.outline
    }
}

fun MemoryCheckState.mark(): MemoryMark = when (this) {
    MemoryCheckState.PASSED -> MemoryMark.PASSED
    MemoryCheckState.FAILED -> MemoryMark.FAILED
    MemoryCheckState.NOT_RUN -> MemoryMark.NOT_RUN
}

/**
 * The shape for a status: passed = filled circle, failed = filled square, warning = filled
 * diamond, not run = ring, pending = ring with a centre dot.
 */
@Composable
fun MemoryMarkShape(mark: MemoryMark, size: Dp = 14.dp, tint: Color = mark.color()) {
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2
        when (mark) {
            MemoryMark.PASSED -> drawCircle(tint, r)
            MemoryMark.FAILED -> drawRect(tint, topLeft = Offset(r * 0.12f, r * 0.12f), size = Size(this.size.width - r * 0.24f, this.size.height - r * 0.24f))
            MemoryMark.WARNING -> drawPath(
                Path().apply {
                    moveTo(center.x, 0f); lineTo(this@Canvas.size.width, center.y)
                    lineTo(center.x, this@Canvas.size.height); lineTo(0f, center.y); close()
                },
                tint,
            )
            MemoryMark.NOT_RUN -> drawCircle(tint, r * 0.8f, style = Stroke(width = r * 0.32f))
            MemoryMark.PENDING -> {
                drawCircle(tint, r * 0.8f, style = Stroke(width = r * 0.32f))
                drawCircle(tint, r * 0.28f)
            }
        }
    }
}

/** A status pill: shape plus word. Static: no live region (re-review N7). */
@Composable
fun MemoryStatusPill(mark: MemoryMark, word: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .semantics(mergeDescendants = true) {}
            .background(cs.surfaceContainerHigh, RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MemoryMarkShape(mark, 10.dp)
        Spacer(Modifier.width(6.dp))
        Text(word, style = MaterialTheme.typography.labelMedium, color = cs.onSurface)
    }
}

/** Plain names lead; G-codes are secondary (re-review F7). */
data class MemoryCheckLabel(val name: String, val code: String)

val MemoryCheckLabels: List<MemoryCheckLabel> = listOf(
    MemoryCheckLabel("Valid shape", "G1"),
    MemoryCheckLabel("No placeholders", "G2"),
    MemoryCheckLabel("Not a repeat", "G3"),
    MemoryCheckLabel("Read back", "G4"),
    MemoryCheckLabel("Saved", "G5"),
)

fun MemoryCheck.label(): MemoryCheckLabel = MemoryCheckLabels[ordinal]

fun MemoryMark.word(): String = when (this) {
    MemoryMark.PASSED -> "Passed"
    MemoryMark.FAILED -> "Failed"
    MemoryMark.NOT_RUN -> "Not run"
    MemoryMark.PENDING -> "On save"
    MemoryMark.WARNING -> "Check"
}

/**
 * The five-check rail, the Memory Store's signature (re-review N1): 14dp nodes on a 3dp line.
 * Each connector takes the colour of the node before it (N8); an idle line uses `outline`.
 */
@Composable
fun MemoryCheckRail(marks: List<MemoryMark>, modifier: Modifier = Modifier, node: Dp = 14.dp, showWords: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val colors = marks.map { it.color() }
    val idle = cs.outline
    val description = marks.mapIndexed { i, m -> "${MemoryCheckLabels[i].name} ${m.word()}" }.joinToString(", ")
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = description }) {
        Box(Modifier.fillMaxWidth().height(node), contentAlignment = Alignment.CenterStart) {
            Canvas(Modifier.fillMaxWidth().height(node)) {
                val n = marks.size
                if (n < 2) return@Canvas
                val nodePx = node.toPx()
                val step = (size.width - nodePx) / (n - 1)
                for (i in 0 until n - 1) {
                    val before = marks[i]
                    val c = if (before == MemoryMark.NOT_RUN || before == MemoryMark.PENDING) idle else colors[i]
                    drawLine(
                        c,
                        Offset(nodePx / 2 + step * i, center.y),
                        Offset(nodePx / 2 + step * (i + 1), center.y),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                marks.forEach { m ->
                    Box(Modifier.size(node).background(panelColor()), contentAlignment = Alignment.Center) {
                        MemoryMarkShape(m, node)
                    }
                }
            }
        }
        if (showWords) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MemoryCheckLabels.take(marks.size).forEach { l ->
                    Text(l.code, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                }
            }
            // F-12: the codes get a visible legend, so G1-G5 can be read without opening a record.
            Text(
                MemoryCheckLabels.take(marks.size).joinToString(" · ") { "${it.code} ${it.name}" },
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Marks for the five checks: the three live results, then G4 and G5 as "On save" (or passed once saved). */
fun memoryRailMarks(live: List<MemoryCheckResult>?, saved: Boolean = false): List<MemoryMark> {
    val first = live?.map { it.state.mark() } ?: List(3) { MemoryMark.PENDING }
    val tail = if (saved) List(2) { MemoryMark.PASSED } else List(2) { MemoryMark.PENDING }
    return first + tail
}

/** Screen top bar: back chevron (48dp), title, and optional actions. Pads for the status bar. */
@Composable
fun MemoryTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(cs.surface).statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MemoryIconButton("Back", onBack) {
            val ink = cs.onSurface
            Canvas(Modifier.size(18.dp)) {
                val w = size.width
                val st = 2.dp.toPx()
                drawLine(ink, Offset(w * 0.62f, w * 0.18f), Offset(w * 0.3f, w * 0.5f), st, StrokeCap.Round)
                drawLine(ink, Offset(w * 0.3f, w * 0.5f), Offset(w * 0.62f, w * 0.82f), st, StrokeCap.Round)
            }
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = cs.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
        )
        actions()
    }
}

/** A 48dp square tap target with an accessible label. */
@Composable
fun MemoryIconButton(label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Three-dot overflow glyph, drawn so it needs no icon library. */
@Composable
fun MemoryOverflowGlyph() {
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(18.dp)) {
        val r = size.width * 0.1f
        for (i in 0..2) drawCircle(ink, r, Offset(center.x, size.height * (0.18f + 0.32f * i)))
    }
}

/** Kit pill button lifted to the 48dp minimum target. Tonal unless [filled]. */
@Composable
fun MemoryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true) {
    PillButton(text, onClick, modifier.heightIn(min = 48.dp), filled = filled, enabled = enabled)
}

/** The red danger action: only for what cannot be undone (purge). */
@Composable
fun MemoryDangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RectangleShape,
        colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

/**
 * Label and value. Side by side normally; the value drops under the label when it is long or the
 * font scale is large, so nothing runs off the edge at 200% (re-review N3).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemoryMetaRow(label: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val valueStyle = if (mono) CodeStyle else MaterialTheme.typography.bodyMedium
    if (memoryLargeText()) {
        Column(modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {}) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Text(value, style = valueStyle, color = cs.onSurface)
        }
    } else {
        FlowRow(
            modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.widthIn(min = 96.dp))
            Text(value, style = valueStyle, color = cs.onSurface)
        }
    }
}

/**
 * Line-numbered, read-only JSON well. Scrolls sideways instead of overflowing (re-review N3).
 * TalkBack reads a summary, not every line.
 */
@Composable
fun MemoryValueWell(text: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val lines = text.lines()
    Row(
        modifier
            .fillMaxWidth()
            .background(wellColor())
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .semantics(mergeDescendants = true) {
                contentDescription = "Value, ${lines.size} ${if (lines.size == 1) "line" else "lines"}: $text"
            }
            .padding(vertical = 10.dp),
    ) {
        Text(
            (1..lines.size).joinToString("\n"),
            style = CodeStyle,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp),
        )
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 12.dp)) {
            Text(text, style = CodeStyle, color = cs.onSurface, softWrap = false)
        }
    }
}

/** Section label inside a memory screen: sentence case sans, never caps. */
@Composable
fun MemorySectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 18.dp, bottom = 8.dp).semantics { heading() },
    )
}

/** Parses an RFC 3339 time from a record; falls back to the epoch so a bad row still renders. */
fun parseIso(value: String): java.time.Instant =
    runCatching { java.time.OffsetDateTime.parse(value).toInstant() }.getOrDefault(java.time.Instant.EPOCH)

private val MemoryDateFormat: java.time.format.DateTimeFormatter =
    java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

/** Local date and time, such as "9 Dec 2026, 14:05". */
fun memoryDateTime(at: java.time.Instant): String =
    MemoryDateFormat.format(at.atZone(java.time.ZoneId.systemDefault()))

/** Expiring within this window counts as an exception worth a status (re-review N1). */
private val MemoryExpiringSoon: java.time.Duration = java.time.Duration.ofDays(1)

/** True when [at] is at most a day after [now]: the one "expiring soon" cut-off for the list and the record. */
internal fun isExpiringSoon(at: java.time.Instant, now: java.time.Instant): Boolean =
    java.time.Duration.between(now, at) <= MemoryExpiringSoon

/** "just now", "5 min ago", "in 3 h", "Yesterday", or a date. */
fun relativeTime(at: java.time.Instant, now: java.time.Instant): String {
    val d = java.time.Duration.between(at, now)
    val future = d.isNegative
    val abs = d.abs()
    return when {
        abs.toMinutes() < 1 -> if (future) "in under a minute" else "just now"
        abs.toHours() < 1 -> if (future) "in ${abs.toMinutes()} min" else "${abs.toMinutes()} min ago"
        abs.toDays() < 1 -> if (future) "in ${abs.toHours()} h" else "${abs.toHours()} h ago"
        !future && abs.toDays() < 2 -> "Yesterday"
        else -> if (future) "on ${memoryDateTime(at)}" else memoryDateTime(at)
    }
}
