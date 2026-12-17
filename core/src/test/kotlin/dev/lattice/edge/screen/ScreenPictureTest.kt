package dev.lattice.edge.screen

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPictureTest {
    private fun text(chars: Int, cloud: Boolean = true): ScreenContextBlocks {
        val body = ScreenContext.header("Maps") + "\n- " + "x".repeat(chars)
        val block = ScreenContextBlock(body, 1)
        return ScreenContextBlocks(nano = block, local = block, cloud = if (cloud) block else ScreenContextBlock.EMPTY, cloudAllowed = cloud, source = ScreenSource.ASSIST)
    }

    @Test fun a_picture_turn_never_has_a_cloud_block() {
        val out = ScreenPicture.withPicture(text(40, cloud = true), "Maps", "A map of Lisbon with a blue route.")
        assertFalse(out.cloudAllowed)
        assertTrue(out.cloud.isEmpty)
        assertTrue(out.forEngine(EngineId.OWUI).isEmpty)
    }

    @Test fun the_picture_line_always_fits_whole_within_each_cap() {
        val desc = "A photo of a red bicycle leaning on a wall."
        val out = ScreenPicture.withPicture(text(5_000), "Maps", desc)
        for (b in listOf(out.nano, out.local)) {
            assertTrue(b.text.endsWith(ScreenPicture.LINE_PREFIX + desc))
            assertTrue(b.text.startsWith(ScreenContext.header("Maps")))
        }
        assertTrue(out.nano.text.length <= ScreenContext.NANO_MAX_CHARS)
        assertTrue(out.local.text.length <= ScreenContext.LOCAL_MAX_CHARS)
        assertEquals(2, out.local.nodes)
    }

    @Test fun a_screen_with_no_text_gets_a_picture_only_block() {
        val out = ScreenPicture.withPicture(null, "Camera", "A dog on a beach at sunset.")
        assertEquals(ScreenPicture.header("Camera") + "\n" + ScreenPicture.LINE_PREFIX + "A dog on a beach at sunset.", out.local.text)
        assertEquals(1, out.nano.nodes)
        assertEquals(ScreenSource.ASSIST, out.source)
    }

    @Test fun clean_masks_flattens_cuts_and_drops_blank() {
        assertNull(ScreenPicture.clean(null))
        assertNull(ScreenPicture.clean("  \n "))
        assertEquals("Card 4111 1111 1111 1111 shown".let { ScreenRedactor.redactLine(it, ScreenPicture.MAX_CHARS) }, ScreenPicture.clean("Card 4111 1111 1111 1111\nshown"))
        assertFalse(ScreenPicture.clean("Card 4111 1111 1111 1111 shown")!!.contains("4111 1111 1111 1111"))
        assertTrue(ScreenPicture.clean("y".repeat(2_000))!!.length <= ScreenPicture.MAX_CHARS)
    }
}
