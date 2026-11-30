package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class DiffEngineTest {
    private fun render(spans: List<DiffSpan>) = spans.joinToString("") {
        when (it) { is DiffSpan.Equal -> it.text; is DiffSpan.Delete -> "[-${it.text}-]"; is DiffSpan.Insert -> "{+${it.text}+}" }
    }

    private val fixtures: List<File> =
        File(javaClass.classLoader.getResource("diff")!!.toURI()).listFiles()!!.sortedBy { it.name }

    @Test fun at_least_ten_named_fixtures() { assertTrue(fixtures.size >= 10) }

    @Test fun fixtures_match_expected_spans() {
        for (f in fixtures) {
            val (old, new, expected) = f.readText().split("\n~~~\n")
            val spans = DiffEngine.diff(old, new)
            assertEquals(f.name, expected, render(spans))
            assertEquals(f.name, new, DiffEngine.applyNew(spans))
            assertEquals(f.name, old, DiffEngine.applyOld(spans))
        }
    }

    @Test fun property_random_pairs_roundtrip() {
        val words = listOf("a", "b", "cat", "dog", " ", "  ", "\n", "é", "🍰", ".")
        val r = Random(42)
        repeat(500) {
            val old = (0 until r.nextInt(0, 30)).joinToString("") { words[r.nextInt(words.size)] }
            val new = (0 until r.nextInt(0, 30)).joinToString("") { words[r.nextInt(words.size)] }
            val spans = DiffEngine.diff(old, new)
            assertEquals(new, DiffEngine.applyNew(spans))
            assertEquals(old, DiffEngine.applyOld(spans))
        }
    }
}
