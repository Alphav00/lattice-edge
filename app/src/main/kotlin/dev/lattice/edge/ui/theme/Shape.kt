package dev.lattice.edge.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

// Tactile Instrument (lattice-instrument v1.0.0) — 4dp base grid and crisp rounded geometry.
val InstrumentShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/** Tactile Instrument spacing scale (4dp base unit) and accessibility floors. */
object InstrumentSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val imeGridGap = 6.dp
    val minTouchTarget = 48.dp
}

// Legacy Shape.kt compatibility wrappers retained for Wave 2-3 incremental migration.

@Deprecated("Use InstrumentShapes directly")
@Immutable
data class ControlStyle(val pill: Shape, val outlined: Boolean)

@Suppress("DEPRECATION")
@Deprecated("Use InstrumentShapes")
val RoundControls = ControlStyle(RoundedCornerShape(50), outlined = false)

@Suppress("DEPRECATION")
@Deprecated("Use InstrumentShapes")
val LocalControlStyle = staticCompositionLocalOf { RoundControls }

@Deprecated("Use InstrumentShapes.medium")
val BubbleShape = InstrumentShapes.medium

@Deprecated("Use InstrumentShapes.small")
val ChipShape = InstrumentShapes.small
