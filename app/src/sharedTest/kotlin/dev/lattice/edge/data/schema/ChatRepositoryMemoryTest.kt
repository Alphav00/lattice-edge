package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.chat.ChatMemory
import dev.lattice.edge.chat.ChatRepository
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import dev.lattice.edge.tools.ConfirmationBroker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ChatRepository.send with memory on and off, against a real in-memory Room database, the real
 * SettingsRepository (Robolectric DataStore) and a real Router whose only engine is a fake Open WebUI.
 * Checks the wiring the Router and ChatMemory tests cannot: the switch is honoured, "memory: N" is
 * stored for the engine that answered (not on error rows), no memory text is stored, and a local-only
 * value quoted in an earlier stored reply is masked before Open WebUI while the stored row keeps it.
 * In data.schema so CI runs it with the Robolectric tests (`-ProomMigrationTests`).
 */
@RunWith(AndroidJUnit4::class)
class ChatRepositoryMemoryTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class FakeOwui(var script: List<ChatEvent> = listOf(ChatEvent.Token("hi from OWUI"), ChatEvent.Done)) : ChatEngine {
        override val id = EngineId.OWUI
        var lastHistory: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            lastHistory = history
            script.forEach { emit(it) }
        }
    }

    private lateinit var db: AppDatabase
    private lateinit var store: MemoryStoreRepository
    private lateinit var settings: SettingsRepository
    private lateinit var owui: FakeOwui
    private lateinit var repo: ChatRepository

    @Before fun setUp() {
        assumeOffDevice()
        db = Room.inMemoryDatabaseBuilder(targetContext, AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        store = MemoryStoreRepository(db, ConfirmationBroker(allowNonInteractiveBypass = true))
        settings = SettingsRepository(targetContext)
        owui = FakeOwui()
        // No on-device engine: every turn goes to Open WebUI.
        val router = Router(mapOf(EngineId.OWUI to owui), { true }, emptyList())
        repo = ChatRepository(
            db.messageDao(), db.sessionDao(), router, settings,
            memory = ChatMemory(records = { store.list() }, io = Dispatchers.Unconfined),
        )
        runBlocking {
            save("name", "Chi-NAME-VALUE")
            save("door_code", "SECRET-4321", tags = listOf("Local_Only"))
        }
    }

    @After fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    @Test fun switch_on_owui_gets_the_cloud_block_and_the_row_stores_its_count_only() = runBlocking<Unit> {
        settings.setMemoryInChat(true)
        val session = repo.ensureSession()
        // An earlier on-device reply that quoted the local-only value.
        db.messageDao().insert(
            MessageEntity(role = Role.ASSISTANT.name, content = "Your door code is secret-4321.", engine = EngineId.GEMMA.name, sessionId = session),
        )

        repo.send("what's my name?")

        val mem = owui.lastHistory.single { it.memory }
        assertTrue("Chi-NAME-VALUE" in mem.content)
        assertFalse(owui.lastHistory.toString(), owui.lastHistory.any { it.content.contains("SECRET-4321", ignoreCase = true) })
        assertTrue(owui.lastHistory.any { it.content == "Your door code is ${MemoryContext.REDACTED}." })

        val rows = db.messageDao().observeSession(session).first()
        val reply = rows.last()
        assertEquals(EngineId.OWUI.name, reply.engine)
        assertTrue(reply.routeReason.orEmpty(), reply.routeReason.orEmpty().endsWith("memory: 1"))
        for (row in rows) {
            assertFalse(row.content.contains("Chi-NAME-VALUE"))
            assertFalse(row.routeReason.orEmpty().contains("Chi-NAME-VALUE"))
            assertFalse(row.content.contains(MemoryContext.HEADER))
        }
        // The stored row itself is never rewritten.
        assertTrue(rows.any { it.content == "Your door code is secret-4321." })
    }

    @Test fun switch_off_sends_no_memory() = runBlocking<Unit> {
        settings.setMemoryInChat(false)
        val session = repo.ensureSession()
        repo.send("what's my name?")
        assertTrue(owui.lastHistory.none { it.memory })
        assertFalse(owui.lastHistory.any { "Chi-NAME-VALUE" in it.content })
        val reply = db.messageDao().observeSession(session).first().last()
        assertFalse(reply.routeReason.orEmpty(), reply.routeReason.orEmpty().contains("memory: "))
    }

    @Test fun error_row_has_no_memory_note() = runBlocking<Unit> {
        settings.setMemoryInChat(true)
        owui.script = listOf(ChatEvent.Error("boom"))
        val session = repo.ensureSession()
        repo.send("what's my name?")
        val reply = db.messageDao().observeSession(session).first().last()
        assertTrue(reply.isError)
        assertFalse(reply.routeReason.orEmpty(), reply.routeReason.orEmpty().contains("memory: "))
    }

    /** v7: both rows of a turn carry the Private mode the turn ran under (dreaming leaves them out). */
    @Test fun both_rows_of_a_turn_carry_private_mode() = runBlocking<Unit> {
        settings.setPrivate(true)
        val privateSession = repo.ensureSession()
        repo.send("a private question")
        val privateRows = db.messageDao().observeSession(privateSession).first()
        assertEquals(2, privateRows.size)
        assertTrue(privateRows.all { it.isPrivate })

        settings.setPrivate(false)
        val openSession = repo.newSession()
        repo.send("an ordinary question")
        val openRows = db.messageDao().observeSession(openSession).first()
        assertEquals(2, openRows.size)
        assertTrue(openRows.none { it.isPrivate })
    }

    private suspend fun save(key: String, value: String, tags: List<String> = emptyList()) {
        val r = store.create(
            MemoryCreateRequest(
                namespace = "user",
                key = key,
                value = JsonPrimitive(value),
                tags = tags,
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = "chat_repository_memory_test",
                actorRole = "user",
            ),
        )
        check(r is MemoryResult.Success) { "create failed: $r" }
    }
}
