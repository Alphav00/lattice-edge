package dev.lattice.edge.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.lattice.edge.data.HexGlow
import dev.lattice.edge.data.HexStyle

/** The Hex Lab style of the theme on screen; the theme provides it, the tesseract and the corner kit read it. */
val LocalHexStyle = staticCompositionLocalOf { HexStyle.DEFAULT }

/** The corner style for a Hex Lab letter, or null for "the theme's own". */
fun cornerStyleOf(letter: Char?): CornerStyle? = CornerStyle.entries.firstOrNull { it.letter == letter }

/**
 * The theme's corner kit after Hex Lab: a chosen letter swaps the shapes (the theme keeps its hollow
 * primary), a chosen glow swaps the glow colour. Nothing chosen = the theme's kit, unchanged.
 */
fun CornerKit.withHexStyle(style: HexStyle, primary: Color): CornerKit {
    val shaped = cornerStyleOf(style.corner)?.let { cornerKit(it).copy(hollowPrimary = hollowPrimary, glow = glow) } ?: this
    return when (style.glowKind) {
        null -> shaped
        HexGlow.NONE -> shaped.copy(glow = null)
        HexGlow.SOFT -> shaped.copy(glow = primary.copy(alpha = 0.55f))
        HexGlow.EMBER -> shaped.copy(glow = HellscapePalette.ember)
        HexGlow.NEON -> shaped.copy(glow = AeroPalette.aqua)
    }
}

/**
 * The tesseract's colours. With nothing chosen in Hex Lab they are exactly the HellScape inferno it
 * always drew; a chosen trail colour paints the wake and its embers, a chosen glow paints the ring and sparks.
 */
@Immutable
data class HexPalette(
    val core: Color,
    val edges: Color,
    val ring: Color,
    val spark: Color,
    val trailHalo: Color,
    val trailHot: Color,
    val ember: Color,
) {
    companion object {
        val INFERNO = HexPalette(
            core = Color(0xFFFFC857),
            edges = Color(0xFFFF6B3D),
            ring = Color(0xFFFFD27A),
            spark = HellscapePalette.sulfur,
            trailHalo = HellscapePalette.emberDeep,
            trailHot = HellscapePalette.sulfur,
            ember = HellscapePalette.ember,
        )

        fun of(style: HexStyle): HexPalette {
            val trail = style.trail?.let { Color(it) }
            val glow = style.glow?.let { Color(it) }
            return HexPalette(
                core = style.core?.let { Color(it) } ?: INFERNO.core,
                edges = style.edges?.let { Color(it) } ?: INFERNO.edges,
                ring = glow ?: INFERNO.ring,
                spark = glow ?: INFERNO.spark,
                trailHalo = trail ?: INFERNO.trailHalo,
                trailHot = trail ?: INFERNO.trailHot,
                ember = trail ?: INFERNO.ember,
            )
        }
    }
}
