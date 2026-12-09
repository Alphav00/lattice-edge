package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.ImeDao
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.MacroPresetEntity
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.sha256
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImeDaoTest {
    private lateinit var db: ImeDatabase
    private lateinit var dao: ImeDao

    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(ctx, ImeDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.dao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun prompt_pin_order_search_and_allowCloud_toggle() = runTest {
        val pUnpinned = prompt("p-unpinned", title = "Unpinned", pinned = false, pinnedOrder = 0, lastUsedAt = 500)
        val pPinSecond = prompt("p-pin-2", title = "Second Pin", pinned = true, pinnedOrder = 2, lastUsedAt = 900)
        val pPinFirst = prompt("p-pin-1", title = "First Pin", pinned = true, pinnedOrder = 1, lastUsedAt = 100)

        dao.upsertPrompt(pUnpinned)
        dao.upsertPrompt(pPinSecond)
        dao.upsertPrompt(pPinFirst)

        val initial = dao.searchPrompts("").first()
        assertEquals(listOf("p-pin-1", "p-pin-2", "p-unpinned"), initial.map { it.id })

        dao.setPromptPinnedOrder("p-pin-2", newPinnedOrder = 0, at = 1000)
        val reordered = dao.searchPrompts("").first()
        assertEquals(listOf("p-pin-2", "p-pin-1", "p-unpinned"), reordered.map { it.id })

        dao.setPromptPinned("p-pin-2", pinned = false, pinnedOrder = 0, at = 1100)
        val unpinned = dao.promptById("p-pin-2")
        assertNotNull(unpinned)
        assertFalse(unpinned!!.pinned)

        dao.setPromptAllowCloud("p-pin-1", allowCloud = false, at = 1200)
        assertFalse(dao.promptById("p-pin-1")!!.allowCloud)
    }

    @Test
    fun macro_preset_crud_and_query() = runTest {
        val presetA = MacroPresetEntity("pr-a", "Audit Pack", "AUDIT,EXTRACT", macroSetVersion = 1)
        val presetB = MacroPresetEntity("pr-b", "Brief Pack", "COMPRESS", macroSetVersion = 1)
        dao.upsertMacroPreset(presetB)
        dao.upsertMacroPreset(presetA)

        val listed = dao.macroPresets().first()
        assertEquals(listOf("pr-a", "pr-b"), listed.map { it.id })
        assertEquals("Brief Pack", dao.macroPresetById("pr-b")?.name)

        dao.deleteMacroPreset("pr-a")
        assertNull(dao.macroPresetById("pr-a"))
        assertEquals(1, dao.macroPresets().first().size)
    }

    @Test
    fun custom_macro_slot_assignment_single_occupant_and_bounds() = runTest {
        val m1 = macro("m1", "Macro 1", gridOrder = 1, gridSlot = null)
        val m2 = macro("m2", "Macro 2", gridOrder = 2, gridSlot = null)
        dao.upsertMacro(m1)
        dao.upsertMacro(m2)

        dao.assignMacroSlot("m1", slot = 4, at = 200)
        assertEquals(4, dao.macroById("m1")?.gridSlot)

        // Assigning slot 4 to m2 clears m1's slot to null.
        dao.assignMacroSlot("m2", slot = 4, at = 300)
        assertNull(dao.macroById("m1")?.gridSlot)
        assertEquals(4, dao.macroById("m2")?.gridSlot)

        // Unassigning clears slot back to null.
        dao.assignMacroSlot("m2", slot = null, at = 400)
        assertNull(dao.macroById("m2")?.gridSlot)

        // Out-of-range slot indices (0..11 valid) are rejected.
        assertThrows(IllegalArgumentException::class.java) {
            runTest { dao.assignMacroSlot("m1", slot = -1, at = 500) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runTest { dao.assignMacroSlot("m1", slot = 12, at = 500) }
        }
    }

    private fun prompt(
        id: String,
        title: String,
        pinned: Boolean,
        pinnedOrder: Int,
        lastUsedAt: Long,
    ) = SavedPromptEntity(
        id = id,
        title = title,
        body = "body-$id",
        pinned = pinned,
        pinnedOrder = pinnedOrder,
        createdAt = 1L,
        updatedAt = 1L,
        lastUsedAt = lastUsedAt,
        sourceHash = sha256("body-$id"),
    )

    private fun macro(
        id: String,
        name: String,
        gridOrder: Int,
        gridSlot: Int?,
    ) = CustomMacroEntity(
        id = id,
        name = name,
        fragment = "fragment-$id",
        gridOrder = gridOrder,
        createdAt = 1L,
        updatedAt = 1L,
        sourceHash = sha256("fragment-$id"),
        gridSlot = gridSlot,
    )
}
