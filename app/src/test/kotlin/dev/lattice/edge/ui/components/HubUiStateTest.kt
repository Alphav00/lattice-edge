package dev.lattice.edge.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the Hub UI kit, exercised without Compose. */
class HubUiStateTest {

    @Test
    fun `the arrow keys walk along the strip and wrap around its ends`() {
        assertEquals(1, HubTabSelection.indexAfter(HubTabDirection.NEXT, 0, 4))
        assertEquals(3, HubTabSelection.indexAfter(HubTabDirection.NEXT, 2, 4))
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.NEXT, 3, 4))
        assertEquals(2, HubTabSelection.indexAfter(HubTabDirection.PREVIOUS, 3, 4))
        assertEquals(3, HubTabSelection.indexAfter(HubTabDirection.PREVIOUS, 0, 4))
    }

    @Test
    fun `home and end jump to the ends of the strip`() {
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.FIRST, 2, 4))
        assertEquals(3, HubTabSelection.indexAfter(HubTabDirection.LAST, 0, 4))
    }

    @Test
    fun `a selection outside the strip falls back to a tab inside it`() {
        assertEquals(0, HubTabSelection.normalize(-1, 4))
        assertEquals(3, HubTabSelection.normalize(9, 4))
        assertEquals(2, HubTabSelection.normalize(2, 4))
    }

    @Test
    fun `an empty strip answers zero and has no spoken position`() {
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.NEXT, 0, 0))
        assertEquals(0, HubTabSelection.normalize(0, 0))
        assertEquals("", HubTabSelection.position(0, 0))
    }

    @Test
    fun `every key has nowhere to go on an empty strip`() {
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.FIRST, 0, 0))
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.LAST, 0, 0))
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.PREVIOUS, 0, 0))
    }

    @Test
    fun `a stale index is pulled back inside the strip before it moves`() {
        assertEquals(0, HubTabSelection.indexAfter(HubTabDirection.NEXT, 9, 4))
        assertEquals(2, HubTabSelection.indexAfter(HubTabDirection.PREVIOUS, 9, 4))
        assertEquals(1, HubTabSelection.indexAfter(HubTabDirection.NEXT, -1, 4))
    }

    @Test
    fun `the position of a tab reads as its place in the strip`() {
        assertEquals("2 of 4", HubTabSelection.position(1, 4))
        assertEquals("1 of 4", HubTabSelection.position(-1, 4))
        assertEquals("4 of 4", HubTabSelection.position(9, 4))
    }

    @Test
    fun `a single accordion keeps one section open`() {
        val opened = HubAccordionState().expand("router")
        assertTrue(opened.isExpanded("router"))
        val second = opened.expand("engines")
        assertTrue(second.isExpanded("engines"))
        assertFalse(second.isExpanded("router"))
    }

    @Test
    fun `a multiple accordion keeps every opened section open`() {
        val state = HubAccordionState(mode = HubAccordionMode.MULTIPLE)
            .expand("router")
            .expand("engines")
        assertTrue(state.isExpanded("router"))
        assertTrue(state.isExpanded("engines"))
    }

    @Test
    fun `a section closes without touching the other sections`() {
        val state = HubAccordionState(mode = HubAccordionMode.MULTIPLE)
            .expand("router")
            .expand("engines")
            .collapse("router")
        assertFalse(state.isExpanded("router"))
        assertTrue(state.isExpanded("engines"))
    }

    @Test
    fun `toggle opens a closed section and closes an open one`() {
        val opened = HubAccordionState().toggle("router")
        assertTrue(opened.isExpanded("router"))
        assertFalse(opened.toggle("router").isExpanded("router"))
    }

    @Test
    fun `the state description names the state of the section`() {
        val state = HubAccordionState().expand("router")
        assertEquals("Expanded", state.stateDescription("router"))
        assertEquals("Collapsed", state.stateDescription("engines"))
    }

    @Test
    fun `a toggle in a multiple accordion leaves the other sections open`() {
        val opened = HubAccordionState(mode = HubAccordionMode.MULTIPLE).toggle("router")
        assertTrue(opened.isExpanded("router"))
        val second = opened.toggle("engines")
        assertTrue(second.isExpanded("router"))
        assertTrue(second.isExpanded("engines"))
        val closed = second.toggle("router")
        assertFalse(closed.isExpanded("router"))
        assertTrue(closed.isExpanded("engines"))
    }

    @Test
    fun `an expandable section flips between closed and open`() {
        val closed = HubExpandableState()
        assertFalse(closed.expanded)
        val open = closed.toggled()
        assertTrue(open.expanded)
        assertFalse(open.toggled().expanded)
    }
}
