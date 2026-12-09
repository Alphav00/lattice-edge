package dev.lattice.edge.ui.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Aero 2000: the Y2K scene-culture look from the Stitch "Dark Aero" mock-ups (2026-12-09). This file holds
 * what the mock-ups call quality: the 8/2/2/2 bevelled corners, the brushed gunmetal gradients with an inset
 * highlight, the holographic strip on a panel's left edge, the prismatic glimmer at the screen's edges, and a
 * press scale. Everything here is a no-op unless the theme is Aero ([InstrumentExtendedColors.aero]), so the
 * Instrument themes are untouched. Animated values are read in the draw phase only.
 */

/** Panel / sheet corners: one soft top-left corner, the other three nearly square. */
val AeroPanelShape: Shape = RoundedCornerShape(topStart = 8.dp, topEnd = 2.dp, bottomEnd = 2.dp, bottomStart = 2.dp)

/** Tile, button and tab corners. */
val AeroTileShape: Shape = RoundedCornerShape(topStart = 6.dp, topEnd = 2.dp, bottomEnd = 2.dp, bottomStart = 2.dp)

/** Chip corners. */
val AeroChipShape: Shape = RoundedCornerShape(topStart = 4.dp, topEnd = 1.dp, bottomEnd = 1.dp, bottomStart = 1.dp)

/** The mock-ups' fixed accents that have no Material slot. */
object AeroPalette {
    val panelTop = Color(0xFF192436)
    val panelBottom = Color(0xFF111927)
    val headTop = Color(0xFF22314A)
    val headBottom = Color(0xFF182336)
    val tileTop = Color(0xFF25344D)
    val tileBottom = Color(0xFF162032)
    val chromeTop = Color(0xFF212F46)
    val chromeBottom = Color(0xFF151F30)
    val dockTop = Color(0xFF182336)
    val dockBottom = Color(0xFF0E1522)
    val borderMetal = Color(0xFF2D3F59)
    val borderPanel = Color(0xFF334966)
    val aqua = Color(0xFF38BDF8)
    val aquaDeep = Color(0xFF0369A1)
    val aquaDeeper = Color(0xFF075985)
    val aquaLight = Color(0xFF7DD3FC)
    val ice = Color(0xFFE0F2FE)
    val emerald = Color(0xFF34D399)
    val violet = Color(0xFFC084FC)
    val sceneTop = Color(0xFF17253B)
}

@Composable
@ReadOnlyComposable
fun isAero(): Boolean = LocalInstrumentColors.current.aero

/**
 * Anodised gunmetal panel: vertical gradient, 1dp metal border whose left edge is aqua, an inset ice highlight
 * down the left, a dark inset line along the bottom, and the 3dp holographic strip (aqua, ice, violet, emerald)
 * glowing on the left. Clips to [shape]. Draws nothing special outside Aero (falls back to the flat panel).
 */
@Composable
fun Modifier.aeroPanel(shape: Shape = AeroPanelShape, fallback: Color, fallbackEdge: Color): Modifier {
    if (!isAero()) {
        return this.clip(shape).drawBehind { drawRect(fallback) }.then(Modifier.aeroBorderFallback(fallbackEdge, shape))
    }
    return this
        .clip(shape)
        .drawWithCache {
            val fill = Brush.verticalGradient(listOf(AeroPalette.panelTop, AeroPalette.panelBottom))
            val strip = Brush.verticalGradient(
                0f to AeroPalette.aqua.copy(alpha = 0.12f),
                0.28f to AeroPalette.aqua,
                0.5f to AeroPalette.ice,
                0.72f to AeroPalette.violet,
                1f to AeroPalette.emerald.copy(alpha = 0.14f),
            )
            val one = 1.dp.toPx()
            val stripW = 3.dp.toPx()
            onDrawBehind {
                drawRect(fill)
                // Soft glow behind the strip, then the strip itself.
                drawRect(AeroPalette.aqua.copy(alpha = 0.18f), size = Size(stripW * 4f, size.height))
                drawRect(strip, size = Size(stripW, size.height))
                // Inset highlight beside the strip and a dark inset line at the bottom.
                drawRect(AeroPalette.ice.copy(alpha = 0.28f), topLeft = Offset(stripW, 0f), size = Size(one, size.height))
                drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            }
        }
        .then(Modifier.aeroBorder(AeroPalette.borderPanel, shape, left = AeroPalette.aqua.copy(alpha = 0.55f)))
}

/**
 * Brushed chrome fill for tiles, buttons, tabs and the dock: a two-stop vertical gradient with a 1dp ice
 * highlight across the top and a dark line along the bottom, the mock-ups' "anodised" bevel. [selected]
 * switches to the deep-aqua gradient with a 2.5dp ice edge on the left, as the active tab and primary button.
 */
fun Modifier.aeroChrome(
    shape: Shape = AeroTileShape,
    selected: Boolean = false,
    top: Color = AeroPalette.tileTop,
    bottom: Color = AeroPalette.tileBottom,
    border: Color = AeroPalette.borderMetal,
): Modifier = this
    .clip(shape)
    .drawWithCache {
        val fill = if (selected) {
            Brush.verticalGradient(listOf(AeroPalette.aquaDeep, AeroPalette.aquaDeeper))
        } else {
            Brush.verticalGradient(listOf(top, bottom))
        }
        val one = 1.dp.toPx()
        val leftEdge = 2.5.dp.toPx()
        val highlight = if (selected) AeroPalette.aquaLight.copy(alpha = 0.5f) else AeroPalette.aquaLight.copy(alpha = 0.24f)
        onDrawBehind {
            drawRect(fill)
            drawRect(highlight, size = Size(size.width, one))
            drawRect(Color.Black.copy(alpha = if (selected) 0.35f else 0.55f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            if (selected) drawRect(AeroPalette.ice, size = Size(leftEdge, size.height))
        }
    }
    .then(Modifier.aeroBorder(if (selected) AeroPalette.aquaLight.copy(alpha = 0.35f) else border, shape))

/** Window chrome (top bar and dock): the brushed gunmetal gradient with the metal hairline. */
fun Modifier.aeroWindowChrome(top: Color, bottom: Color): Modifier = this.drawBehind {
    drawRect(Brush.verticalGradient(listOf(top, bottom)))
    drawRect(Color.White.copy(alpha = 0.08f), size = Size(size.width, 1.dp.toPx()))
}

/** The scene backdrop: a radial wash from [AeroPalette.sceneTop] at the top centre into the gunmetal. */
fun Modifier.aeroScene(): Modifier = this.drawBehind {
    drawRect(
        Brush.radialGradient(
            0f to AeroPalette.sceneTop,
            0.48f to Color(0xFF111927),
            1f to Color(0xFF0B111A),
            center = Offset(size.width / 2f, 0f),
            radius = maxOf(size.width, size.height) * 1.1f,
        ),
    )
}

private fun Modifier.aeroBorder(color: Color, shape: Shape, left: Color? = null): Modifier =
    this.border(1.dp, color, shape).then(
        if (left == null) Modifier else Modifier.drawBehind { drawRect(left, size = Size(1.dp.toPx(), size.height)) },
    )

private fun Modifier.aeroBorderFallback(color: Color, shape: Shape): Modifier = this.border(1.dp, color, shape)

/**
 * Slow rotation 0..360 for the orbit rings, or null when off or under reduced motion. Read it only in the
 * draw phase. [periodMs] is one full turn; [reverse] turns the other way.
 */
@Composable
fun rememberSpin(enabled: Boolean, periodMs: Int, reverse: Boolean = false, label: String = "spin"): State<Float>? {
    if (!enabled || rememberReducedMotion()) return null
    val transition = rememberInfiniteTransition(label = label)
    val from = if (reverse) 360f else 0f
    val to = if (reverse) 0f else 360f
    return transition.animateFloat(from, to, infiniteRepeatable(tween(periodMs, easing = LinearEasing), RepeatMode.Restart), label = "deg")
}

/**
 * Press scale for Aero tiles and keys: 1.0 -> 1.04 while pressed (the mock-up's hover scale), applied in
 * graphicsLayer so it never recomposes. No scale under reduced motion.
 */
@Composable
fun Modifier.aeroPressScale(interaction: InteractionSource): Modifier {
    if (rememberReducedMotion()) return this
    val pressed by interaction.collectIsPressedAsState()
    return this.graphicsLayer {
        val s = if (pressed) 1.04f else 1f
        scaleX = s
        scaleY = s
    }
}

/**
 * Prismatic edge glimmer: a 2dp line that runs aqua, ice, violet, emerald across the screen edge, fading into
 * the scene over [height]. [top] puts the fade below the line (screen top); otherwise above (screen bottom,
 * just over the dock). The spectrum drifts slowly sideways unless reduced motion is on. Decorative and
 * untouchable: it takes no pointer input and has no semantics.
 */
@Composable
fun BoxScope.PrismaticGlimmer(top: Boolean, height: Dp = if (top) 20.dp else 24.dp, active: Boolean = true) {
    if (!isAero()) return
    val drift = rememberSpin(enabled = true, periodMs = 14_000, label = if (top) "glimmerTop" else "glimmerBottom")
    Box(
        Modifier
            .align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
            .fillMaxWidth()
            .height(height)
            .graphicsLayer { alpha = if (active) 1f else 0.72f }
            .drawWithCache {
                val stops = if (top) {
                    listOf(AeroPalette.aqua, AeroPalette.ice, AeroPalette.violet, AeroPalette.emerald, AeroPalette.aqua)
                } else {
                    listOf(AeroPalette.emerald, AeroPalette.aqua, AeroPalette.ice, AeroPalette.violet, AeroPalette.emerald)
                }
                val fade = if (top) {
                    Brush.verticalGradient(0f to AeroPalette.aqua.copy(alpha = 0.22f), 0.45f to AeroPalette.violet.copy(alpha = 0.12f), 1f to Color.Transparent)
                } else {
                    Brush.verticalGradient(0f to Color.Transparent, 0.55f to AeroPalette.violet.copy(alpha = 0.13f), 1f to AeroPalette.aqua.copy(alpha = 0.24f))
                }
                val line = 2.dp.toPx()
                onDrawBehind {
                    drawRect(fade)
                    // The spectrum is twice the width and slides by the drift, so it loops without a seam.
                    val shift = ((drift?.value ?: 0f) / 360f) * size.width
                    val spectrum = Brush.horizontalGradient(stops, startX = -size.width + shift, endX = size.width + shift, tileMode = androidx.compose.ui.graphics.TileMode.Repeated)
                    val y = if (top) 0f else size.height - line
                    drawRect(spectrum, topLeft = Offset(0f, y), size = Size(size.width, line))
                }
            },
    )
}
