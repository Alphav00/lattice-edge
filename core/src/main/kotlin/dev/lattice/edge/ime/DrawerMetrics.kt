package dev.lattice.edge.ime

/**
 * Layout arithmetic of the keyboard drawer, in dp at font scale 1.0 (sp equal to dp). The views in
 * `ime/views` in the app module use these numbers for their paddings and line heights, so the cap that
 * [MACRO_DRAWER] gives is the height of the whole Macros tab, tab row and footer row included,
 * when there are no custom macros, in the Horus themes; the other themes use natural line heights and are never taller. With custom macros or a larger font scale the tab scrolls.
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

    /** Handle 18 dp. */
    const val HANDLE = 18

    /** Refine strip: one pill plus padding 4 above and below. */
    const val HUD = PILL + 2 * 4

    /** Bottom padding of the keyboard. */
    const val BOTTOM_PAD = 6

    /** Macro pad: four rows of 48, four 4 dp gaps, Run row (2 dp top padding plus one pill). Hidden while the drawer is open. */
    const val PAD = 4 * 48 + 4 * 4 + 2 + PILL

    /** Keyboard except the drawer with the drawer closed: handle, refine strip, macro pad, bottom padding. */
    const val KEYBOARD_CHROME_CLOSED = HANDLE + HUD + PAD + BOTTOM_PAD

    /** Clear and Run row under the refine strip. Always present while the drawer is open, so nothing moves when the macro count changes. */
    const val ACTION_ROW = PILL

    /**
     * Keyboard except the drawer with the drawer open: handle, refine strip, Clear and Run row, bottom padding.
     * The macro pad is hidden then, because the Macros tab shows the same twelve macros. The height guard uses this figure.
     */
    const val KEYBOARD_CHROME = HANDLE + HUD + ACTION_ROW + BOTTOM_PAD

    /** Largest share of the reported screen height the whole keyboard should take on short screens. */
    const val MAX_SCREEN_PERCENT = 80

    /** Undo row under the drawer: one pill. */
    const val UNDO_ROW = PILL

    /** Message line under the drawer: three 12 sp lines (about 16 dp each) plus 2 dp padding above and below. */
    const val MESSAGE_LINE = 3 * 16 + 2 * 2

    /**
     * Drawer cap for a reported screen height of [screenHeightDp] (the IME's configuration excludes
     * system bars, so a tall phone reports a little under its real height). It is the largest value that
     * keeps the keyboard within [MAX_SCREEN_PERCENT] of the height, at most [MACRO_DRAWER], but not under
     * min([LEGACY_MAX], half the height) less [ACTION_ROW], so the handle stays on screen in landscape and the
     * keyboard is no taller than it was before the action row. [undoShown] and [messageShown] reserve the
     * Undo row and the message line, which sit outside [KEYBOARD_CHROME].
     */
    fun maxHeightDp(screenHeightDp: Int, undoShown: Boolean = false, messageShown: Boolean = false): Int {
        val floor = (minOf(LEGACY_MAX, screenHeightDp / 2) - ACTION_ROW).coerceAtLeast(0)
        val chrome = KEYBOARD_CHROME + (if (undoShown) UNDO_ROW else 0) + (if (messageShown) MESSAGE_LINE else 0)
        return minOf(MACRO_DRAWER, screenHeightDp * MAX_SCREEN_PERCENT / 100 - chrome).coerceAtLeast(floor)
    }
}
