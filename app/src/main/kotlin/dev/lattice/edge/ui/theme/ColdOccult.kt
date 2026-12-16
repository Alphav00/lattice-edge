package dev.lattice.edge.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/*
 * Cold Occult: the cold blue-black console shell, with ember reserved for active signals and the
 * primary action. This file is the single shared effects layer (mirroring Aero.kt and Hellscape.kt)
 * so screens get the same panel, chrome, well, slider and scene finishes from theme tokens only.
 * Every colour comes from [ColdOccultPalette] (docs/design-tokens.json semantic mode cold-occult).
 * The modifiers check [isColdOccult] themselves unless noted; callers gate on it where needed.
 */

val ColdOccultPanelShape: Shape = RoundedCornerShape(6.dp)
val ColdOccultChipShape: Shape = RoundedCornerShape(4.dp)
val ColdOccultTileShape: Shape = CutCornerShape(topStart = 6.dp, topEnd = 2.dp, bottomEnd = 6.dp, bottomStart = 2.dp)

/** Reduced radii: 2 / 4 / 6 / 8dp from small to large. */
val ColdOccultShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(8.dp),
)

@Composable
@ReadOnlyComposable
fun isColdOccult(): Boolean = LocalInstrumentColors.current.coldOccult

/** 1dp hairline bordered panel with the dark vertical gradient fill (panel -> panel bottom). */
@Composable
fun Modifier.coldOccultPanel(
    shape: Shape = ColdOccultPanelShape,
    edge: Color = ColdOccultPalette.hairline,
): Modifier {
    if (!isColdOccult()) return this
    return this
        .clip(shape)
        .background(Brush.verticalGradient(listOf(ColdOccultPalette.panel, ColdOccultPalette.panelBottom)), shape)
        .border(1.dp, edge, shape)
}

/** Panel header strip: subtle gradient cap with the 1dp hairline divider under the header. */
@Composable
fun Modifier.coldOccultPanelHead(): Modifier {
    if (!isColdOccult()) return this
    return this.drawWithCache {
        val hair = 1.dp.toPx()
        val fill = Brush.horizontalGradient(listOf(ColdOccultPalette.panel, ColdOccultPalette.panelBottom))
        onDrawBehind {
            drawRect(fill)
            drawRect(
                color = ColdOccultPalette.hairline,
                topLeft = Offset(0f, size.height - hair),
                size = Size(size.width, hair),
            )
        }
    }
}

/**
 * Chip / button chrome: unselected = dark raised fill with quiet control outline; selected = deep
 * wine fill, pale-gold ink (set by the caller) and an ember edge.
 */
@Composable
fun Modifier.coldOccultChrome(
    shape: Shape = ColdOccultChipShape,
    selected: Boolean = false,
    edgeOverride: Color? = null,
): Modifier {
    if (!isColdOccult()) return this
    val fill = if (selected) ColdOccultPalette.wine else ColdOccultPalette.raised
    val edge = edgeOverride ?: if (selected) ColdOccultPalette.ember else ColdOccultPalette.outline
    return this
        .clip(shape)
        .background(fill, shape)
        .border(1.dp, edge, shape)
}

/** Recessed well / text-field bed: void fill with a control outline (tappable) or hairline (decorative). */
@Composable
fun Modifier.coldOccultWell(
    shape: Shape = ColdOccultChipShape,
    edge: Color = ColdOccultPalette.outline,
): Modifier {
    if (!isColdOccult()) return this
    return this
        .clip(shape)
        .background(ColdOccultPalette.void, shape)
        .border(1.dp, edge, shape)
}

/** Window / dock chrome: vertical console gradient from panel to void. */
@Composable
fun Modifier.coldOccultWindowChrome(
    top: Color = ColdOccultPalette.panel,
    bottom: Color = ColdOccultPalette.void,
): Modifier {
    if (!isColdOccult()) return this
    return this.background(Brush.verticalGradient(listOf(top, bottom)))
}

/** Full-screen console shell: page void with a cold top wash and faint hairline grid. */
@Composable
fun Modifier.coldOccultScene(): Modifier {
    if (!isColdOccult()) return this
    return this.drawWithCache {
        val wash = Brush.radialGradient(
            colors = listOf(ColdOccultPalette.panel, ColdOccultPalette.page, ColdOccultPalette.void),
            center = Offset(size.width * 0.5f, size.height * 0.16f),
            radius = size.height * 0.9f,
        )
        val step = 48.dp.toPx()
        val hair = 1.dp.toPx()
        val grid = ColdOccultPalette.hairline.copy(alpha = 0.22f)
        onDrawBehind {
            drawRect(ColdOccultPalette.page)
            drawRect(wash)
            var x = step
            while (x < size.width) {
                drawRect(grid, Offset(x, 0f), Size(hair, size.height))
                x += step
            }
            var y = step
            while (y < size.height) {
                drawRect(grid, Offset(0f, y), Size(size.width, hair))
                y += step
            }
        }
    }
}

/** Ember glow for the primary action only (and the HexCore core). */
@Composable
fun Modifier.coldOccultPrimaryGlow(shape: Shape): Modifier {
    if (!isColdOccult()) return this
    return this.shadow(
        elevation = 10.dp,
        shape = shape,
        clip = false,
        ambientColor = ColdOccultPalette.ember,
        spotColor = ColdOccultPalette.ember,
    )
}

/**
 * Cold Occult slider: 4dp track, 2dp ember active fill, 10dp square handle, 48dp touch target.
 * Tracks value changes with a pointer drag/tap and exposes progress semantics.
 */
@Composable
fun ColdOccultSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    if (!isColdOccult()) return
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var widthPx by remember { mutableIntStateOf(1) }
    fun valueAt(x: Float): Float {
        val raw = valueRange.start + (x / widthPx.coerceAtLeast(1)).coerceIn(0f, 1f) * span
        if (steps <= 0) return raw.coerceIn(valueRange.start, valueRange.endInclusive)
        val step = span / (steps + 1)
        val snapped = valueRange.start + ((raw - valueRange.start) / step).roundToInt() * step
        return snapped.coerceIn(valueRange.start, valueRange.endInclusive)
    }
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .then(
                if (enabled) {
                    Modifier.pointerInput(valueRange, steps) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            change(valueAt(down.position.x))
                            drag(down.id) { c ->
                                c.consume()
                                change(valueAt(c.position.x))
                            }
                            finished?.invoke()
                        }
                    }
                } else {
                    Modifier
                },
            )
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    value.coerceIn(valueRange.start, valueRange.endInclusive),
                    valueRange,
                    steps,
                )
            },
    ) {
        Canvas(Modifier.fillMaxWidth().height(48.dp)) {
            val centerY = size.height / 2f
            val trackH = 4.dp.toPx()
            val fillH = 2.dp.toPx()
            val thumb = 10.dp.toPx()
            val margin = thumb / 2f
            val trackW = (size.width - margin * 2f).coerceAtLeast(1f)
            val thumbX = margin + trackW * fraction
            val trackCorner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            val handleCorner = CornerRadius(1.dp.toPx(), 1.dp.toPx())
            drawRoundRect(
                color = ColdOccultPalette.raised,
                topLeft = Offset(margin, centerY - trackH / 2f),
                size = Size(trackW, trackH),
                cornerRadius = trackCorner,
            )
            drawRoundRect(
                color = if (enabled) ColdOccultPalette.outline else ColdOccultPalette.outline.copy(alpha = 0.5f),
                topLeft = Offset(margin, centerY - trackH / 2f),
                size = Size(trackW, trackH),
                cornerRadius = trackCorner,
                style = Stroke(width = 1.dp.toPx()),
            )
            if (fraction > 0f) {
                drawRoundRect(
                    color = if (enabled) ColdOccultPalette.ember else ColdOccultPalette.outline,
                    topLeft = Offset(margin, centerY - fillH / 2f),
                    size = Size(trackW * fraction, fillH),
                    cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                )
            }
            if (steps > 0) {
                val tick = ColdOccultPalette.outline.copy(alpha = 0.7f)
                val tw = 1.dp.toPx()
                val th = 4.dp.toPx()
                for (i in 1..steps) {
                    val tx = margin + trackW * (i.toFloat() / (steps + 1))
                    drawRect(tick, Offset(tx - tw / 2f, centerY - th / 2f), Size(tw, th))
                }
            }
            val handleColor = if (enabled) ColdOccultPalette.ember else ColdOccultPalette.outline
            drawRoundRect(
                color = handleColor,
                topLeft = Offset(thumbX - thumb / 2f, centerY - thumb / 2f),
                size = Size(thumb, thumb),
                cornerRadius = handleCorner,
            )
            drawRoundRect(
                color = ColdOccultPalette.goldPale.copy(alpha = if (enabled) 1f else 0.5f),
                topLeft = Offset(thumbX - thumb / 2f, centerY - thumb / 2f),
                size = Size(thumb, thumb),
                cornerRadius = handleCorner,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}
