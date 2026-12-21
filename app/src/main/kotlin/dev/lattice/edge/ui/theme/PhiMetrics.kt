package dev.lattice.edge.ui.theme

import androidx.compose.ui.unit.dp

/*
 * The Phi board's own measurements (Chi's Agents of Phi board, 19 Dec 2026).
 *
 * The board packs a seven-lane, four-column grid onto a phone, so it needs steps the app's 4dp grid
 * does not have: 3, 5, 6 and 10dp, plus the half steps (1.5dp, 2.5dp) its borders use and the fixed
 * boxes its tiles and cards are built from. The steps the app grid already owns (1, 2, 4, 8 and 12dp)
 * stay on InstrumentSize and InstrumentSpacing, so the board sits on the app grid wherever the app
 * grid has an answer.
 *
 * These are the board's measurements only: they are not shared design tokens, and
 * docs/design-tokens.json and the lab page are untouched.
 */
object PhiSpacing {
    /** 3dp: the tightest gap, between the lines of a seat card. */
    val xs = 3.dp

    /** 5dp: chip, tag and tile padding. */
    val sm = 5.dp

    /** 6dp: the board's grid — the gap between lanes, tiles and chips. */
    val grid = 6.dp

    /** 10dp: card padding, and the gap between the board's panels. */
    val xl = 10.dp
}

/** The Phi board's strokes, corners and fixed boxes. */
object PhiSize {
    /** 1.5dp: the bench and roster card outline. */
    val edgeThin = 1.5.dp

    /** 2.5dp: the ring around the selected tile. */
    val edgeStrong = 2.5.dp

    /** 5dp: chip and tag corners. */
    val cornerChip = 5.dp

    /** 10dp: the lane label and tile corners. */
    val cornerTile = 10.dp

    /** 12dp: the bench and roster card corners. */
    val cornerCard = 12.dp

    /** 16dp: the panel corners. */
    val cornerPanel = 16.dp

    /** 44dp: the state button's minimum height. */
    val rowMin = 44.dp

    /** 56dp: the square tile, and the lane label box. */
    val tile = 56.dp

    /** 62dp: the lane header's indent, so the headings sit over the tiles. */
    val laneIndent = 62.dp

    /** 96dp: the roster card's minimum height. */
    val cardMin = 96.dp
}