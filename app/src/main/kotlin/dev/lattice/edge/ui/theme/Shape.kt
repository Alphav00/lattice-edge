package dev.lattice.edge.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp

// Olympus Foundry & Peak: strict 0dp sharp geometry across all containers, chips, and bubbles.
val LatticeShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp),
)

/**
 * Shape and border of buttons, tabs and macro tiles. Obsidian and Plaza keep round pills with a soft
 * border; Horus Lighthouse uses square corners with a 1dp ink outline.
 */
@Immutable
data class ControlStyle(val pill: Shape, val outlined: Boolean)

val RoundControls = ControlStyle(RoundedCornerShape(50), outlined = false)
val SquareOutlinedControls = ControlStyle(RectangleShape, outlined = true)

val LocalControlStyle = staticCompositionLocalOf { RoundControls }

val BubbleShape = RectangleShape
val ChipShape = RectangleShape
