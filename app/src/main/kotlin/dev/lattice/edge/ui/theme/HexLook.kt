package dev.lattice.edge.ui.theme

import androidx.compose.runtime.Composable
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
 * The tesseract's colours. With nothing chosen in Hex Lab they are the theme's own Hex ([themeHexPalette]):
 * in HellScape exactly the inferno it always drew. A chosen trail colour paints the wake and its embers,
 * a chosen glow paints the ring and sparks.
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
    /** The inner cube and the horizon's bloom (HellScape's blood). */
    val blood: Color = HellscapePalette.blood,
    /** What far-away edges fade into. */
    val back: Color = Color(0xFF4A1210),
    /** The hot white of near edges and the horizon's rim. */
    val hot: Color = Color(0xFFFFF3D6),
    /** The horizon itself: centre, middle and rim of its disc, and its shadow. */
    val hole: Color = Color.Black,
    val holeMid: Color = Color(0xFF0B0506),
    val holeRim: Color = Color(0xFF1A0806),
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

        /** Cold Occult: a frost core in a sky-blue prism, ember sparks only, as the theme keeps ember for live signals. */
        val COLD = HexPalette(
            core = ColdOccultPalette.frost,
            edges = ColdOccultPalette.remote,
            ring = ColdOccultPalette.goldPale,
            spark = ColdOccultPalette.ember,
            trailHalo = ColdOccultPalette.hairline,
            trailHot = ColdOccultPalette.remote,
            ember = ColdOccultPalette.ember,
            blood = ColdOccultPalette.ember,
            back = ColdOccultPalette.panel,
            hot = ColdOccultPalette.frost,
            holeMid = ColdOccultPalette.void,
            holeRim = ColdOccultPalette.panelBottom,
        )

        /** Aero and Instrument Dark: the prism's ice, aqua and violet. */
        val PRISM = HexPalette(
            core = AeroPalette.ice,
            edges = AeroPalette.aqua,
            ring = AeroPalette.violet,
            spark = AeroPalette.emerald,
            trailHalo = AeroPalette.aquaDeeper,
            trailHot = AeroPalette.aquaLight,
            ember = AeroPalette.violet,
            blood = AeroPalette.violet,
            back = AeroPalette.deepGunmetal,
            hot = AeroPalette.ice,
            holeMid = AeroPalette.deepGunmetal,
            holeRim = AeroPalette.sceneTop,
        )

        /** Instrument Light: the same prism in deeper inks, so Hex still reads on a pale page. */
        val LIGHT = HexPalette(
            core = AeroPalette.aquaDeep,
            edges = AeroPalette.aquaDeeper,
            ring = Color(0xFF7C3AED),
            spark = Color(0xFFDB2777),
            trailHalo = Color(0xFFBAE6FD),
            trailHot = Color(0xFF0284C7),
            ember = Color(0xFF7C3AED),
            blood = Color(0xFF7C3AED),
            back = AeroPalette.ice,
            hot = Color(0xFF0C4A6E),
            // On a pale page the horizon is a bright disc, not a black hole.
            hole = Color.White,
            holeMid = Color(0xFFF0F9FF),
            holeRim = AeroPalette.ice,
        )

        fun of(style: HexStyle, base: HexPalette = INFERNO): HexPalette {
            val trail = style.trail?.let { Color(it) }
            val glow = style.glow?.let { Color(it) }
            return HexPalette(
                core = style.core?.let { Color(it) } ?: base.core,
                edges = style.edges?.let { Color(it) } ?: base.edges,
                ring = glow ?: base.ring,
                spark = glow ?: base.spark,
                trailHalo = trail ?: base.trailHalo,
                trailHot = trail ?: base.trailHot,
                ember = trail ?: base.ember,
                blood = base.blood,
                back = base.back,
                hot = base.hot,
                hole = base.hole,
                holeMid = base.holeMid,
                holeRim = base.holeRim,
            )
        }
    }
}

/** The theme's own Hex colours, before any Hex Lab choice: Hex flies in every theme (Chi 2026-12-18). */
@Composable
fun themeHexPalette(): HexPalette {
    val c = LocalInstrumentColors.current
    return when {
        c.hellscape -> HexPalette.INFERNO
        c.coldOccult -> HexPalette.COLD
        c.aero || c.dark -> HexPalette.PRISM
        else -> HexPalette.LIGHT
    }
}
