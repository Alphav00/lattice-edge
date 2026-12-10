package dev.lattice.edge.ui.components

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntSize
import dev.lattice.edge.ui.theme.InstrumentSpacing

/** The numbers the Hub UI kit shares. */
object HubUiTokens {
    /** Minimum height of a tab, an accordion header and an expandable header. */
    val minTouchTarget = InstrumentSpacing.minTouchTarget

    /** How long a section takes to open, in milliseconds. */
    const val EXPAND_DURATION_MS = 240

    /** How long a section takes to close, in milliseconds. */
    const val COLLAPSE_DURATION_MS = 200

    /** How long the fill of a tab takes to change, in milliseconds. */
    const val SELECT_DURATION_MS = 150
}

/**
 * The size animation a section uses when it opens or closes. Under reduced motion the change is
 * instant, because the animation would be the only thing moving on the screen.
 */
fun hubSizeSpec(reducedMotion: Boolean, closing: Boolean = false): FiniteAnimationSpec<IntSize> {
    return tween(durationMillis = hubDurationMs(reducedMotion, closing))
}

/** The fade that runs beside the size change of a section. */
fun hubFadeSpec(reducedMotion: Boolean, closing: Boolean = false): FiniteAnimationSpec<Float> {
    return tween(durationMillis = hubDurationMs(reducedMotion, closing))
}

/** How long a section takes to open or close, in milliseconds. */
private fun hubDurationMs(reducedMotion: Boolean, closing: Boolean): Int {
    val duration = if (closing) HubUiTokens.COLLAPSE_DURATION_MS else HubUiTokens.EXPAND_DURATION_MS
    return if (reducedMotion) 0 else duration
}
