package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CC.3: block boundaries, what gets summarised, and how summaries come back into a prompt. */
class ContextCompressorTest {
    private fun chat(turns: Int, last: String = "last"): List<ChatMsg> = listOf(ChatMsg(Role.SYSTEM, "sys")) +
        (0 until turns).flatMap { listOf(ChatMsg(Role.USER, "q$it"), ChatMsg(Role.ASSISTANT, "r$it")) } + ChatMsg(Role.USER, last)

    @Test fun blocks_are_full_and_stable_as_the_chat_grows() {
        val c = ContextCompressor()
        val short = c.blocks(chat(13))
        val long = c.blocks(chat(20, "another question"))
        assertEquals(2, short.size)
        assertEquals(3, long.size)
        assertEquals(short.map { it.key }, long.take(2).map { it.key })
        assertEquals("q0", short[0].messages.first().content)
        assertEquals(12, short[0].messages.size)
    }

    @Test fun only_blocks_left_out_completely_and_not_yet_summarised_are_work() {
        val c = ContextCompressor()
        val h = chat(13)
        // The fit kept q5/r5 onwards: block 0 (q0-q5) still has q5, so only nothing... block 0 is partly kept.
        val keptFrom5 = h.filter { it.role == Role.SYSTEM || (it.content.drop(1).toIntOrNull() ?: 99) >= 5 || it.content == "last" }
        assertTrue(c.blocksToSummarise(h, keptFrom5).isEmpty())
        val keptFrom6 = h.filter { it.role == Role.SYSTEM || (it.content.drop(1).toIntOrNull() ?: 99) >= 6 || it.content == "last" }
        val todo = c.blocksToSummarise(h, keptFrom6)
        assertEquals(1, todo.size)
        c.remember(todo[0], "User asked q0 to q5.")
        assertTrue(c.blocksToSummarise(h, keptFrom6).isEmpty())
    }

    @Test fun the_summary_message_is_a_marked_system_block_and_newest_summaries_win_the_cap() {
        val c = ContextCompressor()
        val h = chat(19)
        assertNull(c.summaryMessage(h, 10_000))
        val blocks = c.blocks(h)
        c.remember(blocks[0], "A".repeat(300))
        c.remember(blocks[1], "B".repeat(300))
        c.remember(blocks[2], "C".repeat(300))
        val (all, n) = c.summaryMessage(h, 10_000)!!
        assertEquals(18, n)
        assertTrue(all.summary && all.isContextBlock && all.role == Role.SYSTEM)
        assertTrue(all.content.startsWith(ContextCompressor.SUMMARY_HEADER))
        assertTrue(all.content.indexOf("AAA") < all.content.indexOf("CCC"))
        val (capped, n2) = c.summaryMessage(h, 650)!!
        assertEquals(12, n2)
        assertTrue("CCC" in capped.content && "BBB" in capped.content && "AAA" !in capped.content)
        val placed = c.withSummary(h, all)
        assertEquals("sys", placed[0].content)
        assertTrue(placed[1].summary)
        assertEquals("q0", placed[2].content)
    }

    @Test fun the_prompt_asks_to_keep_facts_and_holds_the_block() {
        val c = ContextCompressor()
        val h = listOf(ChatMsg(Role.SYSTEM, "sys")) + (0 until 6).flatMap {
            listOf(ChatMsg(Role.USER, if (it == 0) "my locker code is 4417" else "q$it"), ChatMsg(Role.ASSISTANT, "r$it"))
        } + ChatMsg(Role.USER, "last")
        val p = ContextCompressor.prompt(c.blocks(h).single())
        assertTrue("codes" in p && "User: my locker code is 4417" in p && "Assistant: r5" in p)
    }

    @Test fun blank_summaries_are_not_stored() {
        val c = ContextCompressor()
        val h = chat(7)
        c.remember(c.blocks(h)[0], "   ")
        assertNull(c.summaryMessage(h, 10_000))
    }
}
