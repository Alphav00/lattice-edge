package dev.lattice.edge.ui.theme

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Shapes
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
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * HellScape: the infernal dark theme. Charred cinder surfaces, molten ember primary, sulfur caution,
 * bile local signal, wraith remote signal and blood fault. Panels, tiles and chips cut their corners
 * (asymmetric jagged cuts), panels carry a burning left edge with a drifting heat sheen, and the
 * screen frame has a slow ember glimmer. It is dark only and has its own semantic mode in
 * docs/design-tokens.json (semantic.hellscape).
 */

/** Chip corners: a deep cut top-left and bottom-right, hairline cut on the other two corners. */
val HellscapeChipShape: CornerBasedShape = CutCornerShape(topStart = 5.dp, topEnd = 1.dp, bottomEnd = 5.dp, bottomStart = 1.dp)

/** Tile, button and tab corners. */
val HellscapeTileShape: CornerBasedShape = CutCornerShape(topStart = 9.dp, topEnd = 2.dp, bottomEnd = 9.dp, bottomStart = 2.dp)

/** Panel and sheet corners. */
val HellscapePanelShape: CornerBasedShape = CutCornerShape(topStart = 16.dp, topEnd = 3.dp, bottomEnd = 16.dp, bottomStart = 3.dp)

/** Material 3 shapes for HellScape, so dialogs, fields and every Material component take the jagged cut. */
val HellscapeShapes = Shapes(
    extraSmall = HellscapeChipShape,
    small = HellscapeTileShape,
    medium = CutCornerShape(topStart = 12.dp, topEnd = 2.dp, bottomEnd = 12.dp, bottomStart = 2.dp),
    large = HellscapePanelShape,
    extraLarge = CutCornerShape(topStart = 20.dp, topEnd = 4.dp, bottomEnd = 20.dp, bottomStart = 4.dp),
)

/** HellScape's fixed accents and fills that have no Material slot. */
object HellscapePalette {
    val panelTop = Color(0xFF2E1517)
    val panelBottom = Color(0xFF170A0B)
    val headTop = Color(0xFF3E1A1C)
    val headBottom = Color(0xFF241011)
    val tileTop = Color(0xFF3F1C1E)
    val tileBottom = Color(0xFF261113)
    val dockTop = Color(0xFF2A1214)
    val dockBottom = Color(0xFF100607)
    val borderMetal = Color(0xFF5C2B2A)
    val borderPanel = Color(0xFF7A322C)
    val ember = Color(0xFFFF6B3D)
    val emberDeep = Color(0xFFB93616)
    val emberDeeper = Color(0xFF8A2410)
    val emberLight = Color(0xFFFFB088)
    val sulfur = Color(0xFFFFC857)
    val blood = Color(0xFFFF5C5C)
    val bile = Color(0xFFA3E635)
    val bone = Color(0xFFF7EDE8)
    val scorch = Color(0xFF120A0B)
    val deepCinder = Color(0xFF0B0506)
    val glassTop = Color(0xFF2A1214)
    val glassBottom = Color(0xFF160A0B)
    val failTop = Color(0xFF43161A)
    val failBottom = Color(0xFF220B0D)
    val sceneTop = Color(0xFF40191A)
    val sceneMid = Color(0xFF241011)
    val coreTop = Color(0xFF4A1D1B)
    val coreMid = Color(0xFF241010)
    val codeFont = Color(0xFFFFE7D6)
}

@Composable
@ReadOnlyComposable
fun isHellscape(): Boolean = LocalInstrumentColors.current.hellscape

/** The burning edge strip: sulfur at the top, molten ember through the middle and blood below. */
private fun hellfireStrip(): Brush = Brush.verticalGradient(
    0f to HellscapePalette.sulfur.copy(alpha = 0.25f),
    0.25f to HellscapePalette.ember,
    0.55f to HellscapePalette.blood,
    0.8f to HellscapePalette.ember,
    1f to HellscapePalette.ember.copy(alpha = 0.12f),
)

/**
 * Charred panel: vertical cinder gradient, 1dp heat-dark border with a hot left edge, inset ember
 * highlight and a 3dp burning strip down the left with a soft bloom. A bright heat sheen runs down
 * the strip on the shared [LocalAeroDrift] clock. Clips to [shape]. Outside HellScape it does nothing.
 */
@Composable
fun Modifier.hellscapePanel(shape: Shape = HellscapePanelShape): Modifier {
    if (!isHellscape()) return this
    val drift = LocalAeroDrift.current
    return this
        .clip(shape)
        .drawWithCache {
            val fill = Brush.verticalGradient(listOf(HellscapePalette.panelTop, HellscapePalette.panelBottom))
            val strip = hellfireStrip()
            val one = 1.dp.toPx()
            val stripW = 3.dp.toPx()
            val bloomW = 18.dp.toPx()
            val bloom = Brush.horizontalGradient(
                0f to HellscapePalette.ember.copy(alpha = 0.30f),
                0.35f to HellscapePalette.blood.copy(alpha = 0.10f),
                1f to Color.Transparent,
                startX = 0f,
                endX = bloomW,
            )
            val sheenH = minOf(size.height * 0.45f, 72.dp.toPx())
            val sheen = Brush.verticalGradient(
                0f to Color.Transparent,
                0.5f to HellscapePalette.codeFont.copy(alpha = 0.92f),
                1f to Color.Transparent,
                startY = 0f,
                endY = sheenH,
            )
            val sheenGlow = Brush.verticalGradient(
                0f to Color.Transparent,
                0.5f to HellscapePalette.emberLight.copy(alpha = 0.45f),
                1f to Color.Transparent,
                startY = 0f,
                endY = sheenH,
            )
            onDrawWithContent {
                drawRect(fill)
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
                drawRect(HellscapePalette.emberLight.copy(alpha = 0.22f), topLeft = Offset(stripW, 0f), size = Size(one, size.height))
                drawRect(Color.Black.copy(alpha = 0.60f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            }
        }
        .then(Modifier.hellscapeBorder(HellscapePalette.borderPanel, shape, left = HellscapePalette.ember.copy(alpha = 0.55f)))
        .graphicsLayer()
}

/** The bar across the top of a HellScape panel: a hotter cinder gradient with an ember hairline under it. */
fun Modifier.hellscapePanelHead(): Modifier = this.drawWithCache {
    val fill = Brush.verticalGradient(listOf(HellscapePalette.headTop, HellscapePalette.headBottom))
    val one = 1.dp.toPx()
    onDrawBehind {
        drawRect(fill)
        drawRect(HellscapePalette.ember.copy(alpha = 0.14f), topLeft = Offset(0f, size.height - 2f * one), size = Size(size.width, one))
        drawRect(HellscapePalette.borderMetal, topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
    }
}

/**
 * Scorched metal fill for tiles, buttons and tabs: vertical gradient with a 1dp ember highlight
 * across the top and a dark line along the bottom. [selected] switches to the deep ember gradient
 * with a 2.5dp ember-light edge on the left and a hotter border.
 */
fun Modifier.hellscapeChrome(
    shape: Shape = HellscapeTileShape,
    selected: Boolean = false,
    top: Color = HellscapePalette.tileTop,
    bottom: Color = HellscapePalette.tileBottom,
    border: Color = HellscapePalette.borderMetal,
): Modifier = this
    .clip(shape)
    .drawWithCache {
        val fill = if (selected) {
            Brush.verticalGradient(listOf(HellscapePalette.emberDeep, HellscapePalette.emberDeeper))
        } else {
            Brush.verticalGradient(listOf(top, bottom))
        }
        val one = 1.dp.toPx()
        val leftEdge = 2.5.dp.toPx()
        val highlight = if (selected) HellscapePalette.emberLight.copy(alpha = 0.5f) else HellscapePalette.emberLight.copy(alpha = 0.24f)
        onDrawBehind {
            drawRect(fill)
            drawRect(highlight, size = Size(size.width, one))
            drawRect(Color.Black.copy(alpha = if (selected) 0.35f else 0.55f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            if (selected) drawRect(HellscapePalette.emberLight, size = Size(leftEdge, size.height))
        }
    }
    .then(Modifier.hellscapeBorder(if (selected) HellscapePalette.emberLight.copy(alpha = 0.40f) else border, shape))

/** Window chrome (top bar and dock): the brushed cinder gradient with a hot hairline. */
fun Modifier.hellscapeWindowChrome(top: Color, bottom: Color): Modifier = this.drawWithCache {
    val fill = Brush.verticalGradient(listOf(top, bottom))
    val one = 1.dp.toPx()
    onDrawBehind {
        drawRect(fill)
        drawRect(HellscapePalette.emberLight.copy(alpha = 0.10f), size = Size(size.width, one))
    }
}

/** The scene backdrop: a radial ember wash from [HellscapePalette.sceneTop] at the top centre into cinder. */
fun Modifier.hellscapeScene(): Modifier = this.drawWithCache {
    val wash = Brush.radialGradient(
        0f to HellscapePalette.sceneTop,
        0.48f to HellscapePalette.sceneMid,
        1f to HellscapePalette.scorch,
        center = Offset(size.width / 2f, 0f),
        radius = maxOf(size.width, size.height) * 1.1f,
    )
    onDrawBehind { drawRect(wash) }
}

/**
 * HellScape glass card for chat bubbles, the composer and the telemetry strip: charred vertical
 * gradient, dark heat border, a hot ember-to-sulfur edge strip with a soft bloom on one side and a
 * 1dp ember highlight across the top. Failed cards take the blood-tinted fill and edge.
 */
fun Modifier.hellscapeGlassCard(
    shape: Shape = HellscapePanelShape,
    edgeOnRight: Boolean = false,
    failed: Boolean = false,
): Modifier = this
    .clip(shape)
    .drawWithCache {
        val fill = if (failed) {
            Brush.verticalGradient(listOf(HellscapePalette.failTop, HellscapePalette.failBottom))
        } else {
            Brush.verticalGradient(listOf(HellscapePalette.glassTop, HellscapePalette.glassBottom))
        }
        val edgeGlow = if (failed) {
            Brush.verticalGradient(listOf(HellscapePalette.blood, HellscapePalette.emberDeep))
        } else {
            Brush.verticalGradient(listOf(HellscapePalette.ember, HellscapePalette.sulfur))
        }
        val stripW = 3.dp.toPx()
        val bloomW = 16.dp.toPx()
        val bloom = if (edgeOnRight) {
            Brush.horizontalGradient(
                0f to Color.Transparent,
                0.65f to HellscapePalette.blood.copy(alpha = 0.08f),
                1f to HellscapePalette.ember.copy(alpha = 0.24f),
                startX = size.width - bloomW,
                endX = size.width,
            )
        } else {
            Brush.horizontalGradient(
                0f to HellscapePalette.ember.copy(alpha = 0.26f),
                0.35f to HellscapePalette.blood.copy(alpha = 0.08f),
                1f to Color.Transparent,
                startX = 0f,
                endX = bloomW,
            )
        }
        val one = 1.dp.toPx()
        onDrawBehind {
            drawRect(fill)
            drawRect(
                brush = bloom,
                topLeft = Offset(if (edgeOnRight) size.width - bloomW else 0f, 0f),
                size = Size(bloomW, size.height),
            )
            drawRect(HellscapePalette.emberLight.copy(alpha = 0.16f), size = Size(size.width, one))
            drawRect(HellscapePalette.deepCinder.copy(alpha = 0.75f), topLeft = Offset(0f, size.height - one), size = Size(size.width, one))
            drawRect(
                brush = edgeGlow,
                topLeft = Offset(if (edgeOnRight) size.width - stripW else 0f, 0f),
                size = Size(stripW, size.height),
            )
        }
    }
    .border(1.dp, if (failed) HellscapePalette.blood.copy(alpha = 0.65f) else HellscapePalette.borderMetal, shape)

private fun Modifier.hellscapeBorder(color: Color, shape: Shape, left: Color? = null): Modifier =
    this.border(1.dp, color, shape).then(
        if (left == null) Modifier else Modifier.drawBehind { drawRect(left, size = Size(1.dp.toPx(), size.height)) },
    )

/** Press scale for HellScape tiles: 1.0 -> 1.03 while pressed, applied in graphicsLayer. No scale under reduced motion. */
@Composable
fun Modifier.hellscapePressScale(interaction: InteractionSource): Modifier {
    if (rememberReducedMotion()) return this
    val pressed by interaction.collectIsPressedAsState()
    return this.graphicsLayer {
        val s = if (pressed) 1.03f else 1f
        scaleX = s
        scaleY = s
    }
}

/**
 * Ember edge glimmer: a 2dp line that runs blood, ember, sulfur, ember and blood along a screen edge
 * and fades into the scene. [drift] slides the spectrum sideways on the shared clock (null = still,
 * as under reduced motion). Decorative and untouchable. Draws nothing outside HellScape.
 */
@Composable
fun BoxScope.HellscapeGlimmer(top: Boolean, drift: State<Float>?, height: Dp = if (top) 20.dp else 24.dp) {
    if (!isHellscape()) return
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(height)
            .graphicsLayer()
            .drawWithCache {
                val stops = if (top) {
                    listOf(HellscapePalette.blood, HellscapePalette.ember, HellscapePalette.sulfur, HellscapePalette.ember, HellscapePalette.blood)
                } else {
                    listOf(HellscapePalette.sulfur, HellscapePalette.ember, HellscapePalette.blood, HellscapePalette.ember, HellscapePalette.sulfur)
                }
                val fade = Brush.verticalGradient(
                    0f to HellscapePalette.ember.copy(alpha = 0.20f),
                    0.45f to HellscapePalette.blood.copy(alpha = 0.10f),
                    1f to Color.Transparent,
                )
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
