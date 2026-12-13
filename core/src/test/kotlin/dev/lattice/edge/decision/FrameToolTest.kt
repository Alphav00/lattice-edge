package dev.lattice.edge.decision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameToolTest {
    private val now = 1_700_000_000_000L

    private fun openArgs(cloud: String? = null) = mapOf(
        "action" to "open",
        "goal" to "Choose the route to the station",
        "must" to "arrive by 08:45\nspend at most 10 EUR",
        "options" to "taxi: 24 EUR\nbus: 3 EUR",
        "cloud_ok" to cloud,
    )

    @Test fun open_stores_a_frame() {
        val result = FrameTool.run(openArgs(), null, now)
        assertTrue(result.save)
        val frame = DecisionFrame.decode(result.json)!!
        assertEquals("Choose the route to the station", frame.goal)
        assertEquals(listOf("arrive by 08:45", "spend at most 10 EUR"), frame.constraints)
        assertEquals(listOf("taxi: 24 EUR", "bus: 3 EUR"), frame.options)
        assertFalse(frame.cloudOk)
        assertTrue(result.text, result.text.startsWith("Frame open."))
    }

    @Test fun open_takes_cloud_consent_only_when_it_says_true() {
        assertTrue(DecisionFrame.decode(FrameTool.run(openArgs("true"), null, now).json)!!.cloudOk)
        assertFalse(DecisionFrame.decode(FrameTool.run(openArgs("false"), null, now).json)!!.cloudOk)
        assertFalse(DecisionFrame.decode(FrameTool.run(openArgs(null), null, now).json)!!.cloudOk)
    }

    @Test fun get_returns_the_open_frame_without_saving() {
        val opened = FrameTool.run(openArgs(), null, now).json
        val result = FrameTool.run(mapOf("action" to "get"), opened, now)
        assertFalse(result.save)
        assertTrue(result.text, result.text.contains("Goal: Choose the route"))
        assertTrue(result.text, result.text.contains("Options: taxi"))
    }

    @Test fun close_records_the_outcome() {
        val opened = FrameTool.run(openArgs(), null, now).json
        val result = FrameTool.run(mapOf("action" to "close", "outcome" to "took the bus"), opened, now + 500)
        assertTrue(result.save)
        val frame = DecisionFrame.decode(result.json)!!
        assertEquals("took the bus", frame.outcome)
        assertEquals(now + 500, frame.closedAt)
        assertFalse(frame.isOpen)
        assertTrue(result.text, result.text.contains("took the bus"))
        val later = FrameTool.run(mapOf("action" to "get"), result.json, now + 900)
        assertTrue(later.text, later.text.contains("closed") && later.text.contains("took the bus"))
    }

    @Test fun close_without_a_frame_or_outcome_is_refused() {
        assertFalse(FrameTool.run(mapOf("action" to "close", "outcome" to "bus"), null, now).save)
        val opened = FrameTool.run(openArgs(), null, now).json
        assertFalse(FrameTool.run(mapOf("action" to "close"), opened, now).save)
    }

    @Test fun cloud_consent_can_be_turned_on_and_off() {
        val opened = FrameTool.run(openArgs(), null, now).json
        val on = FrameTool.run(mapOf("action" to "cloud", "cloud_ok" to "true"), opened, now)
        assertTrue(on.save)
        assertTrue(DecisionFrame.decode(on.json)!!.cloudOk)
        val off = FrameTool.run(mapOf("action" to "cloud", "cloud_ok" to "false"), on.json, now)
        assertTrue(off.save)
        assertFalse(DecisionFrame.decode(off.json)!!.cloudOk)
    }

    @Test fun a_blank_goal_is_refused() {
        val result = FrameTool.run(mapOf("action" to "open", "goal" to "  "), null, now)
        assertFalse(result.save)
        assertNull(result.json)
    }

    @Test fun an_unknown_action_lists_the_choices() {
        val result = FrameTool.run(mapOf("action" to "edit"), null, now)
        assertFalse(result.save)
        assertTrue(result.text, result.text.contains("open, close, cloud or get"))
    }
}
