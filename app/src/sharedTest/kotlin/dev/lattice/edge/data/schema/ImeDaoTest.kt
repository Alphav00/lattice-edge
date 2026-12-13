package dev.lattice.edge.data.schema

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.ImeDao
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.NeverAiEntity
import dev.lattice.edge.ime.data.SavedPromptEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImeDaoTest {
    private lateinit var db: ImeDatabase
    private lateinit var dao: ImeDao

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ImeDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.dao()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun prompts_pinning_ordering_and_search_order(): Unit = runBlocking {
        val pUnpinned = prompt("p-unpinned", title = "Unpinned", pinned = false, pinnedOrder = 0, lastUsedAt = 500)
        val pPinSecond = prompt("p-pin-2", title = "Second Pin", pinned = true, pinnedOrder = 2, lastUsedAt = 900)
        val pPinFirst = prompt("p-pin-1", title = "First Pin", pinned = true, pinnedOrder = 1, lastUsedAt = 100)

        dao.upsertPrompt(pUnpinned)
        dao.upsertPrompt(pPinSecond)
        dao.upsertPrompt(pPinFirst)

        val initial = dao.searchPrompts("").first()
        assertEquals(listOf("p-pin-1", "p-pin-2", "p-unpinned"), initial.map { it.id })

        dao.setPromptPinnedOrder("p-pin-2", pinnedOrder = 0, at = 1000)
        val reordered = dao.searchPrompts("").first()
        assertEquals(listOf("p-pin-2", "p-pin-1", "p-unpinned"), reordered.map { it.id })

        dao.setPromptPinned("p-pin-2", pinned = false, pinnedOrder = 0, at = 1100)
        val unpinned = dao.promptById("p-pin-2")
        assertNotNull(unpinned)
        assertFalse(unpinned!!.pinned)
        assertEquals(1100L, unpinned.updatedAt)
    }

    @Test
    fun pin_arrows_swap_with_the_neighbour_in_one_transaction(): Unit = runBlocking {
        // p-b and p-c share pinnedOrder 1; the list breaks the tie by lastUsedAt DESC, so it shows a, b, c.
        dao.upsertPrompt(prompt("p-a", title = "A", pinned = true, pinnedOrder = 0, lastUsedAt = 10))
        dao.upsertPrompt(prompt("p-b", title = "B", pinned = true, pinnedOrder = 1, lastUsedAt = 30))
        dao.upsertPrompt(prompt("p-c", title = "C", pinned = true, pinnedOrder = 1, lastUsedAt = 20))
        dao.upsertPrompt(prompt("p-free", title = "Free", pinnedOrder = 0))
        assertEquals(listOf("p-a", "p-b", "p-c", "p-free"), dao.searchPrompts("").first().map { it.id })

        dao.movePinnedPrompt("p-c", delta = -1, at = 4000)
        assertEquals(listOf("p-a", "p-c", "p-b", "p-free"), dao.searchPrompts("").first().map { it.id })
        assertEquals(listOf(0, 1, 2), listOf("p-a", "p-c", "p-b").map { dao.promptById(it)!!.pinnedOrder })

        dao.movePinnedPrompt("p-a", delta = 1, at = 4001)
        assertEquals(listOf("p-c", "p-a", "p-b", "p-free"), dao.searchPrompts("").first().map { it.id })

        // Top item up and bottom item down change nothing.
        dao.movePinnedPrompt("p-c", delta = -1, at = 4002)
        dao.movePinnedPrompt("p-b", delta = 1, at = 4003)
        assertEquals(listOf("p-c", "p-a", "p-b", "p-free"), dao.searchPrompts("").first().map { it.id })
        assertEquals(4001L, dao.promptById("p-b")!!.updatedAt)
        assertFalse(dao.promptById("p-free")!!.pinned)
    }

    @Test
    fun prompts_cloud_toggle_and_delete(): Unit = runBlocking {
        val p = prompt("p-cloud", title = "Cloud Prompt", pinnedOrder = 0, allowCloud = true)
        dao.upsertPrompt(p)

        dao.setPromptAllowCloud("p-cloud", allowCloud = false, at = 2000)
        assertEquals(false, dao.promptById("p-cloud")?.allowCloud)

        dao.deletePrompt("p-cloud")
        assertNull(dao.promptById("p-cloud"))
    }

    @Test
    fun custom_macros_slot_assignment_reordering_and_deletion(): Unit = runBlocking {
        val m1 = macro("m-1", name = "One", gridOrder = 0, gridSlot = 0)
        val m2 = macro("m-2", name = "Two", gridOrder = 1, gridSlot = 1)
        val m3 = macro("m-3", name = "Three", gridOrder = 2, gridSlot = null)
        dao.upsertMacro(m1)
        dao.upsertMacro(m2)
        dao.upsertMacro(m3)

        dao.assignMacroSlot("m-3", slot = 0, at = 3000)
        assertEquals(0, dao.macroById("m-3")?.gridSlot)
        assertNull(dao.macroById("m-1")?.gridSlot)

        // Invalid slot out of 0..11 range must be rejected.
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                dao.assignMacroSlot("m-3", slot = 12, at = 3001)
            }
        }

        dao.setMacroGridOrder("m-1", gridOrder = 5, at = 3002)
        val ordered = dao.customMacros().first()
        assertEquals(listOf("m-2", "m-3", "m-1"), ordered.map { it.id })

        dao.deleteMacro("m-2")
        assertNull(dao.macroById("m-2"))
    }

    /**
     * The blocked-apps panel reads this flow. It must be empty-safe, remove exactly one row, and
     * show the new list to a live watcher with no restart. The keyboard collects the same flow.
     */
    @Test
    fun never_ai_list_is_empty_safe_and_a_removal_is_exact_and_live(): Unit = runBlocking {
        assertEquals(emptyList<String>(), dao.neverAiFlow().first())
        assertEquals(emptyList<String>(), dao.neverAi())

        dao.addNeverAi(NeverAiEntity("com.example.a"))
        dao.addNeverAi(NeverAiEntity("com.example.b"))
        dao.addNeverAi(NeverAiEntity("com.example.b")) // a repeated block is still one row
        assertEquals(listOf("com.example.a", "com.example.b"), dao.neverAiFlow().first())

        val seen = mutableListOf<List<String>>()
        val watcher = launch(Dispatchers.IO) { dao.neverAiFlow().collect { seen += it } }
        try {
            awaitList(seen, listOf("com.example.a", "com.example.b"))

            dao.removeNeverAi("com.example.a")
            awaitList(seen, listOf("com.example.b"))

            // A package that is not in the table changes nothing.
            dao.removeNeverAi("com.example.missing")
            awaitList(seen, listOf("com.example.b"))

            dao.removeNeverAi("com.example.b")
            awaitList(seen, emptyList())
        } finally {
            watcher.cancel()
        }
        assertEquals(emptyList<String>(), dao.neverAi())
    }

    private suspend fun awaitList(seen: MutableList<List<String>>, expected: List<String>) {
        withTimeout(5_000) {
            while (seen.lastOrNull() != expected) delay(10)
        }
    }

    private fun prompt(
        id: String,
        title: String,
        body: String = "Body for $title",
        pinned: Boolean = false,
        pinnedOrder: Int,
        allowCloud: Boolean = true,
        lastUsedAt: Long = 0L,
    ) = SavedPromptEntity(
        id = id,
        title = title,
        body = body,
        tags = "test",
        pinned = pinned,
        pinnedOrder = pinnedOrder,
        allowCloud = allowCloud,
        lastUsedAt = lastUsedAt,
        createdAt = 1L,
        updatedAt = 1L,
        sourceHash = "hash-$id",
    )

    private fun macro(
        id: String,
        name: String,
        gridOrder: Int,
        gridSlot: Int?,
    ) = CustomMacroEntity(
        id = id,
        name = name,
        fragment = "Fragment for $name",
        gridOrder = gridOrder,
        createdAt = 1L,
        updatedAt = 1L,
        sourceHash = "mhash-$id",
        gridSlot = gridSlot,
    )
}
