package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouterFrameTest {
    @Test fun local_engines_always_see_the_frame() {
        assertEquals("frame", frameBlockFor(EngineId.NANO, "frame", false))
        assertEquals("frame", frameBlockFor(EngineId.GEMMA, "frame", false))
        assertEquals("frame", frameBlockFor(EngineId.GGUF, "frame", false))
    }

    @Test fun open_webui_needs_consent() {
        assertNull(frameBlockFor(EngineId.OWUI, "frame", false))
        assertEquals("frame", frameBlockFor(EngineId.OWUI, "frame", true))
    }

    @Test fun a_blank_frame_is_never_attached() {
        assertNull(frameBlockFor(EngineId.GEMMA, null, true))
        assertNull(frameBlockFor(EngineId.GEMMA, "  ", true))
        assertNull(frameBlockFor(EngineId.OWUI, "", false))
    }
}
