package dev.lattice.edge.ui.components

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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.AeroPanelShape
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultLabelStyle
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.ColdOccultPanelShape
import dev.lattice.edge.ui.theme.ColdOccultValueStyle
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.aeroPanel
import dev.lattice.edge.ui.theme.aeroPanelHead
import dev.lattice.edge.ui.theme.coldOccultChrome
import dev.lattice.edge.ui.theme.coldOccultPanel
import dev.lattice.edge.ui.theme.coldOccultPanelHead
import dev.lattice.edge.ui.theme.coldOccultPrimaryGlow
import dev.lattice.edge.ui.theme.hellscapePanel
import dev.lattice.edge.ui.theme.hellscapePanelHead
import dev.lattice.edge.ui.theme.prismEdge
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isColdOccult
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.ui.theme.signalBorder
import kotlin.math.PI

// Shared building blocks for the Obsidian / Plaza screens. Colors come only from the theme tokens.

/**
 * True when the user turned animations off (animator or transition duration scale is 0, see
 * [dev.lattice.edge.ui.theme.rememberReducedMotion]) or when rendering in a preview / screenshot test.
 */
@Composable
fun rememberReducedMotion(): Boolean =
    LocalInspectionMode.current || dev.lattice.edge.ui.theme.rememberReducedMotion()

/** Raised card body: container in Obsidian, the white pill base in Plaza. */
@Composable
fun panelColor(): Color = if (LocalInstrumentColors.current.dark) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLowest

/** Recessed well inside a card (fields, segment tracks): lowest in Obsidian, sky tint in Plaza. */
@Composable
fun wellColor(): Color = if (LocalInstrumentColors.current.dark) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.surfaceContainerLow

/** Short engine name used on badges: Nano, Gemma, OWUI. */
val EngineId.short: String get() = when (this) { EngineId.NANO -> "Nano"; EngineId.GEMMA -> "Gemma"; EngineId.GGUF -> "GGUF"; EngineId.OWUI -> "OWUI" }

/**
 * Text-safe ink for a halo. The raw halo colors are tuned for glow; on the light Plaza surface the
 * cyan and amber glows fall under 4.5:1, so text switches to the deeper token of the same hue.
 */
@Composable
fun SignalKind.ink(): Color {
    val x = LocalInstrumentColors.current
    val cs = MaterialTheme.colorScheme
    return if (x.dark) color() else when (this) {
        SignalKind.LOCAL -> cs.secondary
        SignalKind.REMOTE -> cs.primary
        SignalKind.CAUTION -> x.signalCaution
        SignalKind.FAULT -> cs.error
    }
}

/**
 * Where work runs: the shape half of the signal language. Local = filled dot, remote = ring,
 * idle = dashed outline ring. The shape is the route; a caution or fault mark goes after it.
 */
enum class SignalRoute { LOCAL, REMOTE, IDLE }

/** Route for an engine: on-device engines run local, Open WebUI is remote, no engine yet is idle. */
fun routeOf(engine: EngineId?): SignalRoute = when (engine) {
    null -> SignalRoute.IDLE
    EngineId.OWUI -> SignalRoute.REMOTE
    EngineId.NANO, EngineId.GEMMA, EngineId.GGUF -> SignalRoute.LOCAL
}

/** Token colour of a route shape: `signal-local`, `signal-remote`, or `outline` for idle. */
@Composable
private fun SignalRoute.color(): Color = when (this) {
    SignalRoute.LOCAL -> SignalKind.LOCAL.color()
    SignalRoute.REMOTE -> SignalKind.REMOTE.color()
    SignalRoute.IDLE -> MaterialTheme.colorScheme.outline
}

/**
 * Infinite alpha pulse, or null when off or under reduced motion. Callers read the returned state
 * only inside `graphicsLayer`, so a pulse never recomposes.
 */
@Composable
private fun rememberPulse(enabled: Boolean, durationMs: Int, minAlpha: Float, label: String): State<Float>? {
    val reduced = rememberReducedMotion()
    if (!enabled || reduced) return null
    return rememberInfiniteTransition(label = label)
        .animateFloat(1f, minAlpha, infiniteRepeatable(tween(durationMs), RepeatMode.Reverse), label = "a")
}

/**
 * Draws a route shape and, after it, a state mark (caution diamond, fault square). Either may be
 * absent: a route alone, or a mark alone for things with no route. The box is [size] square for one
 * part and grows to fit the mark after the shape for both. Geometry is built once per size in
 * drawWithCache, and [pulse] is read in the draw phase only. Decorative: the word beside it speaks.
 */
@Composable
private fun SignalGlyph(
    route: SignalRoute?,
    routeColor: Color,
    mark: SignalKind?,
    markColor: Color,
    size: Dp,
    pulse: State<Float>? = null,
) {
    val markKind = mark?.takeIf { it == SignalKind.CAUTION || it == SignalKind.FAULT }
    val width = if (route != null && markKind != null) size * 2.1f else size
    Spacer(
        Modifier
            .size(width, size)
            // Only pulsing glyphs get a layer; a static glyph draws straight into its parent.
            .then(if (pulse != null) Modifier.graphicsLayer { alpha = pulse.value } else Modifier)
            .drawWithCache {
                val h = this.size.height
                val r = h / 2
                val routeCenter = Offset(r, r)
                // Mark: 80% of the shape, at the end of the box (centred when alone).
                val m = h * 0.8f
                val markLeft = if (route != null) this.size.width - m else (this.size.width - m) / 2
                val markTop = (h - m) / 2
                val diamond = if (markKind == SignalKind.CAUTION) Path().apply {
                    moveTo(markLeft + m / 2, markTop); lineTo(markLeft + m, markTop + m / 2)
                    lineTo(markLeft + m / 2, markTop + m); lineTo(markLeft, markTop + m / 2); close()
                } else null
                val ringWidth = r * 0.36f
                val ringRadius = r - ringWidth / 2
                val ring = Stroke(width = ringWidth)
                val dashWidth = r * 0.3f
                val dashRadius = r - dashWidth / 2
                val dashLen = (2 * PI * dashRadius).toFloat() / 12f
                val dashed = Stroke(width = dashWidth, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashLen, dashLen)))
                val squareInset = m * 0.1f
                onDrawBehind {
                    when (route) {
                        SignalRoute.LOCAL -> drawCircle(routeColor, r * 0.9f, routeCenter)
                        SignalRoute.REMOTE -> drawCircle(routeColor, ringRadius, routeCenter, style = ring)
                        SignalRoute.IDLE -> drawCircle(routeColor, dashRadius, routeCenter, style = dashed)
                        null -> Unit
                    }
                    when {
                        diamond != null -> drawPath(diamond, markColor)
                        markKind == SignalKind.FAULT -> drawRect(
                            markColor,
                            topLeft = Offset(markLeft + squareInset, markTop + squareInset),
                            size = Size(m - squareInset * 2, m - squareInset * 2),
                        )
                    }
                }
            },
    )
}

/**
 * The state mark a caller's colour stands for: caution for the caution / amber tokens, fault for
 * the fault / coral tokens, null for anything else (route colours, neutral ink).
 */
@Composable
private fun stateMarkFor(tint: Color): SignalKind? {
    val fault = SignalKind.FAULT.color()
    val faultInk = SignalKind.FAULT.ink()
    val caution = SignalKind.CAUTION.color()
    val cautionInk = SignalKind.CAUTION.ink()
    return when (tint) {
        fault, faultInk -> SignalKind.FAULT
        caution, cautionInk -> SignalKind.CAUTION
        else -> null
    }
}

/**
 * Engine sigil: the route shape for [engine] (filled dot for the on-device engines Nano, Gemma and
 * GGUF; ring for Open WebUI; dashed outline ring while routing), never a shape of the engine's own.
 * Pair it with the engine word.
 *
 * The shape is always drawn in its route's signal colour (`signal-local`, `signal-remote`, or
 * `outline` for idle), so colour and shape never disagree. [tint] never recolours the shape: if it is
 * a caution or fault colour (the caution / fault tokens or `SignalKind.CAUTION` / `SignalKind.FAULT` ink), the
 * sigil adds that state's mark (diamond, square) after the shape in the state colour; any other tint
 * (route colours, neutral ink) is ignored. [pulse] fades it (700ms) while streaming or routing, read
 * in the draw phase, never under reduced motion.
 */
@Composable
fun EngineSigil(engine: EngineId?, tint: Color, size: Dp = 10.dp, pulse: Boolean = false) {
    val route = routeOf(engine)
    val mark = stateMarkFor(tint)
    SignalGlyph(
        route = route,
        routeColor = route.color(),
        mark = mark,
        markColor = mark?.color() ?: Color.Unspecified,
        size = size,
        pulse = rememberPulse(pulse, 700, 0.35f, "sigil"),
    )
}

/**
 * Route badge under an assistant reply. Order: route shape, state mark (diamond after a fallback,
 * square when it failed), engine word, reason. "Gemma after OWUI failed" is a dot, a diamond, then
 * the words. `surfaceContainerHigh` fill with a 1dp border in the state colour, `radius-sm` corners;
 * while routing it is the idle ring with `onSurfaceVariant` ink and an `outline` border.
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
    val cs = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val routing = engine == null && !failed
    val halo = dev.lattice.edge.ui.theme.signalFor(engine, fallbackFrom != null, failed)
    val ink = if (routing) cs.onSurfaceVariant else halo.ink()
    val edge = if (routing) cs.outline else halo.color()
    // No engine answered: no route to show, only the fault mark.
    val route = if (failed && engine == null) null else routeOf(engine)
    val mark = when {
        failed -> SignalKind.FAULT
        fallbackFrom != null -> SignalKind.CAUTION
        else -> null
    }
    // Every state is said in words too, so TalkBack (which reads the merged row) hears it.
    val label = buildString {
        append(engine?.short ?: if (failed) "No engine answered" else "Routing")
        if (failed && engine != null) append("  failed")
        if (fallbackFrom != null) append("  after ${fallbackFrom.short} failed")
    }
    Row(
        modifier
            .semantics(mergeDescendants = true) {}
            .border(1.dp, edge, shape)
            .background(cs.surfaceContainerHigh, shape)
            .padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SignalGlyph(
            route = route,
            routeColor = route?.color() ?: Color.Unspecified,
            mark = mark,
            markColor = mark?.color() ?: Color.Unspecified,
            size = 9.dp,
            pulse = rememberPulse(live, 700, 0.35f, "sigil"),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = CodeStyle, color = ink, maxLines = 1)
        reason?.let {
            Spacer(Modifier.width(8.dp))
            Text(it, style = CodeStyle, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Status light: route shape plus state mark, so it never relies on colour alone. The caller always
 * states the [route]; it is never inferred from a colour. [route] draws its shape in its own colour
 * (dot `signal-local`, ring `signal-remote`, dashed `outline` ring for idle / not yet run), or nothing
 * when the thing has no route. [signal] adds the state mark after the shape: [SignalKind.CAUTION] a
 * diamond, [SignalKind.FAULT] a square, each in its signal colour; [SignalKind.LOCAL] and
 * [SignalKind.REMOTE] mean healthy and add no mark. "Chatterbox online": ring. "Chatterbox offline":
 * ring, then square. A check in flight: idle ring with [busy]. Pair it with a word. Pulses (800ms)
 * while [busy] unless reduced motion is on; the pulse is read in the draw phase through
 * graphicsLayer, so it does not recompose.
 */
@Composable
fun Led(signal: SignalKind?, route: SignalRoute?, busy: Boolean = false, size: Dp = 10.dp, idleColor: Color? = null) {
    val mark = signal?.takeIf { it == SignalKind.CAUTION || it == SignalKind.FAULT }
    // Cold Occult status dots stay 6-8dp; other themes keep their requested size.
    val resolvedSize = if (isColdOccult()) size.coerceIn(6.dp, 8.dp) else size
    SignalGlyph(
        route = route,
        // [idleColor] replaces `outline` for the idle ring on raised fills (surface-container-high), where
        // `outline` falls under 3:1; local and remote keep their signal colours.
        routeColor = if (route == SignalRoute.IDLE && idleColor != null) idleColor else route?.color() ?: Color.Unspecified,
        mark = mark,
        markColor = mark?.color() ?: Color.Unspecified,
        size = resolvedSize,
        pulse = rememberPulse(busy, 800, 0.3f, "led"),
    )
}

/** Screen title block: MD3 titleLarge (22sp) and a quiet sentence under it. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (cold) {
                        Box(Modifier.size(6.dp).clip(MaterialTheme.shapes.extraSmall).background(ColdOccultPalette.gold))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
            }
            trailing()
        }
        if (cold) Box(Modifier.fillMaxWidth().height(1.dp).background(ColdOccultPalette.hairline))
    }
}

/**
 * The default card (PanelCard tokens): container fill, 1dp `outlineVariant` hairline, `radius-lg`
 * corners, `space-lg` padding. An [accent] ties the card to a signal: its hairline takes the signal
 * colour. No coloured spine; the card's own words and status lights carry the state.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    accent: SignalKind? = null,
    title: String? = null,
    meta: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val shape = when {
        cold -> ColdOccultPanelShape
        aero -> AeroPanelShape
        else -> MaterialTheme.shapes.large
    }
    val edge = accent?.color() ?: if (cold) ColdOccultPalette.hairline else MaterialTheme.colorScheme.outlineVariant
    val frame = modifier
        .fillMaxWidth()
        // Cold Occult, Aero 2000 and HellScape draw their own panel finish; an accent still colours the edge.
        .then(
            when {
                cold -> Modifier.coldOccultPanel(shape, edge)
                aero -> Modifier.aeroPanel(shape).then(
                    if (accent != null) Modifier.border(1.dp, edge, shape) else Modifier,
                )
                hellscape -> Modifier.hellscapePanel(shape).then(
                    if (accent != null) Modifier.border(1.dp, edge, shape) else Modifier,
                )
                // Instrument Dark: the plain panel plus the Prism holographic edge.
                else -> Modifier.clip(shape).background(panelColor()).prismEdge().border(1.dp, edge, shape)
            },
        )
    if (title == null) {
        Column(frame.padding(InstrumentSpacing.lg), content = content)
        return
    }
    // A titled panel: in Cold Occult, Aero and HellScape the title sits in the head bar across the top;
    // elsewhere it is the plain title row the Instrument panels use.
    val headed = cold || aero || hellscape
    Column(frame) {
        PanelHead(title, meta, aero, hellscape, cold)
        Column(
            Modifier.fillMaxWidth().padding(
                start = InstrumentSpacing.lg, end = InstrumentSpacing.lg,
                top = if (headed) InstrumentSpacing.md else InstrumentSpacing.sm, bottom = InstrumentSpacing.lg,
            ),
            content = content,
        )
    }
}

@Composable
private fun PanelHead(title: String, meta: String?, aero: Boolean, hellscape: Boolean, cold: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val headed = cold || aero || hellscape
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                when {
                    cold -> Modifier.coldOccultPanelHead()
                    aero -> Modifier.aeroPanelHead()
                    hellscape -> Modifier.hellscapePanelHead()
                    else -> Modifier
                },
            )
            .padding(
                start = InstrumentSpacing.lg, end = InstrumentSpacing.lg,
                top = if (headed) 10.dp else InstrumentSpacing.lg, bottom = if (headed) 10.dp else 0.dp,
            )
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (cold) {
            Text(
                title.uppercase(), style = ColdOccultLabelStyle.copy(fontWeight = FontWeight.Bold),
                color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (meta != null) Text(
                meta.uppercase(), style = ColdOccultLabelStyle, color = cs.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        } else if (aero) {
            Text(
                title.uppercase(), style = CodeStyle.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
                color = AeroPalette.aqua, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (meta != null) Text(meta.uppercase(), style = CodeStyle.copy(letterSpacing = 0.8.sp), color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (hellscape) {
            Text(
                title.uppercase(), style = CodeStyle.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
                color = HellscapePalette.ember, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (meta != null) Text(meta.uppercase(), style = CodeStyle.copy(letterSpacing = 0.8.sp), color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Text(title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
            if (meta != null) Text(meta, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Small section label above a group of panels. Sentence case, not caps. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    val cold = isColdOccult()
    Text(
        if (cold) text.uppercase() else text,
        style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = if (cold) 20.dp else 22.dp, top = 18.dp, bottom = 8.dp),
    )
}

/**
 * Segmented control (Auto / Local / Remote, backends, themes). MD3 Expressive: a 40dp visual group
 * inside a 48dp touch target. Each segment is a radio button in a selectable group, so TalkBack
 * reads "1 of 3, selected". Labels use labelLarge (14sp) in sentence case for every theme.
 */
@Composable
fun <T> PillSegments(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val shape = if (cold) ColdOccultChipShape else MaterialTheme.shapes.small
    Box(modifier.heightIn(min = InstrumentSpacing.minTouchTarget), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(shape)
                .background(if (cold) ColdOccultPalette.void else wellColor())
                .border(1.dp, if (cold) ColdOccultPalette.outline else cs.outlineVariant, shape),
        )
        Row(
            Modifier.fillMaxWidth().height(InstrumentSpacing.minTouchTarget).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { o ->
                val on = o == selected
                val bg by animateColorAsState(if (on) cs.primaryContainer else Color.Transparent, label = "seg")
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(on, interaction, null, role = Role.RadioButton) { onSelect(o) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .pressFeedback(interaction)
                            .clip(shape)
                            .background(bg)
                            .then(
                                when {
                                    cold && on -> Modifier.border(1.dp, ColdOccultPalette.ember, shape)
                                    on -> Modifier.border(2.dp, cs.primary, shape)
                                    else -> Modifier
                                },
                            )
                            .padding(horizontal = if (compact) 6.dp else 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label(o),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Button. Filled = primary action; tonal = secondary. MD3 Expressive: 40dp visual height inside a
 * 48dp touch target, 16dp side padding, labelLarge (14sp) in sentence case for every theme. The
 * label wraps to two lines before it ellipsizes. Set [fillWidth] when the caller passes a width
 * modifier (fillMaxWidth or weight) so the visual fills the touch target.
 */
@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true, fillWidth: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val interaction = remember { MutableInteractionSource() }
    val bg = when { !enabled -> cs.surfaceContainerHigh.copy(alpha = 0.5f); filled -> cs.primary; else -> cs.surfaceContainerHigh }
    val fg = when { !enabled -> cs.onSurface.copy(alpha = 0.38f); filled -> cs.onPrimary; else -> cs.onSurface }
    val shape = if (cold) ColdOccultChipShape else MaterialTheme.shapes.small
    Box(
        modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .widthIn(min = InstrumentSpacing.minTouchTarget)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .heightIn(min = 40.dp)
                .widthIn(min = 48.dp)
                .pressFeedback(interaction)
                .then(if (cold && filled && enabled) Modifier.coldOccultPrimaryGlow(shape) else Modifier)
                .clip(shape)
                .then(
                    when {
                        cold && filled && enabled -> Modifier
                            .background(ColdOccultPalette.ember, shape)
                            .border(1.dp, ColdOccultPalette.emberHot, shape)
                        cold && filled -> Modifier
                            .background(ColdOccultPalette.raised.copy(alpha = 0.5f), shape)
                            .border(1.dp, ColdOccultPalette.outline, shape)
                        cold -> Modifier
                            .background(if (enabled) ColdOccultPalette.raised else ColdOccultPalette.raised.copy(alpha = 0.5f), shape)
                            .border(1.dp, ColdOccultPalette.outline, shape)
                        else -> Modifier.background(bg)
                    },
                )
                .padding(horizontal = 16.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = if (cold) when { !enabled -> cs.onSurface.copy(alpha = 0.38f); filled -> cs.onPrimary; else -> cs.onSurface } else fg,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A labelled switch row drawn as a pill track with an LED thumb. */
@Composable
fun ToggleRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = InstrumentSpacing.minTouchTarget).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        PillSwitch(checked)
    }
}

/**
 * Switch drawing: 52x32 full-radius track. Off = `surfaceContainerHighest` with a 2dp `outline`
 * ring and a 16dp `onSurfaceVariant` thumb (3:1 or better on the track); on = `primary` with a
 * 24dp `onPrimary` thumb.
 */
@Composable
fun PillSwitch(checked: Boolean) {
    val cs = MaterialTheme.colorScheme
    if (isColdOccult()) {
        val shape = ColdOccultChipShape
        Box(
            Modifier
                .size(48.dp, 28.dp)
                .clip(shape)
                .background(if (checked) ColdOccultPalette.wine else ColdOccultPalette.raised, shape)
                .border(1.dp, if (checked) ColdOccultPalette.ember else ColdOccultPalette.outline, shape)
                .padding(horizontal = 6.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .size(12.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(if (checked) ColdOccultPalette.goldPale else ColdOccultPalette.mist),
            )
        }
        return
    }
    val track by animateColorAsState(if (checked) cs.primary else cs.surfaceContainerHighest, label = "track")
    Box(
        Modifier
            .size(52.dp, 32.dp)
            .clip(CircleShape)
            .background(track)
            .then(if (checked) Modifier else Modifier.border(2.dp, cs.outline, CircleShape))
            .padding(horizontal = if (checked) 4.dp else 8.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(if (checked) 24.dp else 16.dp).clip(CircleShape).background(if (checked) cs.onPrimary else cs.onSurfaceVariant))
    }
}

/**
 * Progress pill. [fraction] null = indeterminate (a striped static fill under reduced motion,
 * a sliding segment otherwise).
 */
@Composable
fun ProgressPill(fraction: Float?, halo: SignalKind, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    val c = halo.color()
    Box(modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(wellColor()).border(1.dp, cs.outline, CircleShape)) {
        if (fraction != null) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.02f, 1f)).clip(CircleShape).background(c))
        } else {
            // The sliding position is read in the draw lambda only, so the bar does not recompose per frame.
            val slide = if (reduced) null else rememberInfiniteTransition(label = "ind")
                .animateFloat(-0.3f, 1f, infiniteRepeatable(tween(1300)), label = "x")
            Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
                val x = slide?.value ?: 0.3f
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
    val cold = isColdOccult()
    val defaultInk = MaterialTheme.colorScheme.onSurface
    val ink = if (cold && valueColor == defaultInk) ColdOccultPalette.goldPale else valueColor
    // A value that does not fit on one line (an engine error, say) can be tapped to show in full, and tapped again to fold.
    var clipped by remember(value) { mutableStateOf(false) }
    var expanded by remember(value) { mutableStateOf(false) }
    val tappable = clipped || expanded
    Row(
        modifier.fillMaxWidth()
            .then(
                if (tappable) Modifier.clickable(role = Role.Button, onClickLabel = if (expanded) "Show less" else "Show full text") { expanded = !expanded }
                else Modifier,
            )
            // AUD-008: a Readout that can be tapped is a touch target, so it gets the 48 dp minimum.
            .then(if (tappable) Modifier.heightIn(min = InstrumentSpacing.minTouchTarget) else Modifier)
            .padding(vertical = 3.dp),
        verticalAlignment = if (expanded) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (cold) label.uppercase() else label,
            style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            // The value below already speaks "label value"; this keeps TalkBack from reading the label twice.
            modifier = Modifier.clearAndSetSemantics {},
        )
        Text(
            value,
            style = if (cold) ColdOccultValueStyle else CodeStyle.copy(fontSize = 12.sp),
            color = ink,
            // AUD-008: two lines before the ellipsis, so the Limits values read in full.
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "$label $value" },
        )
    }
}

/** Copy key: two offset rounded sheets in a 48dp circular touch target (`touch-min`). */
@Composable
fun CopyButton(onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.requiredSize(InstrumentSpacing.minTouchTarget).clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Copy message" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.requiredSize(15.dp)) {
            val s = size.width * 0.68f
            val r = androidx.compose.ui.geometry.CornerRadius(size.width * 0.14f)
            val st = Stroke(width = size.width * 0.11f)
            drawRoundRect(ink, topLeft = Offset(size.width - s, 0f), size = androidx.compose.ui.geometry.Size(s, s), cornerRadius = r, style = st)
            drawRoundRect(ink, topLeft = Offset(0f, size.height - s), size = androidx.compose.ui.geometry.Size(s, s), cornerRadius = r, style = st)
        }
    }
}

/** "More" key: three dots, the same 48 dp target as [CopyButton]; opens a row's action menu. */
@Composable
fun MoreButton(onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.requiredSize(InstrumentSpacing.minTouchTarget).clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "More actions" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.requiredSize(15.dp)) {
            val r = size.width * 0.09f
            for (i in 0..2) drawCircle(ink, radius = r, center = Offset(size.width * (0.18f + 0.32f * i), size.height / 2))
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
            Modifier.signalBorder(SignalKind.LOCAL, MaterialTheme.shapes.small).clip(MaterialTheme.shapes.small).background(cs.surfaceContainerHighest)
                .semantics { contentDescription = "Copied to clipboard" }
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Local-signal dot (done, on the device); the word "Copied" carries the meaning.
            Box(Modifier.size(8.dp).clip(CircleShape).background(SignalKind.LOCAL.ink()))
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
