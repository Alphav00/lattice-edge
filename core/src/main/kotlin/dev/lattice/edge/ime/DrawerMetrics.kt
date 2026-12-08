package dev.lattice.edge.ime

/**
 * Layout arithmetic of the keyboard drawer, in dp at font scale 1.0 (sp equal to dp). The views in
 * `ime/views` in the app module use these numbers for their paddings and line heights, so the cap that
 * [MACRO_DRAWER] gives is the height of the whole Macros tab, tab row and footer row included,
 * when there are no custom macros. With custom macros or a larger font scale the tab scrolls.
 */
object DrawerMetrics {
    // Tab pill: outer margin 2, text line 18, vertical padding 6.
    const val PILL_MARGIN = 2
    const val PILL_LINE = 18
    const val PILL_VPAD = 6
    const val PILL = PILL_LINE + 2 * PILL_VPAD + 2 * PILL_MARGIN

    /** Tab row: padding 4 around one pill. */
    const val TAB_ROW = PILL + 2 * 4

    // Macros tab body.
    const val CONTENT_VPAD = 8
    const val GAP = 8

    /** Preview box: padding 8, three 16 dp mono lines, 4 dp gap, one 16 dp telemetry line. */
    const val PREVIEW = 8 + 3 * 16 + 4 + 16 + 8

    /** Two-line tile: padding 6, code line 16, label line 14, padding 6. */
    const val TILE = 6 + 16 + 14 + 6
    const val TILE_GAP = 4
    val GRID_ROWS: Int = (Macro.entries.size + 2) / 3
    val GRID: Int = GRID_ROWS * TILE + (GRID_ROWS - 1) * TILE_GAP

    /** Footer: 2 dp top padding, then a 36 dp button (padding 8, 20 dp line). */
    const val BUTTON = 8 + 20 + 8
    const val FOOTER = 2 + BUTTON

    /** Content of the Macros tab with no custom macros row. */
    val MACRO_VIEW: Int = CONTENT_VPAD + PREVIEW + GAP + GRID + GAP + FOOTER + CONTENT_VPAD

    /** Smallest drawer cap that shows the whole Macros tab without scrolling. */
    val MACRO_DRAWER: Int = TAB_ROW + MACRO_VIEW

    /** The cap before the two-line drawer tiles came back. */
    const val LEGACY_MAX = 300

    /**
     * Everything in the keyboard except the drawer: handle 18, refine strip (pill + padding 4) 42,
     * macro pad (4 rows of 48, four 4 dp gaps, Run row 2 + pill) 244, bottom padding 6.
     */
    const val KEYBOARD_CHROME = 18 + (PILL + 2 * 4) + (4 * 48 + 4 * 4 + 2 + PILL) + 6

    /** Largest share of the screen height the keyboard with its drawer should take. */
    const val MAX_SCREEN_PERCENT = 75

    /** Drawer cap for a screen [screenHeightDp] tall: [MACRO_DRAWER], less on short screens, never under [LEGACY_MAX]. */
    fun maxHeightDp(screenHeightDp: Int): Int =
        minOf(MACRO_DRAWER, screenHeightDp * MAX_SCREEN_PERCENT / 100 - KEYBOARD_CHROME).coerceAtLeast(LEGACY_MAX)
}
