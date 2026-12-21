package dev.lattice.edge.assist

import dev.lattice.edge.assist.AssistSetup.State
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class AssistSetupTest {
    private fun states(rows: List<AssistSetup.Row>) = rows.associate { it.label to it.state }

    @Test
    fun everything_set_and_a_panel_that_opened_is_all_ok() {
        val rows = AssistSetup.rows(true, true, AssistSetup.LONG_PRESS_ASSISTANT, true, true, "01:20:03 shown > assist data > ${AssistSetup.PANEL_OPENED}")
        assertTrue(rows.toString(), rows.all { it.state == State.OK })
    }

    @Test
    fun role_held_but_service_not_started_is_a_problem_not_unknown() {
        assertEquals(State.PROBLEM, states(AssistSetup.rows(true, false, null, null, true, null))["Assistant service"])
        assertEquals(State.UNKNOWN, states(AssistSetup.rows(null, false, null, null, true, null))["Assistant service"])
    }

    @Test
    fun settings_android_hides_are_unknown_never_ok() {
        val s = states(AssistSetup.rows(true, true, null, null, true, null))
        assertEquals(State.UNKNOWN, s["Hold power button"])
        assertEquals(State.UNKNOWN, s["Use screen and app data"])
        assertEquals(State.UNKNOWN, s["Last hold-power attempt"])
    }

    @Test
    fun power_button_set_to_the_power_menu_is_a_problem() {
        assertEquals(State.PROBLEM, states(AssistSetup.rows(true, true, 1, true, true, null))["Hold power button"])
        assertEquals(State.OK, states(AssistSetup.rows(true, true, AssistSetup.LONG_PRESS_VOICE_ASSIST, true, true, null))["Hold power button"])
    }

    @Test
    fun an_attempt_that_never_put_the_panel_on_screen_is_a_problem() {
        val s = states(AssistSetup.rows(true, true, 5, true, true, "01:20:03 shown > panel asked to open"))
        assertEquals(State.PROBLEM, s["Last hold-power attempt"])
    }

    @Test
    fun screen_switch_off_is_a_problem() {
        assertEquals(State.PROBLEM, states(AssistSetup.rows(true, true, 5, true, false, null))["Screen reading in Lattice Edge"])
    }

    @Test
    fun attempt_line_keeps_step_order() {
        assertEquals("01:20:03 shown > assist data", AssistSetup.attemptLine("01:20:03", listOf("shown", "assist data")))
        assertEquals("", AssistSetup.attemptLine("01:20:03", emptyList()))
    }
}
