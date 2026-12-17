package dev.lattice.edge.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

// Tactile Instrument (lattice-instrument v1.0.0) — 4dp base grid and crisp rounded geometry.
val InstrumentShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/**
 * Tactile Instrument spacing scale and accessibility floors.
 *
 * One grid for every layout gap in the app: 2, 4, 8, 12, 16, 20, 24, 32, 40 dp, plus the 48dp touch floor.
 * Padding, spacedBy gaps and Spacer sizes use these names, never raw `N.dp` literals; CI ratchets the
 * remaining literals down (scripts/check_dp_literals.py). Drawing geometry inside Canvas (`.dp.toPx()`)
 * is not layout and is exempt.
 */
object InstrumentSpacing {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val lgPlus = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 40.dp
    val imeGridGap = 6.dp
    val minTouchTarget = 48.dp
}

/** Fixed sizes that are not gaps: strokes and glyph boxes. */
object InstrumentSize {
    /** 1dp hairline border or divider. */
    val hairline = 1.dp
    /** 2dp emphasis stroke (focus ring, selected outline). */
    val stroke = 2.dp
    val iconSm = 16.dp
    val iconMd = 20.dp
    val iconLg = 24.dp
    /** Material 3 two-/three-line list item minimum height. */
    val listItemMin = 72.dp
}
