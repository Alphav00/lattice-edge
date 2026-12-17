package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Gemini finding 2: saving a new, complete Open WebUI connection ends the pause; nothing else does. */
class OwuiResumeOnSaveTest {
    @Test fun only_a_changed_complete_save_while_paused_resumes() {
        for (paused in listOf(true, false)) for (changed in listOf(true, false)) for (complete in listOf(true, false)) {
            assertEquals("paused=$paused changed=$changed complete=$complete",
                paused && changed && complete, resumeOwuiOnSave(paused, changed, complete))
        }
    }

    @Test fun the_chat_note_points_at_the_switch() {
        assertEquals(true, OWUI_PAUSED_NOTE.contains("Settings > Models > Open WebUI"))
    }
}
