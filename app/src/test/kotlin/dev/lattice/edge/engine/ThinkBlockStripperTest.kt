package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkBlockStripperTest {
    private fun run(vararg chunks: String): String {
        val s = ThinkBlockStripper()
        return chunks.joinToString("") { s.push(it) } + s.finish()
    }

    @Test fun block_split_across_chunks_is_hidden() {
        assertEquals("Answer: 4", run("<thi", "nk>2+2 is", " 4</th", "ink>\n\nAnswer: 4"))
    }

    @Test fun text_without_blocks_passes_through() {
        assertEquals("a < b <thin air", run("a < b ", "<thin", " air"))
    }

    @Test fun unclosed_block_shows_nothing() {
        assertEquals("ok ", run("ok ", "<think>still thinking"))
    }
}
