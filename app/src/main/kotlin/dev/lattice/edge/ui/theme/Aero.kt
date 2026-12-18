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
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Aero 2000: the Y2K scene-culture look from the Stitch "Dark Aero" mock-ups (2026-12-09). This file holds
 * what the mock-ups call quality: the 8/2/2/2 bevelled corners, the brushed gunmetal gradients with an inset
 * highlight, the holographic strip on a panel's left edge, the prismatic glimmer at the screen's edges, and a
 * press scale. [aeroPanel] and [PrismaticGlimmer] check the theme themselves; the other modifiers draw what they
 * are asked to, and their callers gate on [isAero], so the Instrument themes are untouched. Animated values are
 * read in the draw phase only, and brushes are built once in drawWithCache.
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

    // Chat glass cards (moved here from ChatScreen so the Aero values live in the theme).
    val deepGunmetal = Color(0xFF0B111A)
    val iceText = Color(0xFFF1F5F9)
    val rose = Color(0xFFFB7185)
    val failTop = Color(0xFF2B1622)
    val failBottom = Color(0xFF1B1018)
}

@Composable
@ReadOnlyComposable
fun isAero(): Boolean = LocalInstrumentColors.current.aero

/**
 * The Prism look (Chi 2026-12-13: "Prism on every dark screen"): the holographic panel edge, the screen-edge
 * glimmer, the thin-film sheen and their shared drift, on Aero 2000 and on Instrument Dark. Gunmetal fills,
 * bevels, chrome and chat glass stay Aero-only ([isAero]).
 */
@Composable
@ReadOnlyComposable
fun isPrism(): Boolean = LocalInstrumentColors.current.let { it.aero || (it.dark && !it.hellscape && !it.coldOccult) }

/**
 * The screen's shared shimmer clock (0..360, one shared animation for every panel and both glimmers), provided
 * by AppFrame. Null outside the Prism themes ([isPrism]), under reduced motion and in screenshots: then
 * everything stands still.
 */
val LocalAeroDrift = staticCompositionLocalOf<State<Float>?> { null }

/**
 * Anodised gunmetal panel: vertical gradient, 1dp metal border whose left edge is aqua, an inset ice highlight
 * down the left, a dark inset line along the bottom, and the holographic edge: a 3dp strip (aqua, ice, violet,
 * emerald) with a soft aqua bloom, drawn over the content so nothing inside can cover it, and a bright sheen
 * that runs down it on the shared [LocalAeroDrift] clock. The panel draws in its own layer and its content in
 * another, so the sheen redraws only the edge. Clips to [shape]. Outside Aero it changes nothing.
 */
@Composable
fun Modifier.aeroPanel(shape: Shape = AeroPanelShape): Modifier {
    if (!isAero()) return this
    val drift = LocalAeroDrift.current
    return this
        // clip is a layer of its own: the edge draws there, and the sheen invalidates only it.
        .clip(shape)
        .drawWithCache {
            val fill = Brush.verticalGradient(listOf(AeroPalette.panelTop, AeroPalette.panelBottom))
            val strip = holoStrip()
            val one = 1.dp.toPx()
            val stripW = 3.dp.toPx()
            val bloomW = 16.dp.toPx()
            val bloom = Brush.horizontalGradient(
                0f to AeroPalette.aqua.copy(alpha = 0.32f), 0.35f to AeroPalette.violet.copy(alpha = 0.10f), 1f to Color.Transparent,
                startX = 0f, endX = bloomW,
            )
            val sheenH = minOf(size.height * 0.45f, 72.dp.toPx())
            val sheen = Brush.verticalGradient(
                0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.95f), 1f to Color.Transparent,
                startY = 0f, endY = sheenH,
            )
            val sheenGlow = Brush.verticalGradient(
                0f to Color.Transparent, 0.5f to AeroPalette.aquaLight.copy(alpha = 0.45f), 1f to Color.Transparent,
                startY = 0f, endY = sheenH,
            )
            onDrawWithContent {
                drawRect(fill)
                drawRect(bloom, size = Size(bloomW, size.height))
                drawContent()
                drawRect(strip, size = Size(stripW, size.height))
                if (drift != null) {
                    // Twice per turn of the shared clock: the sheen enters at the top and leaves at the bottom.
                    val t = ((drift.value * 2f) % 360f) / 360f
                    translate(top = -sheenH + t * (size.height + sheenH)) {
                        drawRect(sheenGlow, size = Size(stripW * 4f, sheenH))
                        drawRect(sheen, size = Size(stripW, sheenH))
                    }
                }
                // Inset highlight beside the strip and a dark inset line at the bottom.
                drawRect(AeroPalette.ice.copy(alpha = 0.28f), topLeft = Offset(stripW, 0f), size = Size(one, size.height))
                drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            }
        }
        .then(Modifier.aeroBorder(AeroPalette.borderPanel, shape, left = AeroPalette.aqua.copy(alpha = 0.55f)))
        // The content's own layer: a sheen frame replays it rather than redrawing it.
        .graphicsLayer()
}

/**
 * The Prism edge for Instrument Dark: the same holographic strip, soft bloom and drifting sheen as [aeroPanel],
 * drawn down the left edge over the content it wraps, with no fill, border or clip of its own. Put it after the
 * caller's clip and fill and before any border, so the strip draws over the border as in [aeroPanel]. In Aero it does nothing, because [aeroPanel] draws the edge there;
 * in light themes it does nothing either. The content gets its own layer, so the sheen redraws only the edge.
 */
@Composable
fun Modifier.prismEdge(): Modifier {
    val colors = LocalInstrumentColors.current
    if (colors.aero || colors.hellscape || !colors.dark) return this
    val drift = LocalAeroDrift.current
    return this
        .drawWithCache {
            val strip = holoStrip()
            val stripW = 3.dp.toPx()
            val bloomW = 16.dp.toPx()
            val bloom = Brush.horizontalGradient(
                0f to AeroPalette.aqua.copy(alpha = 0.18f), 0.35f to AeroPalette.violet.copy(alpha = 0.06f), 1f to Color.Transparent,
                startX = 0f, endX = bloomW,
            )
            val sheenH = minOf(size.height * 0.45f, 72.dp.toPx())
            val sheen = Brush.verticalGradient(
                0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.95f), 1f to Color.Transparent,
                startY = 0f, endY = sheenH,
            )
            val sheenGlow = Brush.verticalGradient(
                0f to Color.Transparent, 0.5f to AeroPalette.aquaLight.copy(alpha = 0.45f), 1f to Color.Transparent,
                startY = 0f, endY = sheenH,
            )
            onDrawWithContent {
                drawRect(bloom, size = Size(bloomW, size.height))
                drawContent()
                drawRect(strip, size = Size(stripW, size.height))
                if (drift != null) {
                    val t = ((drift.value * 2f) % 360f) / 360f
                    translate(top = -sheenH + t * (size.height + sheenH)) {
                        drawRect(sheenGlow, size = Size(stripW * 4f, sheenH))
                        drawRect(sheen, size = Size(stripW, sheenH))
                    }
                }
            }
        }
        .graphicsLayer()
}

/** The holographic strip's spectrum, top to bottom, as the mock-ups' `.panel::before`. */
fun holoStrip(): Brush = Brush.verticalGradient(
    0f to AeroPalette.aqua.copy(alpha = 0.12f),
    0.28f to AeroPalette.aqua,
    0.5f to AeroPalette.ice,
    0.72f to AeroPalette.violet,
    1f to AeroPalette.emerald.copy(alpha = 0.14f),
)

/**
 * The bar across the top of an Aero panel (`.panel__head`): a lighter gunmetal gradient, a metal line under it
 * with a faint aqua inset. Callers put the aqua mono title and the meta inside.
 */
fun Modifier.aeroPanelHead(): Modifier = this.drawWithCache {
    val fill = Brush.verticalGradient(listOf(AeroPalette.headTop, AeroPalette.headBottom))
    val one = 1.dp.toPx()
    onDrawBehind {
        drawRect(fill)
        drawRect(AeroPalette.aqua.copy(alpha = 0.12f), topLeft = Offset(0f, size.height - 2f * one), size = Size(size.width, one))
        drawRect(AeroPalette.borderMetal, topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
    }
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
fun Modifier.aeroWindowChrome(top: Color, bottom: Color): Modifier = this.drawWithCache {
    val fill = Brush.verticalGradient(listOf(top, bottom))
    val one = 1.dp.toPx()
    onDrawBehind {
        drawRect(fill)
        drawRect(Color.White.copy(alpha = 0.08f), size = Size(size.width, one))
    }
}

/** The scene backdrop: a radial wash from [AeroPalette.sceneTop] at the top centre into the gunmetal. */
fun Modifier.aeroScene(): Modifier = this.drawWithCache {
    val wash = Brush.radialGradient(
        0f to AeroPalette.sceneTop,
        0.48f to Color(0xFF111927),
        1f to Color(0xFF0B111A),
        center = Offset(size.width / 2f, 0f),
        radius = maxOf(size.width, size.height) * 1.1f,
    )
    onDrawBehind { drawRect(wash) }
}

private fun Modifier.aeroBorder(color: Color, shape: Shape, left: Color? = null): Modifier =
    this.border(1.dp, color, shape).then(
        if (left == null) Modifier else Modifier.drawBehind { drawRect(left, size = Size(1.dp.toPx(), size.height)) },
    )


/**
 * Slow rotation 0..360 for the orbit rings, or null when off or under reduced motion. Read it only in the
 * draw phase. [periodMs] is one full turn; [reverse] turns the other way.
 */
@Composable
fun rememberSpin(enabled: Boolean, periodMs: Int, reverse: Boolean = false, label: String = "spin"): State<Float>? {
    // H4: Battery Saver holds the rings still (rememberPowerSaveMode is false in previews and goldens).
    val powerSave = rememberPowerSaveMode()
    if (!enabled || rememberReducedMotion() || powerSave) return null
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
 * Prismatic edge glimmer: a 2dp line that runs aqua, ice, violet, emerald along a screen edge and fades into
 * the scene over [height]. [top] draws the line at the top with the fade below (the screen's top edge);
 * otherwise the line is at the top of the box too, with the fade below it, so the box sits on the dock's top
 * edge and never over content. [drift] slides the spectrum sideways (one shared [rememberSpin] for both
 * edges; null = still, as under reduced motion). The brush is built once; the drift is a translate at draw
 * time. Decorative and untouchable: no pointer input, no semantics. Draws nothing outside the Prism themes.
 */
@Composable
fun BoxScope.PrismaticGlimmer(top: Boolean, drift: State<Float>?, height: Dp = if (top) 20.dp else 24.dp) {
    if (!isPrism()) return
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(height)
            // Own layer: the drift redraws only this strip, not the window behind it.
            .graphicsLayer()
            .drawWithCache {
                val stops = if (top) {
                    listOf(AeroPalette.aqua, AeroPalette.ice, AeroPalette.violet, AeroPalette.emerald, AeroPalette.aqua)
                } else {
                    listOf(AeroPalette.emerald, AeroPalette.aqua, AeroPalette.ice, AeroPalette.violet, AeroPalette.emerald)
                }
                val fade = Brush.verticalGradient(0f to AeroPalette.aqua.copy(alpha = 0.22f), 0.45f to AeroPalette.violet.copy(alpha = 0.12f), 1f to Color.Transparent)
                // Twice the width, repeated: translating it by up to one width loops without a seam.
                val spectrum = Brush.horizontalGradient(stops, startX = 0f, endX = size.width, tileMode = TileMode.Repeated)
                val line = 2.dp.toPx()
                onDrawBehind {
                    drawRect(fade)
                    val shift = ((drift?.value ?: 0f) / 360f) * size.width
                    translate(left = -shift) {
                        drawRect(spectrum, topLeft = Offset(0f, 0f), size = Size(size.width * 2f, line))
                    }
                }
            },
    )
}

/**
 * Thin-film holographic sheen (FigCraft audit, Chi 2026-12-11: "holographic, not pride month"): pale, low
 * saturation interference hues (ice, lavender, mint, blush) that drift sideways with [shift] (0..1), laid
 * over a fill rather than replacing it. Use at low alpha; the hue stays pastel at any alpha.
 */
fun thinFilm(width: Float, shift: Float = 0f, alpha: Float = 0.45f): Brush {
    val stops = listOf(
        Color(0xFFDDF6FF), Color(0xFFE6DCFF), Color(0xFFD9F7EC), Color(0xFFFBE3EE), Color(0xFFDDF6FF),
    ).map { it.copy(alpha = alpha) }
    val dx = shift * width
    return Brush.linearGradient(stops, start = Offset(-dx, 0f), end = Offset(width * 2f - dx, width * 0.18f), tileMode = TileMode.Mirror)
}

/**
 * HexCore & CHI-95 Launcher tokens wired to `docs/design-tokens.json` (`components.HexCore` &
 * `components.LauncherIcon`). Excludes rejected Stitch / PR #277 palettes.
 */
object HexCoreTokens {
    val deepGunmetal: Color = AeroPalette.deepGunmetal // #0B111A
    val gunmetal: Color = AeroPalette.panelBottom      // #111927
    val cyan: Color = AeroPalette.aqua                 // #38BDF8
    val violet: Color = AeroPalette.violet             // #C084FC
    val ice: Color = AeroPalette.ice                   // #E0F2FE
    val launcherGold: Color = Color(0xFFE7B54A)        // #E7B54A
}
