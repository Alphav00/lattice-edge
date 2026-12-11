package dev.lattice.edge.ime.views

import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.swapPinnedNeighbour
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The pin arrows in the Library drawer and the custom-macro routing on the 12-key macro pad. */
class PinArrowAndGridRoutingTest {
    private val pins = listOf("a", "b", "c")

    @Test fun up_arrow_swaps_with_the_item_above() {
        assertEquals(listOf("a", "c", "b"), swapPinnedNeighbour(pins, "c", PIN_UP))
        assertEquals(listOf("b", "a", "c"), swapPinnedNeighbour(pins, "b", PIN_UP))
    }

    @Test fun down_arrow_swaps_with_the_item_below() {
        assertEquals(listOf("b", "a", "c"), swapPinnedNeighbour(pins, "a", PIN_DOWN))
        assertEquals(listOf("a", "c", "b"), swapPinnedNeighbour(pins, "b", PIN_DOWN))
    }

    @Test fun arrows_at_the_ends_and_unknown_ids_do_nothing() {
        assertNull(swapPinnedNeighbour(pins, "a", PIN_UP))
        assertNull(swapPinnedNeighbour(pins, "c", PIN_DOWN))
        assertNull(swapPinnedNeighbour(pins, "zz", PIN_UP))
        assertNull(swapPinnedNeighbour(emptyList(), "a", PIN_DOWN))
    }

    @Test fun only_single_steps_are_accepted() {
        assertThrows(IllegalArgumentException::class.java) { swapPinnedNeighbour(pins, "a", 2) }
    }

    @Test fun pad_slots_cover_every_built_in_macro_once() {
        assertEquals(Macro.entries.size, MACRO_PAD_SLOTS)
        val slots = Macro.entries.chunked(3).flatMapIndexed { row, keys -> keys.indices.map { col -> macroPadSlotIndex(row, col) } }
        assertEquals((0 until MACRO_PAD_SLOTS).toList(), slots)
    }

    @Test fun macros_route_to_their_slot_and_out_of_range_rows_are_dropped() {
        val routed = macroPadSlots(
            listOf(
                macro("m0", 0),
                macro("m11", 11),
                macro("off", null),
                macro("neg", -1),
                macro("high", 12),
            ),
        )
        assertEquals(setOf(0, 11), routed.keys)
        assertEquals("m0", routed[0]?.id)
        assertEquals("m11", routed[11]?.id)
    }

    private fun macro(id: String, slot: Int?) = CustomMacroEntity(
        id = id,
        name = id,
        fragment = "f",
        gridOrder = 0,
        createdAt = 1L,
        updatedAt = 1L,
        sourceHash = "h",
        gridSlot = slot,
    )
}
