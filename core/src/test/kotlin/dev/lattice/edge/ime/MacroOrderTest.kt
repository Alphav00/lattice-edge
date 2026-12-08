package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroOrderTest {
    @Test fun empty_set_has_no_positions() {
        assertTrue(MacroOrder.positions(emptySet()).isEmpty())
        assertNull(MacroOrder.positionOf(emptySet(), Macro.AUDIT))
    }

    @Test fun positions_follow_grid_order_not_tap_order() {
        val tapAuditFirst = PromptBuilder.toggle(PromptBuilder.toggle(emptySet(), Macro.AUDIT), Macro.DECONSTRUCT)
        val tapDeconFirst = PromptBuilder.toggle(PromptBuilder.toggle(emptySet(), Macro.DECONSTRUCT), Macro.AUDIT)
        assertEquals(MacroOrder.positions(tapAuditFirst), MacroOrder.positions(tapDeconFirst))
        assertEquals(1, MacroOrder.positionOf(tapAuditFirst, Macro.DECONSTRUCT))
        assertEquals(2, MacroOrder.positionOf(tapAuditFirst, Macro.AUDIT))
    }

    @Test fun positions_are_dense_and_one_based() {
        val active = setOf(Macro.THINK_THEN_LOCK, Macro.EXTRACT, Macro.RUNBOOK)
        assertEquals(
            mapOf(Macro.EXTRACT to 1, Macro.RUNBOOK to 2, Macro.THINK_THEN_LOCK to 3),
            MacroOrder.positions(active),
        )
        assertNull(MacroOrder.positionOf(active, Macro.AUDIT))
    }

    @Test fun positions_match_the_order_fragments_are_composed() {
        val active = Macro.entries.toSet() - Macro.YAML_SPEC
        val system = PromptBuilder.system(PromptBuilder.Spec(macros = active))
        val byPosition = MacroOrder.positions(active).entries.sortedBy { it.value }.map { it.key }
        val byText = byPosition.sortedBy { system.indexOf(it.fragment) }
        assertEquals(byText, byPosition)
    }

    @Test fun table_yaml_swap_keeps_single_slot() {
        val s = PromptBuilder.toggle(PromptBuilder.toggle(emptySet(), Macro.TABLE), Macro.YAML_SPEC)
        assertEquals(mapOf(Macro.YAML_SPEC to 1), MacroOrder.positions(s))
    }

    @Test fun describe_inactive() {
        assertEquals("Audit, ;aud, not selected", MacroOrder.describe(";aud", "Audit", false, null, 0))
    }

    @Test fun describe_single_active_omits_order() {
        assertEquals("Audit, ;aud, selected", MacroOrder.describe(";aud", "Audit", true, 1, 1))
    }

    @Test fun describe_multiple_active_includes_order() {
        assertEquals(
            "Audit, ;aud, selected, position 2 of 3",
            MacroOrder.describe(";aud", "Audit", true, 2, 3),
        )
    }

    @Test fun describe_ignores_stale_position_when_not_selected() {
        assertEquals("Audit, ;aud, not selected", MacroOrder.describe(";aud", "Audit", false, 2, 3))
    }
}
