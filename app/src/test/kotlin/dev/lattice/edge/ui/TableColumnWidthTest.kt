package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TableColumnWidthTest {
    @Test fun emptyAndShortCellsGetTheMinimum() {
        assertEquals(44, tableColumnWidthDp(0))
        assertEquals(44, tableColumnWidthDp(3))
    }

    @Test fun widthGrowsWithTextThenCaps() {
        assertEquals(76, tableColumnWidthDp(7))
        assertEquals(244, tableColumnWidthDp(28))
        assertEquals(244, tableColumnWidthDp(500))
    }
}
