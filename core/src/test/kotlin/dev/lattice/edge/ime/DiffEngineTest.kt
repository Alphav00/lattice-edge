package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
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

    /** Bytes the current thread allocates while running [block] (JVM-only measurement). */
    private fun allocatedBy(block: () -> Unit): Long {
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        assumeTrue("thread allocation measurement unsupported", mx.isThreadAllocatedMemorySupported && mx.isThreadAllocatedMemoryEnabled)
        val id = Thread.currentThread().id
        val before = mx.getThreadAllocatedBytes(id)
        block()
        return mx.getThreadAllocatedBytes(id) - before
    }

    // A long selection (2,000 words = ~4,000 tokens each side) must not build the full n*m LCS table:
    // on main that table alone is ~64 MB, and it grows quadratically (10,000 words -> ~1.6 GB, OOM).
    @Test fun long_rewrite_allocates_bounded_memory_and_roundtrips() {
        val old = (0 until 2000).joinToString(" ") { "old$it" }
        val new = (0 until 2000).joinToString(" ") { "new$it" }
        lateinit var spans: List<DiffSpan>
        val bytes = allocatedBy { spans = DiffEngine.diff(old, new) }
        assertTrue("allocated $bytes bytes", bytes < 16L * 1024 * 1024)
        assertEquals(new, DiffEngine.applyNew(spans))
        assertEquals(old, DiffEngine.applyOld(spans))
    }

    @Test fun long_text_with_one_edit_keeps_word_level_spans_with_bounded_memory() {
        val words = (0 until 2000).map { "w$it" }
        val old = words.joinToString(" ")
        val new = words.mapIndexed { i, w -> if (i == 1000) "CHANGED" else w }.joinToString(" ")
        lateinit var spans: List<DiffSpan>
        val bytes = allocatedBy { spans = DiffEngine.diff(old, new) }
        assertTrue("allocated $bytes bytes", bytes < 16L * 1024 * 1024)
        val prefix = words.take(1000).joinToString(" ") + " "
        val suffix = " " + words.drop(1001).joinToString(" ")
        assertEquals(
            listOf(DiffSpan.Equal(prefix), DiffSpan.Delete("w1000"), DiffSpan.Insert("CHANGED"), DiffSpan.Equal(suffix)),
            spans,
        )
    }
}
