package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.chat.ChatMemory
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.tools.ConfirmationBroker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Memory Store read that ChatRepository.send makes before routing (memory into chat), against a
 * real in-memory Room database. Lives in data.schema so CI runs it with the Robolectric tests
 * (`-ProomMigrationTests`); in memory, so it never touches the app's own database on the Pixel.
 */
@RunWith(AndroidJUnit4::class)
class ChatMemoryTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var db: AppDatabase
    private lateinit var store: MemoryStoreRepository
    private lateinit var log: DebugLog
    private lateinit var memory: ChatMemory

    private val base = RouteRequest(listOf(ChatMsg(Role.USER, "what's my name?")))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(targetContext, AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        store = MemoryStoreRepository(db, ConfirmationBroker(allowNonInteractiveBypass = true))
        log = DebugLog()
        memory = ChatMemory(records = { store.list() }, debugLog = log, io = Dispatchers.Unconfined)
    }

    @After fun tearDown() {
        db.close()
    }

    @Test fun switch_off_leaves_the_request_unchanged() = runBlocking<Unit> {
        save("name", "Chi")
        assertSame(base, memory.attach(base, enabled = false))
        assertTrue(log.events.value.isEmpty())
    }

    @Test fun switch_on_sets_both_blocks_and_logs_counts_only() = runBlocking<Unit> {
        save("name", "Chi-NAME-VALUE")
        save("door_code", "SECRET-4321", tags = listOf("local-only"))
        save("hidden", "NOAI-VALUE", tags = listOf("no-ai"))
        save("work_note", "WORK-VALUE", namespace = "work")

        val req = memory.attach(base, enabled = true)
        val blocks = requireNotNull(req.memory)
        assertEquals(base.history, req.history)
        assertEquals(2, blocks.local.used)
        assertTrue("SECRET-4321" in blocks.local.text && "Chi-NAME-VALUE" in blocks.local.text)
        assertEquals(1, blocks.cloud.used)
        assertTrue("Chi-NAME-VALUE" in blocks.cloud.text)
        assertFalse("SECRET-4321" in blocks.cloud.text)
        assertFalse("SECRET-4321" in blocks.forEngine(EngineId.OWUI).text)
        for (text in listOf(blocks.local.text, blocks.cloud.text, blocks.nano.text)) {
            assertFalse("NOAI-VALUE" in text)
            assertFalse("WORK-VALUE" in text)
        }

        val line = log.events.value.single { it.kind == "memory" }
        for (secret in listOf("Chi-NAME-VALUE", "SECRET-4321", "NOAI-VALUE", "WORK-VALUE", "name", "door_code")) {
            assertFalse("debug line holds memory text: ${line.detail}", secret in line.detail)
        }
        assertTrue(line.detail, line.detail.startsWith("local 2"))
    }

    @Test fun search_scores_put_the_matching_record_first_and_get_the_last_user_message() = runBlocking<Unit> {
        save("older", "OLDER-VALUE")
        save("newer", "NEWER-VALUE")
        var asked: String? = null
        val searching = ChatMemory(
            records = { store.list() }, debugLog = log, io = Dispatchers.Unconfined,
            relevance = { all, question, _ ->
                asked = question
                mapOf(all.single { it.key == "older" }.recordId to 0.9f)
            },
        )
        val plain = requireNotNull(memory.attach(base, enabled = true).memory).local.text
        val ranked = requireNotNull(searching.attach(base, enabled = true).memory).local.text
        assertEquals("what's my name?", asked)
        assertTrue(ranked.indexOf("OLDER-VALUE") < ranked.indexOf("NEWER-VALUE"))
        assertEquals(setOf("OLDER-VALUE" in plain, "NEWER-VALUE" in plain), setOf(true))
    }

    @Test fun a_failed_search_keeps_the_plain_order_and_logs_no_text() = runBlocking<Unit> {
        save("older", "OLDER-VALUE")
        save("newer", "NEWER-VALUE")
        val failing = ChatMemory(
            records = { store.list() }, debugLog = log, io = Dispatchers.Unconfined,
            relevance = { _, _, _ -> error("OLDER-VALUE should not be logged") },
        )
        val plain = requireNotNull(memory.attach(base, enabled = true).memory).local.text
        val after = requireNotNull(failing.attach(base, enabled = true).memory).local.text
        assertEquals(plain, after)
        assertTrue(log.events.value.none { "OLDER-VALUE" in it.detail })
        assertTrue(log.events.value.any { it.detail == "search failed: IllegalStateException" })
    }

    @Test fun private_notes_are_masked_for_open_webui_even_with_memory_off() = runBlocking<Unit> {
        val notes = db.noteDao()
        notes.insert(NoteEntity(text = "PRIVATE-NOTE-7731", isPrivate = true))
        notes.insert(NoteEntity(text = "PUBLIC-NOTE-1234"))
        val gone = notes.insert(NoteEntity(text = "DELETED-PRIVATE-NOTE", isPrivate = true))
        notes.softDelete(gone, at = 5L)
        val withNotes = ChatMemory(
            records = { store.list() }, debugLog = log, io = Dispatchers.Unconfined,
            privateNotes = { notes.livePrivateTexts() },
        )

        for (enabled in listOf(false, true)) {
            val blocks = requireNotNull(withNotes.attach(base, enabled).memory)
            assertTrue("PRIVATE-NOTE-7731" in blocks.localOnlyValues)
            assertFalse("PUBLIC-NOTE-1234" in blocks.localOnlyValues)
            assertFalse("DELETED-PRIVATE-NOTE" in blocks.localOnlyValues)
            assertEquals("quoted ${dev.lattice.edge.memory.MemoryContext.REDACTED}", blocks.redact("quoted PRIVATE-NOTE-7731"))
        }
        // Memory off adds no block text; no note text reaches the Debug panel.
        assertTrue(requireNotNull(withNotes.attach(base, enabled = false).memory).local.isEmpty)
        for (e in log.events.value) assertFalse(e.detail, "NOTE" in e.detail)
    }

    @Test fun no_private_notes_and_memory_off_leaves_the_request_unchanged() = runBlocking<Unit> {
        db.noteDao().insert(NoteEntity(text = "PUBLIC-NOTE-1234"))
        val withNotes = ChatMemory(
            records = { store.list() }, io = Dispatchers.Unconfined,
            privateNotes = { db.noteDao().livePrivateTexts() },
        )
        assertSame(base, withNotes.attach(base, enabled = false))
    }

    @Test fun nothing_selected_leaves_the_request_unchanged() = runBlocking<Unit> {
        save("work_note", "WORK-VALUE", namespace = "work")
        val req = memory.attach(base, enabled = true)
        assertNull(req.memory)
        assertSame(base, req)
    }

    private suspend fun save(key: String, value: String, namespace: String = "user", tags: List<String> = emptyList()) {
        val r = store.create(
            MemoryCreateRequest(
                namespace = namespace,
                key = key,
                value = JsonPrimitive(value),
                tags = tags,
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = "chat_memory_test",
                actorRole = "user",
            ),
        )
        check(r is MemoryResult.Success) { "create failed: $r" }
    }
}
