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
import dev.lattice.edge.dream.DreamLease
import dev.lattice.edge.dream.DreamRefusal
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
import kotlinx.coroutines.Job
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
        /** Runs inside the stream, before the script (to change settings mid-turn or throw). */
        var during: suspend () -> Unit = {}
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            lastHistory = history
            during()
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

    /** PR 215 MINOR 10: a turn that throws still stores an error row with the turn's Private mode. */
    @Test fun a_thrown_engine_error_stores_an_error_row_with_the_turn_private_value() = runBlocking<Unit> {
        settings.setPrivate(false)
        owui.during = { throw IllegalStateException("engine blew up") }
        val session = repo.newSession()
        repo.send("will this fail")
        val rows = db.messageDao().observeSession(session).first()
        assertEquals(2, rows.size)
        assertTrue(rows.last().isError)
        assertTrue(rows.none { it.isPrivate })
    }

    /** PR 215 MINOR 10: Private mode switched on during a turn does not change that turn's rows. */
    @Test fun private_mode_flipped_mid_turn_keeps_the_turn_value() = runBlocking<Unit> {
        settings.setPrivate(false)
        owui.during = { settings.setPrivate(true) }
        val session = repo.newSession()
        repo.send("an ordinary question")
        val rows = db.messageDao().observeSession(session).first()
        assertEquals(2, rows.size)
        assertTrue(rows.none { it.isPrivate })
        assertTrue(settings.snapshot().privateMode)
        settings.setPrivate(false)
    }

    /** Brief F2: a chat turn cancels a dream holding Gemma, and the quiet period starts when it ends. */
    @Test fun a_chat_turn_cancels_a_dream_on_gemma_and_starts_the_quiet_period() = runBlocking<Unit> {
        settings.setPrivate(false)
        val lease = DreamLease()
        val leased = ChatRepository(db.messageDao(), db.sessionDao(), Router(mapOf(EngineId.OWUI to owui), { true }, emptyList()), settings, dreamLease = lease)
        val dream = Job()
        assertEquals(null, lease.tryAcquire(dream, EngineId.GEMMA))
        lease.release(dream)
        val dream2 = Job()
        assertEquals(null, lease.tryAcquire(dream2, EngineId.GEMMA))
        var sawStreaming = false
        owui.during = { sawStreaming = lease.chatStreaming }
        leased.send("hello")
        assertTrue(dream2.isCancelled)
        assertTrue(lease.wasPreempted(dream2))
        assertTrue(sawStreaming)
        assertFalse(lease.chatStreaming)
        assertEquals(DreamRefusal.RECENT_CHAT, lease.tryAcquire(Job(), EngineId.GEMMA))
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
