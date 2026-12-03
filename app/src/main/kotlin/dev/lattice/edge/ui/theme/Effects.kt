package dev.lattice.edge.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.lattice.edge.model.EngineId

/** Which border/accent an engine state gets. */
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
 * Olympus Foundry & Peak elevation: flat surface with crisp 1dp border in the token's accent color.
 */
@Composable
fun Modifier.halo(halo: Halo, shape: Shape): Modifier {
    val c = halo.color()
    return this.border(1.dp, c, shape)
}

/**
 * Flat Olympus Foundry surface (zero bevel/glow).
 */
@Composable
fun Modifier.bevel(glossy: Boolean = false): Modifier = this

/** Linear motion curve per Olympus tokens (0ms press duration). */
val SpringBounce = CubicBezierEasing(0f, 0f, 1f, 1f)

/**
 * Press feedback: triggers 12ms haptic click on press with zero scale bounce.
 * Pass the same [interaction] to the clickable/Button.
 */
@Composable
fun Modifier.pressFeedback(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(pressed) { if (pressed) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    return this
}
