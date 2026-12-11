package dev.lattice.edge.ime

import dev.lattice.edge.hash.sha256
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.data.edited
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryEditsTest {
    @Test fun prompt_edit_keeps_identity_pin_and_order() {
        val p = SavedPromptEntity(
            id = "p1", title = "Old", body = "old body", tags = "a", allowCloud = true,
            pinned = true, pinnedOrder = 3, useCount = 7, createdAt = 10, updatedAt = 10,
            lastUsedAt = 20, sourceHash = sha256("old body"),
        )
        val e = p.edited(title = "New", body = "new body", tags = "a,b", now = 99)
        assertEquals(
            p.copy(title = "New", body = "new body", tags = "a,b", updatedAt = 99, sourceHash = sha256("new body")),
            e,
        )
    }

    @Test fun prompt_edit_sets_keep_on_phone_and_new_prompts_allow_open_webui() {
        val p = SavedPromptEntity(id = "p1", title = "T", body = "b", createdAt = 1, updatedAt = 1, sourceHash = sha256("b"))
        // The Library bug: new prompts used to be stored no-cloud with no way to change it.
        assertEquals(true, p.allowCloud)
        assertEquals(false, p.edited("T", "b", "", now = 2, allowCloud = false).allowCloud)
        assertEquals(true, p.copy(allowCloud = false).edited("T", "b", "", now = 2, allowCloud = true).allowCloud)
    }

    @Test fun macro_edit_keeps_identity_grid_order_and_grid_slot() {
        val m = CustomMacroEntity(
            id = "m1", name = "Old", fragment = "old", gridOrder = 4,
            createdAt = 1, updatedAt = 1, sourceHash = sha256("old"), gridSlot = 7,
        )
        val editedMacro = m.edited(name = "New", fragment = "new", now = 50)
        assertEquals(
            m.copy(name = "New", fragment = "new", updatedAt = 50, sourceHash = sha256("new"), gridSlot = 7),
            editedMacro,
        )
        assertEquals(7, editedMacro.gridSlot)

        val unslotted = m.copy(gridSlot = null).edited(name = "New2", fragment = "new2", now = 60)
        assertNull(unslotted.gridSlot)
    }
}
