package dev.lattice.edge.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/*
 * Corner styles: the one edge-shape token of the app. Each theme picks a style; every chip, control,
 * tile and panel takes its shape from [LocalCornerKit], so changing a theme's letter changes the whole
 * app at once. Letters match the wireframes v3 corner strip (plan/ui/wireframes/v3/corner-styles-*.png).
 */
enum class CornerStyle(val letter: Char, val label: String) {
    CUT('A', "HellScape cut"),
    CHAMFER('B', "Full chamfer"),
    NOTCH('C', "Notch"),
    RUNE('D', "Rune"),
    PRISM('E', "Hollow prism"),
    BLADE('F', "Blade"),
    ROUND('G', "Soft round"),
}

/**
 * The shapes of one corner style, smallest to largest, plus the theme's signature finish:
 * [hollowPrimary] draws the primary action hollow (soft fill, accent edge, prism beam) instead of solid;
 * [glow] is the coloured glow behind a strong control (ember in Hellscape, ice in Cold Occult), or null.
 */
@Immutable
data class CornerKit(
    val style: CornerStyle,
    val chip: Shape,
    val control: Shape,
    val tile: Shape,
    val panel: Shape,
    val hollowPrimary: Boolean = false,
    val glow: Color? = null,
)

private fun cut(big: Int, small: Int): Shape =
    CutCornerShape(topStart = big.dp, topEnd = small.dp, bottomEnd = big.dp, bottomStart = small.dp)

/** The shapes for [style]; the theme adds its signature with [CornerKit.copy]. */
fun cornerKit(style: CornerStyle): CornerKit = when (style) {
    CornerStyle.CUT -> CornerKit(style, chip = cut(5, 1), control = cut(9, 2), tile = cut(9, 2), panel = cut(16, 3))
    CornerStyle.CHAMFER -> CornerKit(style, CutCornerShape(4.dp), CutCornerShape(8.dp), CutCornerShape(8.dp), CutCornerShape(12.dp))
    CornerStyle.NOTCH -> CornerKit(style, NotchCornerShape(3.dp), NotchCornerShape(6.dp), NotchCornerShape(6.dp), NotchCornerShape(8.dp))
    CornerStyle.RUNE -> CornerKit(style, ConcaveCornerShape(4.dp), ConcaveCornerShape(8.dp), ConcaveCornerShape(8.dp), ConcaveCornerShape(12.dp))
    CornerStyle.PRISM -> CornerKit(style, RoundedCornerShape(4.dp), RoundedCornerShape(6.dp), RoundedCornerShape(6.dp), RoundedCornerShape(8.dp))
    CornerStyle.BLADE -> CornerKit(
        style,
        CutCornerShape(topStart = 6.dp),
        CutCornerShape(topStart = 12.dp),
        CutCornerShape(topStart = 12.dp),
        CutCornerShape(topStart = 16.dp),
    )
    CornerStyle.ROUND -> CornerKit(style, RoundedCornerShape(6.dp), RoundedCornerShape(percent = 50), RoundedCornerShape(10.dp), RoundedCornerShape(20.dp))
}

/** The corner kit of the active theme. [dev.lattice.edge.ui.theme.LatticeEdgeTheme] provides it. */
val LocalCornerKit = staticCompositionLocalOf { cornerKit(CornerStyle.ROUND) }

/** Square bites out of each corner (style C). */
data class NotchCornerShape(val notch: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val n = minOf(with(density) { notch.toPx() }, size.minDimension / 2f)
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(n, 0f); lineTo(w - n, 0f); lineTo(w - n, n); lineTo(w, n)
            lineTo(w, h - n); lineTo(w - n, h - n); lineTo(w - n, h); lineTo(n, h)
            lineTo(n, h - n); lineTo(0f, h - n); lineTo(0f, n); lineTo(n, n); close()
        }
        return Outline.Generic(path)
    }
}

/** Quarter-circle bites curving into each corner (style D, "rune"). */
data class ConcaveCornerShape(val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = minOf(with(density) { radius.toPx() }, size.minDimension / 2f)
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(r, 0f)
            lineTo(w - r, 0f)
            arcTo(Rect(Offset(w, 0f), r), 180f, -90f, false)
            lineTo(w, h - r)
            arcTo(Rect(Offset(w, h), r), 270f, -90f, false)
            lineTo(r, h)
            arcTo(Rect(Offset(0f, h), r), 0f, -90f, false)
            lineTo(0f, r)
            arcTo(Rect(Offset(0f, 0f), r), 90f, -90f, false)
            close()
        }
        return Outline.Generic(path)
    }
}
