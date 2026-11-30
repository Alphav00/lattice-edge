package dev.lattice.edge.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

// Token corners: xs 4, sm 8, md 14, squircle 26, squircle-lg 36.
// "Squircle" is approximated with circular corners (Compose has no superellipse shape built in).
val LatticeShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

val BubbleShape = RoundedCornerShape(26.dp)
val ChipShape = RoundedCornerShape(18.dp) // corner-squircle-sm
