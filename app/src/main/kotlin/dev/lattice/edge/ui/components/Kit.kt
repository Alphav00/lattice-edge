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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import dev.lattice.edge.ui.theme.aeroChrome
import dev.lattice.edge.ui.theme.hellscapeChrome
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.StrokeCap
import dev.lattice.edge.ui.theme.LocalCornerKit
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.runtime.ReadOnlyComposable
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isColdOccult
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.ui.theme.signalBorder
import kotlin.math.PI
import dev.lattice.edge.ui.theme.InstrumentSize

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

/**
 * The one engine naming table (MiniMax MM2-11): [title] wherever there is room (pickers, tiles, Settings),
 * [short] on badges and chips. The on-device engine is "LiteRT-LM" in both (Chi chose it 2026-12-18);
 * "Gemma" names only a model file (catalog titles, file names), shown beside the engine where it matters.
 * Core's EngineId.label stays for logs.
 */
val EngineId.title: String get() = when (this) { EngineId.NANO -> "Gemini Nano"; EngineId.GEMMA -> "LiteRT-LM"; EngineId.GGUF -> "GGUF"; EngineId.OWUI -> "Open WebUI" }

/** Short engine name used on badges: Nano, LiteRT-LM, GGUF, OWUI. */
val EngineId.short: String get() = when (this) { EngineId.NANO -> "Nano"; EngineId.GEMMA -> "LiteRT-LM"; EngineId.GGUF -> "GGUF"; EngineId.OWUI -> "OWUI" }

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
 * square when it failed), engine word, reason. "LiteRT-LM after OWUI failed" is a dot, a diamond, then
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
            .border(InstrumentSize.hairline, edge, shape)
            .background(cs.surfaceContainerHigh, shape)
            .padding(start = InstrumentSpacing.sm, end = InstrumentSpacing.md, top = InstrumentSpacing.xs, bottom = InstrumentSpacing.xs),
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
        Spacer(Modifier.width(InstrumentSpacing.sm))
        Text(label, style = CodeStyle, color = ink, maxLines = 1)
        reason?.let {
            Spacer(Modifier.width(InstrumentSpacing.sm))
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

/** Screen title block: one big Jakarta Black line and a quiet sentence under it. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    if (isColdOccult()) {
        val cs = MaterialTheme.colorScheme
        Column(modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(start = InstrumentSpacing.lgPlus, end = InstrumentSpacing.lg, top = InstrumentSpacing.lg, bottom = InstrumentSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(6.dp).clip(MaterialTheme.shapes.extraSmall).background(ColdOccultPalette.gold),
                        )
                        Spacer(Modifier.width(InstrumentSpacing.sm))
                        Text(
                            title.uppercase(),
                            style = ColdOccultLabelStyle.copy(fontWeight = FontWeight.Bold),
                            color = cs.onSurface,
                        )
                    }
                    subtitle?.let {
                        Text(
                            it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(top = InstrumentSpacing.xs, start = InstrumentSpacing.lg),
                        )
                    }
                }
                trailing()
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(ColdOccultPalette.hairline))
        }
        return
    }
    Row(modifier.fillMaxWidth().padding(start = InstrumentSpacing.lgPlus, end = InstrumentSpacing.lg, top = InstrumentSpacing.lgPlus, bottom = InstrumentSpacing.md), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.displaySmall.copy(letterSpacing = (-0.6).sp), color = MaterialTheme.colorScheme.onSurface)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs))
            }
        }
        trailing()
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
    if (LocalPanelBare.current) {
        // Inside a CollapsibleCard: the card already draws the frame and the title.
        Column(modifier.fillMaxWidth(), content = content)
        return
    }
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
                    if (accent != null) Modifier.border(InstrumentSize.hairline, edge, shape) else Modifier,
                )
                hellscape -> Modifier.hellscapePanel(shape).then(
                    if (accent != null) Modifier.border(InstrumentSize.hairline, edge, shape) else Modifier,
                )
                // Instrument Dark: the plain panel plus the Prism holographic edge.
                else -> Modifier.clip(shape).background(panelColor()).prismEdge().border(InstrumentSize.hairline, edge, shape)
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
                top = if (headed) InstrumentSpacing.md else InstrumentSpacing.lg, bottom = if (headed) InstrumentSpacing.md else 0.dp,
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

/** True inside a [CollapsibleCard]'s body: a nested [Panel] drops its frame and [PanelTitle] its title. */
val LocalPanelBare = compositionLocalOf { false }

/** Whether [CollapsibleCard]s start open. Off in the app (every section starts closed). */
val LocalSectionsOpen = compositionLocalOf { false }

/** A card's own title line; left out inside a [CollapsibleCard], whose header already names it. */
@Composable
fun PanelTitle(text: String, modifier: Modifier = Modifier) {
    if (LocalPanelBare.current) return
    CardHeading(text, modifier)
}

/**
 * The one card title style (UI-56): titleSmall, and in Cold Occult the theme's upper-case label face. Used by
 * [CollapsibleCard] and by every plain card's title, so the cards on a tab read as one set.
 */
@Composable
fun CardHeading(text: String, modifier: Modifier = Modifier) {
    val cold = isColdOccult()
    Text(
        if (cold) text.uppercase() else text,
        style = if (cold) ColdOccultLabelStyle.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface, modifier = modifier,
    )
}

/**
 * A settings section that opens and closes (Chi: "droppable boxes, not long menus"): the card's frame
 * with one header row (title, a one-line [summary] of what is set, a chevron) that is a single 48dp+
 * toggle. Closed by default, so a tab reads as a short list of what is set; the body animates open
 * unless the system asks for reduced motion. TalkBack reads "<title>, <summary>, Collapsed, button".
 */
@Composable
fun CollapsibleCard(
    title: String,
    summary: String?,
    modifier: Modifier = Modifier,
    accent: SignalKind? = null,
    /** Opens the card on first show, for a card that needs attention (a fault, a download running). */
    initiallyOpen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    val startOpen = LocalSectionsOpen.current || initiallyOpen
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    val turn by animateFloatAsState(if (open) 180f else 0f, if (reduced) snap() else tween(200), label = "chevron")
    Panel(modifier, accent = accent) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = InstrumentSpacing.minTouchTarget)
                .clickable(role = Role.Button, onClickLabel = if (open) "Collapse" else "Expand") { open = !open }
                .semantics(mergeDescendants = true) { stateDescription = if (open) "Expanded" else "Collapsed" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                CardHeading(title)
                // UI-57: the summary is the closed card's stand-in; open, the body says it, so it is not repeated.
                if (!open && !summary.isNullOrBlank()) {
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val ink = cs.onSurfaceVariant
            Canvas(Modifier.size(InstrumentSize.iconSm).graphicsLayer { rotationZ = turn }) {
                val w = size.width
                val sw = w * 0.12f
                drawLine(ink, Offset(w * 0.2f, w * 0.38f), Offset(w * 0.5f, w * 0.66f), sw, StrokeCap.Round)
                drawLine(ink, Offset(w * 0.5f, w * 0.66f), Offset(w * 0.8f, w * 0.38f), sw, StrokeCap.Round)
            }
        }
        AnimatedVisibility(open, enter = if (reduced) EnterTransition.None else expandVertically() + fadeIn(), exit = if (reduced) ExitTransition.None else shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm)) {
                CompositionLocalProvider(LocalPanelBare provides true) { content() }
            }
        }
    }
}

/** Folder-tab corners: rounded across the top, square where the tab meets its card. */
private val FolderTabShape: Shape = RoundedCornerShape(topStart = InstrumentSpacing.md, topEnd = InstrumentSpacing.md)

/**
 * One card that holds several views behind folder tabs (Hub: Telemetry, Signals, Runtime). The open
 * tab stands taller ([InstrumentSize.control]) in the card's own finish so it reads as the front
 * folder; the others sit lower ([InstrumentSize.dockTab]) and recessed. Each tab is a 48dp touch
 * target, the strip is a selectable group and each tab a tab, so TalkBack reads "Signals, tab, 2 of 3".
 * [meta] is a short note at the end of the strip about the open view.
 */
@Composable
fun FolderPanel(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    meta: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val hellscape = isHellscape()
    val aero = isAero()
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.sm).selectableGroup(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs),
        ) {
            tabs.forEachIndexed { i, label ->
                val on = i == selected
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .heightIn(min = InstrumentSpacing.minTouchTarget)
                        .selectable(on, interaction, null, role = Role.Tab) { onSelect(i) }
                        .semantics { stateDescription = "${i + 1} of ${tabs.size}" },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        Modifier
                            .height(if (on) InstrumentSize.control else InstrumentSize.dockTab)
                            .pressFeedback(interaction)
                            .then(
                                when {
                                    cold && on -> Modifier.coldOccultPanel(FolderTabShape)
                                    cold -> Modifier.coldOccultChrome(FolderTabShape)
                                    hellscape -> Modifier.hellscapeChrome(FolderTabShape, selected = on)
                                    aero -> Modifier.aeroChrome(FolderTabShape, selected = on)
                                    on -> Modifier.clip(FolderTabShape).background(panelColor()).border(InstrumentSize.hairline, cs.outlineVariant, FolderTabShape)
                                    else -> Modifier.clip(FolderTabShape).background(wellColor()).border(InstrumentSize.hairline, cs.outlineVariant, FolderTabShape)
                                },
                            )
                            .padding(horizontal = InstrumentSpacing.md),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (cold || hellscape || aero) label.uppercase() else label,
                            style = when {
                                cold -> ColdOccultLabelStyle.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                                hellscape || aero -> CodeStyle.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, letterSpacing = 1.sp)
                                else -> MaterialTheme.typography.labelLarge.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                            },
                            color = when {
                                !on -> cs.onSurfaceVariant
                                cold -> ColdOccultPalette.goldPale
                                hellscape -> HellscapePalette.ember
                                aero -> AeroPalette.aqua
                                else -> cs.onSurface
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
            if (meta != null) {
                Text(
                    // UI-91 / PH-09: the note follows the tabs' case and face in the same row.
                    if (cold || hellscape || aero) meta.uppercase() else meta,
                    style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(bottom = InstrumentSpacing.sm, end = InstrumentSpacing.xs),
                )
            }
        }
        Panel(content = content)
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
        modifier = modifier.padding(start = if (cold) InstrumentSpacing.lgPlus else InstrumentSpacing.xl, top = InstrumentSpacing.lgPlus, bottom = InstrumentSpacing.sm),
    )
}

/**
 * The one control shape, from the active theme's corner style ([LocalCornerKit]): Hellscape's cut,
 * Cold Occult's small-radius prism, the full-round pill elsewhere. Every theme draws its own fill
 * and edge on this same outline, so a row of controls always lines up.
 */
val ControlShape: Shape
    @Composable @ReadOnlyComposable get() = LocalCornerKit.current.control

/** True when the theme draws its primary action hollow with the prism beam (Cold Occult, Prism dark). */
@Composable
@ReadOnlyComposable
fun hollowPrimary(): Boolean = LocalCornerKit.current.hollowPrimary

/** Emphasis of a control, after Material 3's button kinds. */
enum class ControlStyle {
    /** Primary action: the theme's strongest fill. */
    FILLED,
    /** Secondary action: a raised tonal fill. */
    TONAL,
    /** Low emphasis or a toggle/picker: transparent with a 1dp outline. */
    OUTLINED,
}

/**
 * Fill and edge of a control in the active theme. [selected] marks a toggle that is on or the
 * chosen value (Material 3 uses the secondary container for that); [style] is the button kind.
 */
@Composable
fun Modifier.controlChrome(style: ControlStyle, selected: Boolean = false, enabled: Boolean = true, shape: Shape = ControlShape): Modifier {
    val cs = MaterialTheme.colorScheme
    val strong = enabled && (selected || style == ControlStyle.FILLED)
    val kit = LocalCornerKit.current
    // The theme's signature glow sits behind every strong control (ember in Hellscape, ice in Cold Occult).
    val glow = kit.glow
    val base = if (strong && glow != null) this.shadow(InstrumentSpacing.sm, shape, clip = false, ambientColor = glow, spotColor = glow) else this
    if (kit.hollowPrimary && enabled && style == ControlStyle.FILLED && !selected) {
        // Hollow prism: a soft accent wash, a 1dp accent edge and the holographic beam down the left side.
        val accent = if (isColdOccult()) ColdOccultPalette.ember else cs.primary
        return base
            .clip(shape)
            .background(accent.copy(alpha = 0.16f).compositeOver(cs.surface), shape)
            .prismEdge()
            .border(InstrumentSize.hairline, accent, shape)
    }
    return base.run { when {
        isColdOccult() -> when {
            enabled && style == ControlStyle.FILLED && !selected -> this
                .coldOccultPrimaryGlow(shape)
                .clip(shape)
                .background(ColdOccultPalette.ember, shape)
                .border(InstrumentSize.hairline, ColdOccultPalette.emberHot, shape)
            style == ControlStyle.OUTLINED && !selected -> this
                .clip(shape)
                .background(ColdOccultPalette.void.copy(alpha = if (enabled) 1f else 0.5f), shape)
                .border(InstrumentSize.hairline, ColdOccultPalette.outline, shape)
            else -> this.coldOccultChrome(shape, selected = strong)
        }
        isHellscape() -> this.hellscapeChrome(shape, selected = strong)
        isAero() -> this.aeroChrome(shape, selected = strong)
        else -> {
            val fill = when {
                !enabled -> cs.onSurface.copy(alpha = 0.12f)
                style == ControlStyle.FILLED && !selected -> cs.primary
                selected -> cs.secondaryContainer
                style == ControlStyle.TONAL -> cs.surfaceContainerHigh
                else -> Color.Transparent
            }
            // An enabled tonal or outlined control carries a 1dp outline; only a disabled one is the flat grey
            // fill, so a usable picker never looks switched off (MiniMax MM2-16).
            val edged = enabled && !selected && (style == ControlStyle.OUTLINED || style == ControlStyle.TONAL)
            this.clip(shape).background(fill, shape).then(
                if (edged) Modifier.border(InstrumentSize.hairline, cs.outline, shape) else Modifier,
            )
        }
    } }
}

/** Ink (label and glyph colour) that goes with [controlChrome] for the same arguments. */
@Composable
fun controlInk(style: ControlStyle, selected: Boolean = false, enabled: Boolean = true): Color {
    val cs = MaterialTheme.colorScheme
    return when {
        !enabled -> cs.onSurface.copy(alpha = 0.38f)
        hollowPrimary() && style == ControlStyle.FILLED && !selected -> cs.onSurface
        isColdOccult() -> when {
            selected -> ColdOccultPalette.goldPale
            style == ControlStyle.FILLED -> cs.onPrimary
            else -> cs.onSurface
        }
        isHellscape() || isAero() -> cs.onSurface
        style == ControlStyle.FILLED && !selected -> cs.onPrimary
        selected -> cs.onSecondaryContainer
        else -> cs.onSurface
    }
}

/** Label style of every control: Material 3 label large; Cold Occult's tracked mono caps. */
@Composable
fun controlLabelStyle(bold: Boolean = false): TextStyle =
    if (isColdOccult()) ColdOccultLabelStyle.copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium)
    else MaterialTheme.typography.labelLarge.copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium)

/**
 * The base of every button-like control: a 40dp ([InstrumentSize.control]) [ControlShape] pill
 * inside a 48dp touch target, 16dp side padding and an 8dp gap between glyph and label (Material 3
 * small button). Buttons, toggles, pickers and icon keys are all built on this, so they share one
 * height, one shape and one edge in every theme.
 */
@Composable
fun ControlButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ControlStyle = ControlStyle.TONAL,
    selected: Boolean = false,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClickLabel: String? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.xs),
    content: @Composable RowScope.(ink: Color) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val ink = controlInk(style, selected, enabled)
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = InstrumentSize.control)
            .widthIn(min = InstrumentSize.control)
            .pressFeedback(interaction)
            .controlChrome(style, selected, enabled)
            .clickable(interaction, null, enabled = enabled, role = role, onClickLabel = onClickLabel, onClick = onClick)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm, Alignment.CenterHorizontally),
    ) { content(ink) }
}

/** A text button on the shared control base. [filled] = primary action; else tonal. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    selected: Boolean = false,
    style: ControlStyle = if (filled) ControlStyle.FILLED else ControlStyle.TONAL,
) {
    ControlButton(onClick, modifier, style = style, selected = selected, enabled = enabled) { ink ->
        Text(
            if (isColdOccult()) text.uppercase() else text,
            style = controlLabelStyle(bold = filled || selected || isColdOccult()),
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Icon-only control: a 40dp circle on the shared control base (Material 3 small icon button),
 * 48dp touch target. [glyph] draws in the given ink inside a 20dp box; [contentDescription] is
 * what TalkBack reads.
 */
@Composable
fun ControlIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ControlStyle = ControlStyle.TONAL,
    selected: Boolean = false,
    enabled: Boolean = true,
    glyph: @Composable (ink: Color) -> Unit,
) {
    ControlButton(
        onClick,
        modifier.semantics { this.contentDescription = contentDescription },
        style = style, selected = selected, enabled = enabled, onClickLabel = contentDescription,
        contentPadding = PaddingValues(InstrumentSpacing.none),
    ) { ink -> Box(Modifier.size(InstrumentSize.iconMd), contentAlignment = Alignment.Center) { glyph(ink) } }
}

/**
 * Segmented control (Auto / Local / Remote, backends, themes): Material 3's segmented button. One
 * 40dp [ControlShape] track with a 1dp outline and 1dp dividers, inside a 48dp touch row; the chosen
 * segment takes the selected fill and bold ink, so the choice never relies on colour alone. Labels
 * wrap to two lines before they ellipsize. The track is a `selectableGroup` and each segment a radio
 * button, so TalkBack reads "1 of 3, selected".
 */
@Composable
fun <T> PillSegments(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val hellscape = isHellscape()
    val aero = isAero()
    val edge = if (cold) ColdOccultPalette.outline else cs.outline
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .height(IntrinsicSize.Min)
            .heightIn(min = InstrumentSize.control)
            .selectableGroup()
            .clip(ControlShape)
            .then(
                when {
                    cold -> Modifier.background(ColdOccultPalette.void, ControlShape)
                    hellscape -> Modifier.hellscapeChrome(ControlShape)
                    aero -> Modifier.aeroChrome(ControlShape)
                    else -> Modifier
                },
            )
            .border(InstrumentSize.hairline, edge, ControlShape),
    ) {
        options.forEachIndexed { i, o ->
            val on = o == selected
            if (i > 0) Box(Modifier.width(InstrumentSize.hairline).fillMaxHeight().background(edge))
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pressFeedback(interaction)
                    .then(
                        when {
                            !on -> Modifier
                            cold -> Modifier.background(ColdOccultPalette.wine)
                            hellscape -> Modifier.hellscapeChrome(RectangleShape, selected = true)
                            aero -> Modifier.aeroChrome(RectangleShape, selected = true)
                            else -> Modifier.background(cs.secondaryContainer)
                        },
                    )
                    .selectable(on, interaction, null, role = Role.RadioButton) { onSelect(o) }
                    .padding(horizontal = InstrumentSpacing.xs, vertical = InstrumentSpacing.xs),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (cold) label(o).uppercase() else label(o),
                    style = controlLabelStyle(bold = on),
                    color = when {
                        !on -> cs.onSurfaceVariant
                        cold -> ColdOccultPalette.goldPale
                        hellscape || aero -> cs.onSurface
                        else -> cs.onSecondaryContainer
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
        val cold = isColdOccult()
        Column(Modifier.weight(1f)) {
            Text(
                if (cold) title.uppercase() else title,
                style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
        }
        Spacer(Modifier.width(InstrumentSpacing.md))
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
                .border(InstrumentSize.hairline, if (checked) ColdOccultPalette.ember else ColdOccultPalette.outline, shape)
                .padding(horizontal = InstrumentSpacing.sm),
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
            .then(if (checked) Modifier else Modifier.border(InstrumentSize.stroke, cs.outline, CircleShape))
            .padding(horizontal = if (checked) InstrumentSpacing.xs else InstrumentSpacing.sm),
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
    Box(modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(wellColor()).border(InstrumentSize.hairline, cs.outline, CircleShape)) {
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
            .padding(vertical = InstrumentSpacing.xs),
        verticalAlignment = if (expanded) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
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
        Canvas(Modifier.requiredSize(InstrumentSize.iconSm)) {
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
                .padding(horizontal = InstrumentSpacing.lgPlus, vertical = InstrumentSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Local-signal dot (done, on the device); the word "Copied" carries the meaning.
            Box(Modifier.size(8.dp).clip(CircleShape).background(SignalKind.LOCAL.ink()))
            Spacer(Modifier.width(InstrumentSpacing.sm))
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
    Spacer(Modifier.height(InstrumentSpacing.lg))
    Text("Start with", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(InstrumentSpacing.sm))
    PillSegments(listOf(null) + availableEngines, pin, { it?.short ?: "Auto" }, onPin, Modifier.fillMaxWidth())
    if (enabled) {
        Spacer(Modifier.height(InstrumentSpacing.lg))
        Text("Wait for a first reply", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        val options = (FallbackWaits + waitSeconds).distinct().sorted()
        PillSegments(options, waitSeconds, { "$it s" }, onWait, Modifier.fillMaxWidth())
    }
}

/**
 * A choice among many short options (Hex Lab's eight edge shapes): rows of [columns] cells on the shared
 * control base, each at least 48dp tall and a quarter of the row wide, so no option drops under the touch
 * size the way eight segments in one row did (MiniMax MM2-18). One selectable group with radio cells, so
 * TalkBack reads "2 of 8, selected"; the chosen cell takes the selected fill and bold ink.
 */
@Composable
fun <T> ChoiceGrid(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    columns: Int = 4,
) {
    Column(modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
        options.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                row.forEach { o ->
                    val on = o == selected
                    ControlButton(
                        { onSelect(o) },
                        Modifier.weight(1f).heightIn(min = InstrumentSpacing.minTouchTarget).semantics { this.selected = on },
                        style = ControlStyle.OUTLINED, selected = on, role = Role.RadioButton,
                        contentPadding = PaddingValues(InstrumentSpacing.xs),
                    ) { ink ->
                        Text(
                            if (isColdOccult()) label(o).uppercase() else label(o),
                            style = controlLabelStyle(bold = on), color = ink,
                            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * The way from a Settings card to a full page (Connections, Memory, Hex Lab): the card heading, one
 * summary line and one trailing "Open" pill, so every such row looks and acts the same (MiniMax MM2-10).
 * The whole row is the touch target and carries the action for TalkBack; the pill is its visible sign.
 */
@Composable
fun OpenPageRow(title: String, summary: String, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .clickable(role = Role.Button, onClickLabel = "Open $title", onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            CardHeading(title)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Spacer(Modifier.width(InstrumentSpacing.md))
        PillButton("Open", onOpen, Modifier.clearAndSetSemantics {})
    }
}
