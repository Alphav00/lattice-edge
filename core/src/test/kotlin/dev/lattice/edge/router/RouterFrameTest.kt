package dev.lattice.edge.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouterFrameTest {
    @Test fun every_engine_sees_the_frame() {
        assertEquals("frame", frameBlockFor("frame"))
    }

    @Test fun a_blank_frame_is_never_attached() {
        assertNull(frameBlockFor(null))
        assertNull(frameBlockFor("  "))
        assertNull(frameBlockFor(""))
    }
}
