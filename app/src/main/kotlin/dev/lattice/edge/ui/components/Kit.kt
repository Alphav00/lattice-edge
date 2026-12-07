package dev.lattice.edge.ui.components

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.ui.theme.ChipShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.LocalExtendedColors
import dev.lattice.edge.ui.theme.bevel
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.halo
import dev.lattice.edge.ui.theme.pressFeedback

// Shared building blocks for the Obsidian / Plaza screens. Colors come only from the theme tokens.

/**
 * True when the user turned animations off (Settings > Accessibility > Remove animations sets the
 * animator duration scale to 0) or when rendering in a preview / screenshot test.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    if (LocalInspectionMode.current) return true
    val ctx = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}

/** Raised card body: container in Obsidian, the white pill base in Plaza. */
@Composable
fun panelColor(): Color = if (LocalExtendedColors.current.dark) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLowest

/** Recessed well inside a card (fields, segment tracks): lowest in Obsidian, sky tint in Plaza. */
@Composable
fun wellColor(): Color = if (LocalExtendedColors.current.dark) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.surfaceContainerLow

/** Short engine name used on badges: Nano, Gemma, OWUI. */
val EngineId.short: String get() = when (this) { EngineId.NANO -> "Nano"; EngineId.GEMMA -> "Gemma"; EngineId.GGUF -> "GGUF"; EngineId.OWUI -> "OWUI" }

/**
 * Text-safe ink for a halo. The raw halo colors are tuned for glow; on the light Plaza surface the
 * cyan and amber glows fall under 4.5:1, so text switches to the deeper token of the same hue.
 */
@Composable
fun Halo.ink(): Color {
    val x = LocalExtendedColors.current
    val cs = MaterialTheme.colorScheme
    return if (x.dark) color() else when (this) {
        Halo.EMERALD -> cs.secondary
        Halo.CYAN -> cs.primary
        Halo.AMBER -> x.warning
        Halo.CORAL -> cs.error
    }
}

/**
 * Engine sigil: each engine has its own shape so the route reads without color.
 * Nano = filled dot, Gemma = diamond, OWUI = ring, unknown/routing = dash.
 */
@Composable
fun EngineSigil(engine: EngineId?, tint: Color, size: Dp = 10.dp, pulse: Boolean = false) {
    val reduced = rememberReducedMotion()
    val alpha = if (pulse && !reduced) {
        val t = rememberInfiniteTransition(label = "sigil")
        t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a").value
    } else 1f
    Canvas(Modifier.size(size)) {
        val c = tint.copy(alpha = tint.alpha * alpha)
        val r = this.size.minDimension / 2
        when (engine) {
            EngineId.NANO -> drawCircle(c, r * 0.85f)
            EngineId.GEMMA -> drawPath(
                Path().apply {
                    moveTo(center.x, 0f); lineTo(this@Canvas.size.width, center.y)
                    lineTo(center.x, this@Canvas.size.height); lineTo(0f, center.y); close()
                },
                c,
            )
            EngineId.GGUF -> drawRect(c, topLeft = Offset(r * 0.28f, r * 0.28f), size = Size(this.size.width - r * 0.56f, this.size.height - r * 0.56f))
            EngineId.OWUI -> drawCircle(c, r * 0.72f, style = Stroke(width = r * 0.42f))
            null -> drawLine(c, Offset(0f, center.y), Offset(this.size.width, center.y), strokeWidth = r * 0.5f)
        }
    }
}

/**
 * Route badge under an assistant reply: sigil + engine name, plus the engine that failed first.
 * Bevelled pill with the engine's halo, per the token set.
 */
@Composable
fun RouteBadge(
    engine: EngineId?,
    modifier: Modifier = Modifier,
    fallbackFrom: EngineId? = null,
    failed: Boolean = false,
    live: Boolean = false,
    reason: String? = null,
) {
    val halo = dev.lattice.edge.ui.theme.haloFor(engine, fallbackFrom != null, failed)
    val ink = halo.ink()
    val label = buildString {
        append(engine?.short ?: if (failed) "No engine answered" else "Routing")
        if (fallbackFrom != null) append("  after ${fallbackFrom.short} failed")
    }
    Row(
        modifier
            .semantics(mergeDescendants = true) {}
            .halo(halo, ChipShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, ChipShape)
            .bevel()
            .padding(start = 9.dp, end = 11.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EngineSigil(engine, ink, 9.dp, pulse = live)
        Spacer(Modifier.width(7.dp))
        Text(label, style = CodeStyle, color = ink, maxLines = 1)
        reason?.let {
            Spacer(Modifier.width(8.dp))
            Text(it, style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Status light: a dot with its halo. Pulses while [busy] unless reduced motion is on. */
@Composable
fun Led(halo: Halo, busy: Boolean = false, size: Dp = 10.dp) {
    val reduced = rememberReducedMotion()
    val a = if (busy && !reduced) {
        rememberInfiniteTransition(label = "led").animateFloat(1f, 0.3f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a").value
    } else 1f
    val c = halo.color()
    Box(Modifier.size(size).halo(halo, RectangleShape).clip(RectangleShape).background(c.copy(alpha = a)))
}

/** Screen title block: one big Jakarta Black line and a quiet sentence under it. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.displaySmall.copy(letterSpacing = (-0.6).sp), color = MaterialTheme.colorScheme.onSurface)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
        }
        trailing()
    }
}

/** A bevelled card on the standard container surface, 26dp squircle. */
@Composable
fun Panel(modifier: Modifier = Modifier, accent: Halo? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RectangleShape
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(panelColor())
            .border(1.dp, cs.outlineVariant.copy(alpha = if (LocalExtendedColors.current.dark) 0.6f else 0.9f), shape)
            .bevel(),
    ) {
        Row(Modifier.fillMaxWidth()) {
            // Engine-colored spine on the leading edge when the card belongs to an engine.
            accent?.let { Box(Modifier.padding(vertical = 22.dp).width(4.dp).height(28.dp).clip(RectangleShape).background(it.color())) }
            Column(Modifier.weight(1f).padding(start = if (accent != null) 14.dp else 18.dp, end = 18.dp, top = 16.dp, bottom = 16.dp), content = content)
        }
    }
}

/** Small section label above a group of panels. Sentence case, not caps. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 22.dp, top = 18.dp, bottom = 8.dp),
    )
}

/** Pill segmented control (Auto / Local / Remote, backends, themes). */
@Composable
fun <T> PillSegments(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RectangleShape)
            .background(wellColor())
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { o ->
            val on = o == selected
            val bg by animateColorAsState(if (on) cs.primaryContainer else Color.Transparent, label = "seg")
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .pressFeedback(interaction)
                    .clip(RectangleShape)
                    .background(bg)
                    .then(if (on) Modifier.bevel() else Modifier)
                    .selectable(on, interaction, null, role = Role.Tab) { onSelect(o) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(o),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Rounded pill button. Filled = primary action; tonal = secondary. */
@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val bg = when { !enabled -> cs.surfaceContainerHigh.copy(alpha = 0.5f); filled -> cs.primary; else -> cs.surfaceContainerHigh }
    val fg = when { !enabled -> cs.onSurface.copy(alpha = 0.38f); filled -> cs.onPrimary; else -> cs.onSurface }
    Box(
        modifier
            .heightIn(min = 44.dp)
            .pressFeedback(interaction)
            .clip(RectangleShape)
            .background(bg)
            .bevel(glossy = filled && enabled)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1) }
}

/** A labelled switch row drawn as a pill track with an LED thumb. */
@Composable
fun ToggleRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        PillSwitch(checked)
    }
}

@Composable
fun PillSwitch(checked: Boolean) {
    val cs = MaterialTheme.colorScheme
    val track by animateColorAsState(if (checked) cs.primary else cs.surfaceContainerHighest, label = "track")
    Box(
        Modifier.size(52.dp, 30.dp).clip(RectangleShape).background(track).bevel().padding(4.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(22.dp).clip(RectangleShape).background(if (checked) cs.onPrimary else cs.outline).bevel(glossy = true))
    }
}

/**
 * Progress pill. [fraction] null = indeterminate (a striped static fill under reduced motion,
 * a sliding segment otherwise).
 */
@Composable
fun ProgressPill(fraction: Float?, halo: Halo, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    val c = halo.color()
    Box(modifier.fillMaxWidth().height(10.dp).clip(RectangleShape).background(wellColor()).border(1.dp, cs.outlineVariant, RectangleShape)) {
        if (fraction != null) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.02f, 1f)).clip(RectangleShape).background(c).bevel(glossy = true))
        } else {
            val x = if (reduced) 0.3f else rememberInfiniteTransition(label = "ind")
                .animateFloat(-0.3f, 1f, infiniteRepeatable(tween(1300)), label = "x").value
            Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
                val w = size.width * 0.35f
                drawRoundRect(c, topLeft = Offset(size.width * x, 0f), size = androidx.compose.ui.geometry.Size(w, size.height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
            }
        }
    }
}

/** Key/value telemetry line: Jakarta label, mono value. */
@Composable
fun Readout(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            value,
            style = CodeStyle.copy(fontSize = 12.sp),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "$label $value" },
        )
    }
}

/** Copy key: two offset rounded sheets, 40dp touch target. */
@Composable
fun CopyButton(onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.size(40.dp).clip(RectangleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Copy message" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(15.dp)) {
            val s = size.width * 0.68f
            val r = androidx.compose.ui.geometry.CornerRadius(size.width * 0.14f)
            val st = Stroke(width = size.width * 0.11f)
            drawRoundRect(ink, topLeft = Offset(size.width - s, 0f), size = androidx.compose.ui.geometry.Size(s, s), cornerRadius = r, style = st)
            drawRoundRect(ink, topLeft = Offset(0f, size.height - s), size = androidx.compose.ui.geometry.Size(s, s), cornerRadius = r, style = st)
        }
    }
}

/** Brief "Copied" pill. Fades unless reduced motion is on, where it just appears and goes. */
@Composable
fun CopiedToast(visible: Boolean, modifier: Modifier = Modifier) {
    val reduced = rememberReducedMotion()
    androidx.compose.animation.AnimatedVisibility(
        visible, modifier,
        enter = if (reduced) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.fadeIn(tween(120)),
        exit = if (reduced) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.fadeOut(tween(200)),
    ) {
        val cs = MaterialTheme.colorScheme
        Row(
            Modifier.halo(Halo.EMERALD, RectangleShape).clip(RectangleShape).background(cs.surfaceContainerHighest).bevel()
                .semantics { contentDescription = "Copied to clipboard" }
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(RectangleShape).background(Halo.EMERALD.ink()))
            Spacer(Modifier.width(8.dp))
            Text("Copied", style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
        }
    }
}

/** Wait choices offered for fallback, in seconds. */
val FallbackWaits = listOf(10, 20, 30, 60)

/** Fallback on/off, engine pin and wait. Shared by Settings (app default) and a chat's override. */
@Composable
fun FallbackControls(
    enabled: Boolean, pin: EngineId?, waitSeconds: Int,
    onEnabled: (Boolean) -> Unit, onPin: (EngineId?) -> Unit, onWait: (Int) -> Unit,
    availableEngines: List<EngineId> = listOf(EngineId.NANO, EngineId.GEMMA, EngineId.OWUI),
) {
    val cs = MaterialTheme.colorScheme
    ToggleRow(
        "Fall back to another engine",
        if (enabled) "If an engine fails or stays silent, the next one answers." else "Stays on the first engine and shows its error.",
        enabled, onEnabled,
    )
    Spacer(Modifier.height(14.dp))
    Text("Start with", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    PillSegments(listOf(null) + availableEngines, pin, { it?.short ?: "Auto" }, onPin, Modifier.fillMaxWidth())
    if (enabled) {
        Spacer(Modifier.height(14.dp))
        Text("Wait for a first reply", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        val options = (FallbackWaits + waitSeconds).distinct().sorted()
        PillSegments(options, waitSeconds, { "$it s" }, onWait, Modifier.fillMaxWidth())
    }
}
