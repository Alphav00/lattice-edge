package dev.lattice.edge.ui

import dev.lattice.edge.markdown.ChartSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatChartTest {
    @Test fun numbersLoseTrailingZeros() {
        assertEquals("3", chartNumber(3.0))
        assertEquals("4.5", chartNumber(4.5))
        assertEquals("12345.68", chartNumber(12345.678))
        assertEquals("-2", chartNumber(-2.0))
    }

    @Test fun descriptionListsEveryValue() {
        val s = ChartSpec.parse("""{"type":"bar","title":"Sales","labels":["Q1","Q2"],"series":[{"name":"2025","values":[3,4.5]}]}""")!!
        val d = chartDescription(s)
        assertTrue(d, d.startsWith("bar chart Sales."))
        assertTrue(d, "2025: Q1 3, Q2 4.5" in d)
    }
}
