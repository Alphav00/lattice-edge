package dev.lattice.edge.screen

import dev.lattice.edge.memory.MemoryContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ScreenRedactorTitleTest {
    private fun title(windowTitle: String): ScreenRedaction.Ok {
        val s = ScreenSnapshot(ScreenSource.ACCESSIBILITY, "com.shop.app", "Shop", windowTitle, listOf(ScreenNode("Basket")))
        return ScreenRedactor.redact(s, emptySet(), "dev.lattice.edge") as ScreenRedaction.Ok
    }

    @Test fun card_number_straddling_the_title_cut_is_fully_masked() {
        // The card starts at index 67, so a cut at 80 before masking would keep only 12 digits.
        val r = title("Checkout for your order from the online shop, paying with card no. 4111111111111111")
        val out = r.snapshot.windowTitle!!
        assertFalse(out, out.contains("411111111111"))
        assertEquals("Checkout for your order from the online shop, paying with card no. [number]", out)
        val cloud = ScreenContext.blocks(r.snapshot, true).cloud.text
        assertFalse(cloud, cloud.contains("411111111111"))
    }

    @Test fun short_title_with_a_card_is_masked() =
        assertEquals("Card [number]", title("Card 4111 1111 1111 1111").snapshot.windowTitle)

    @Test fun long_title_without_numbers_is_cut_as_before() {
        val raw = "A very   long window title about gardening, planting tulips and roses in the spring sunshine today"
        val expected = MemoryContext.cut(raw.replace(Regex("\\s+"), " ").trim(), ScreenRedactor.LABEL_MAX_CHARS)
        val out = title(raw).snapshot.windowTitle
        assertEquals(expected, out)
        assertEquals(ScreenRedactor.LABEL_MAX_CHARS, out!!.length)
    }
}
