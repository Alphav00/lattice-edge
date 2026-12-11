package dev.lattice.edge.screen

import dev.lattice.edge.memory.MemoryContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private val longRun = Regex("\\d(?:[ -]?\\d){12,}")

    @Test fun long_digit_runs_straddling_the_title_cut_are_masked() {
        val prefix = "Transfer reference shown on your account page, order total: "
        for (run in listOf("2371807136484381219055", "2371807136-4843812190")) {
            val raw = prefix + run
            // The run starts at index 60 and runs past index 79, so the first 79 kept characters hold 13+ of its digits.
            assertEquals(60, raw.indexOf(run))
            assertTrue(raw.length > ScreenRedactor.LABEL_MAX_CHARS)
            val r = title(raw)
            val out = r.snapshot.windowTitle!!
            assertFalse(out, longRun.containsMatchIn(out))
            assertEquals(prefix + ScreenRedactor.MASK_CARD, out)
            val cloud = ScreenContext.blocks(r.snapshot, true).cloud.text
            assertFalse(cloud, longRun.containsMatchIn(cloud))
        }
    }

    @Test fun node_with_a_long_digit_run_is_masked() {
        val s = ScreenSnapshot(ScreenSource.ACCESSIBILITY, "com.shop.app", "Shop", "Shop", listOf(ScreenNode("Account 2371807136484381219055")))
        val r = ScreenRedactor.redact(s, emptySet(), "dev.lattice.edge") as ScreenRedaction.Ok
        assertEquals("Account ${ScreenRedactor.MASK_CARD}", r.snapshot.nodes.single().text)
    }

    @Test fun very_long_digit_runs_are_masked_without_overflowing_the_stack() {
        for (raw in listOf("1".repeat(200_000), "1 ".repeat(100_000))) {
            val s = ScreenSnapshot(ScreenSource.ACCESSIBILITY, "com.shop.app", "Shop", "Shop", listOf(ScreenNode(raw)))
            val r = ScreenRedactor.redact(s, emptySet(), "dev.lattice.edge") as ScreenRedaction.Ok
            val out = r.snapshot.nodes.single().text
            assertFalse(longRun.containsMatchIn(out))
            assertEquals(ScreenRedactor.MASK_CARD, out)
        }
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
