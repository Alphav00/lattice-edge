package dev.lattice.edge.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.lattice.edge.model.EngineId

/** Which halo an engine state gets. */
enum class Halo { EMERALD, CYAN, AMBER, CORAL }

fun haloFor(engine: EngineId?, fellBack: Boolean, failed: Boolean): Halo = when {
    failed -> Halo.CORAL
    fellBack || engine == null -> Halo.AMBER
    engine == EngineId.OWUI -> Halo.CYAN
    else -> Halo.EMERALD
}

@Composable
@ReadOnlyComposable
fun Halo.color(): Color = LocalExtendedColors.current.let {
    when (this) { Halo.EMERALD -> it.haloEmerald; Halo.CYAN -> it.haloCyan; Halo.AMBER -> it.haloAmber; Halo.CORAL -> it.haloCoral }
}

/**
 * Token halo-*: "0 0 16px 2px <color>@~0.4". Approximated with a colored ambient/spot shadow
 * (honoured on API 28+) at 8.dp elevation.
 */
@Composable
fun Modifier.halo(halo: Halo, shape: Shape): Modifier {
    val c = halo.color()
    return this.shadow(8.dp, shape, clip = false, ambientColor = c.copy(alpha = 0.42f), spotColor = c.copy(alpha = 0.42f))
}

/**
 * Token bevel-subtle / bevel-glossy: inset top highlight + inset bottom shade, approximated with
 * two vertical gradients drawn over the content.
 */
@Composable
fun Modifier.bevel(glossy: Boolean = false): Modifier {
    val dark = LocalExtendedColors.current.dark
    val hi = if (dark) Color.White.copy(alpha = if (glossy) 0.28f else 0.12f) else Color.White.copy(alpha = if (glossy) 1f else 0.95f)
    val lo = if (dark) Color.Black.copy(alpha = if (glossy) 0.65f else 0.45f) else Color(0xFF006495).copy(alpha = if (glossy) 0.20f else 0.12f)
    return this.drawWithContent {
        drawContent()
        val top = (if (glossy) 2.dp else 1.dp).toPx() * 2
        val bottom = (if (glossy) 5.dp else 3.dp).toPx()
        drawRect(Brush.verticalGradient(listOf(hi, Color.Transparent), startY = 0f, endY = top), size = size.copy(height = top))
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, lo), startY = size.height - bottom, endY = size.height),
            topLeft = Offset(0f, size.height - bottom), size = size.copy(height = bottom),
        )
    }
}

/** Token spring-bounce cubic-bezier(0.34, 1.56, 0.64, 1). */
val SpringBounce = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)

/**
 * Press feedback: scales to 0.96 over 120 ms with the token's overshoot curve and plays a tick.
 * Pass the same [interaction] to the clickable/Button.
 */
@Composable
fun Modifier.pressFeedback(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(pressed) { if (pressed) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(120, easing = SpringBounce), label = "press")
    return this.scale(scale)
}
