package dev.lattice.edge.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSpecTest {
    private val bar = """{"type":"bar","title":"Sales","labels":["Q1","Q2"],"series":[{"name":"2025","values":[3,4.5]}]}"""

    @Test fun validBar() {
        val s = ChartSpec.parse(bar)!!
        assertEquals(ChartType.BAR, s.type)
        assertEquals("Sales", s.title)
        assertEquals(listOf("Q1", "Q2"), s.labels)
        assertEquals(listOf(3.0, 4.5), s.series.single().values)
    }

    @Test fun typeIsCaseInsensitiveAndSeriesNameDefaults() {
        val s = ChartSpec.parse("""{"type":"LINE","labels":["a"],"series":[{"values":[1]}]}""")!!
        assertEquals(ChartType.LINE, s.type)
        assertNull(s.title)
        assertEquals("Series 1", s.series[0].name)
    }

    @Test fun rejectsBadShapes() {
        for (bad in listOf(
            "not json", "[]", "{}",
            """{"type":"radar","labels":["a"],"series":[{"values":[1]}]}""",
            """{"type":"bar","labels":[],"series":[{"values":[]}]}""",
            """{"type":"bar","labels":["a","b"],"series":[{"values":[1]}]}""",
            """{"type":"bar","labels":["a"],"series":[{"values":["x"]}]}""",
            """{"type":"bar","labels":["a"],"series":[{"values":[null]}]}""",
            """{"type":"bar","labels":["a"],"series":[]}""",
            """{"type":"bar","labels":[["a"]],"series":[{"values":[1]}]}""",
            """{"type":"bar","labels":[null],"series":[{"values":[1]}]}""",
            """{"type":"line","labels":["a","b"],"series":[{"values":[-1e300,1e300]}]}""",
        )) assertNull(bad, ChartSpec.parse(bad))
    }

    @Test fun pieNeedsOneNonNegativeSeriesWithPositiveSum() {
        assertTrue(ChartSpec.parse("""{"type":"pie","labels":["a","b"],"series":[{"values":[1,2]}]}""") != null)
        assertNull(ChartSpec.parse("""{"type":"pie","labels":["a","b"],"series":[{"values":[1,-2]}]}"""))
        assertNull(ChartSpec.parse("""{"type":"pie","labels":["a","b"],"series":[{"values":[0,0]}]}"""))
        assertNull(ChartSpec.parse("""{"type":"pie","labels":["a"],"series":[{"values":[1]},{"values":[2]}]}"""))
    }

    @Test fun capsLabelsSeriesAndSize() {
        val many = (1..51).joinToString(",") { "\"l$it\"" }
        val vals = (1..51).joinToString(",") { "1" }
        assertNull(ChartSpec.parse("""{"type":"bar","labels":[$many],"series":[{"values":[$vals]}]}"""))
        val seven = (1..7).joinToString(",") { """{"values":[1]}""" }
        assertNull(ChartSpec.parse("""{"type":"bar","labels":["a"],"series":[$seven]}"""))
        assertNull(ChartSpec.parse(bar + " ".repeat(9000)))
    }

    @Test fun fenceBecomesChartOnlyWhenClosedAndValid() {
        assertEquals(1, Markdown.parse("```chart\n$bar\n```").filterIsInstance<Block.Chart>().size)
        assertTrue(Markdown.parse("```chart\n$bar").single() is Block.CodeBlock)
        assertTrue(Markdown.parse("```chart\n{oops}\n```").single() is Block.CodeBlock)
        assertTrue(Markdown.parse("```json\n$bar\n```").single() is Block.CodeBlock)
    }
}
