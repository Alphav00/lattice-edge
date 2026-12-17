package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ContextPruneTest {
    private fun u(s: String) = ChatMsg(Role.USER, s)
    private fun a(s: String) = ChatMsg(Role.ASSISTANT, s)
    private val sys = ChatMsg(Role.SYSTEM, "system header")
    private val mem = ChatMsg(Role.SYSTEM, "memory block", memory = true)

    /** A vector per group, looked up by the text of the group's first message. */
    private fun vectors(history: List<ChatMsg>, byFirst: Map<String, FloatArray>): (ContextPrune.Group) -> FloatArray? =
        { g -> byFirst[history[g.first].content] }

    private val east = floatArrayOf(1f, 0f)
    private val north = floatArrayOf(0f, 1f)
    private val nearEast = floatArrayOf(0.99f, 0.1f)
    private val west = floatArrayOf(-1f, 0f)

    @Test fun candidates_leave_out_system_the_last_user_message_and_an_orphan_reply() {
        val h = listOf(sys, mem, a("orphan reply"), u("q1"), a("r1"), u("q2"), a("r2"), u("now"))
        val c = ContextPrune.candidates(h)
        assertEquals(listOf(listOf(3, 4), listOf(5, 6)), c.map { it.indices })
    }

    @Test fun no_user_message_means_no_candidates() {
        assertTrue(ContextPrune.candidates(listOf(sys, a("hi"))).isEmpty())
        assertTrue(ContextPrune.candidates(emptyList()).isEmpty())
    }

    @Test fun an_older_near_duplicate_goes_whole_and_the_newest_wording_stays() {
        val h = listOf(sys, u("what is the time zone"), a("Eastern"), u("how do I cook rice"), a("simmer"), u("what is the time zone?"), a("Eastern time"), u("now"))
        val v = vectors(h, mapOf("what is the time zone" to east, "how do I cook rice" to north, "what is the time zone?" to nearEast, "now" to west))
        val r = ContextPrune.dropDuplicates(h, v, duplicateAt = 0.95f)
        assertEquals(1, r.removedGroups)
        assertEquals(2, r.removedMessages)
        assertFalse(r.history.any { it.content == "what is the time zone" })
        assertTrue(r.history.any { it.content == "what is the time zone?" })
        // A reply never stays without its question.
        for ((i, m) in r.history.withIndex()) if (m.role == Role.ASSISTANT) assertEquals(Role.USER, r.history[i - 1].role)
    }

    @Test fun a_group_that_repeats_the_current_question_stays_because_it_holds_the_answer() {
        val h = listOf(u("what is my locker number"), a("214"), u("how do I cook rice"), a("simmer"), u("what is my locker number?"))
        val v = vectors(h, mapOf("what is my locker number" to east, "how do I cook rice" to north, "what is my locker number?" to nearEast))
        val r = ContextPrune.dropDuplicates(h, v, 0.95f)
        assertSame(h, r.history)
        assertTrue(r.history.any { it.content == "214" })
    }

    @Test fun fill_order_ranks_the_group_that_repeats_the_current_question_first() {
        val h = listOf(u("what is my locker number"), a("214"), u("how do I cook rice"), a("simmer"), u("what is my locker number?"))
        val v = vectors(h, mapOf("what is my locker number" to east, "how do I cook rice" to north))
        val order = ContextPrune.fillOrder(h, v, query = nearEast, relevantAt = 0.9f).map { h[it.first].content }
        assertEquals(listOf("what is my locker number", "how do I cook rice"), order)
    }

    @Test fun nothing_is_pruned_without_vectors_and_the_same_list_comes_back() {
        val h = listOf(sys, u("q1"), a("r1"), u("q1"), a("r1"), u("now"))
        val r = ContextPrune.dropDuplicates(h, { null }, 0.9f)
        assertSame(h, r.history)
        assertFalse(r.pruned)
    }

    @Test fun a_group_without_a_vector_is_kept_and_is_not_a_comparison_point() {
        val h = listOf(u("q1"), a("r1"), u("q2"), a("r2"), u("q3"), a("r3"), u("now"))
        // q1 and q3 are identical vectors, but q2 (newer than q1) has none; q3 is kept, so q1 goes.
        val v = vectors(h, mapOf("q1" to east, "q3" to east))
        val r = ContextPrune.dropDuplicates(h, v, 0.9f)
        assertEquals(listOf("q2", "r2", "q3", "r3", "now"), r.history.map { it.content })
    }

    @Test fun a_removed_group_takes_its_tool_result_with_it_and_system_rows_and_the_last_question_stay() {
        val tool = ChatMsg(Role.TOOL, "tool output")
        val h = listOf(sys, mem, u("q1"), tool, a("r1"), u("q1"), a("r1"), u("now"))
        val v = vectors(h, mapOf("q1" to east, "now" to west))
        val r = ContextPrune.dropDuplicates(h, v, 0.9f)
        assertEquals(1, r.removedGroups)
        assertEquals(3, r.removedMessages) // the question, the tool result and the reply
        assertFalse(r.history.contains(tool))
        assertEquals(listOf(sys, mem, u("q1"), a("r1"), u("now")), r.history)
    }

    @Test fun a_tool_result_in_a_group_that_stays_stays() {
        val tool = ChatMsg(Role.TOOL, "tool output")
        val h = listOf(u("q1"), a("calling"), tool, a("done"), u("q2"), a("r2"), u("now"))
        val v = vectors(h, mapOf("q1" to east, "q2" to north, "now" to west))
        val r = ContextPrune.dropDuplicates(h, v, 0.9f)
        assertSame(h, r.history)
        assertTrue(r.history.contains(tool))
    }

    @Test fun the_threshold_must_be_in_range() {
        val h = listOf(u("q"), a("r"), u("now"))
        for (bad in listOf(0f, -0.5f, 1.01f, Float.NaN)) {
            try { ContextPrune.dropDuplicates(h, { null }, bad); fail("accepted $bad") } catch (_: IllegalArgumentException) { }
            try { ContextPrune.fillOrder(h, { null }, null, bad); fail("fillOrder accepted $bad") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun a_group_is_removed_only_when_the_similar_one_is_newer_so_the_latest_always_stays() {
        val h = listOf(u("q1"), a("r1"), u("q2"), a("r2"), u("q3"), a("r3"), u("now"))
        val v = vectors(h, mapOf("q1" to east, "q2" to east, "q3" to east))
        val r = ContextPrune.dropDuplicates(h, v, 0.9f)
        assertEquals(listOf("q3", "r3", "now"), r.history.map { it.content })
    }

    @Test fun fill_order_puts_relevant_groups_first_then_newest_first() {
        val h = listOf(u("old-rice"), a("r"), u("tz"), a("r"), u("weather"), a("r"), u("lunch"), a("r"), u("now"))
        val v = vectors(h, mapOf("old-rice" to north, "tz" to east, "weather" to north, "lunch" to north))
        val order = ContextPrune.fillOrder(h, v, query = east, relevantAt = 0.5f).map { h[it.first].content }
        assertEquals(listOf("tz", "lunch", "weather", "old-rice"), order)
    }

    @Test fun fill_order_without_a_query_is_the_order_the_budget_uses_today() {
        val h = listOf(u("a"), a("r"), u("b"), a("r"), u("c"), a("r"), u("now"))
        val order = ContextPrune.fillOrder(h, { null }, query = null, relevantAt = 0.5f).map { h[it.first].content }
        assertEquals(listOf("c", "b", "a"), order)
    }

    @Test fun group_text_is_cut_to_the_embedding_limit() {
        val h = listOf(u("q " + "x".repeat(700)), a("reply"), u("now"))
        val g = ContextPrune.candidates(h).single()
        assertTrue(ContextPrune.groupText(h, g).length <= dev.lattice.edge.memory.MemorySearch.MAX_TEXT_CHARS)
    }
}
