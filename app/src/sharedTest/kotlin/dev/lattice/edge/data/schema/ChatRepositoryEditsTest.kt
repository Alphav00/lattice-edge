package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.chat.ChatEdits
import dev.lattice.edge.chat.ChatRepository
import dev.lattice.edge.chat.EditRefused
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.PrivacyFilter
import dev.lattice.edge.router.Router
import dev.lattice.edge.screen.LocalOnlyRows
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regenerate, edit and delete (UI.2) through ChatRepository against a real in-memory Room database and a
 * real Router whose only engine is a fake on-phone Gemma engine, the one that can be offered tools: what is removed, what is sent again, and that a
 * private or on-device-only question sent again is answered on the phone and offered no web or other off-device tool.
 */
@RunWith(AndroidJUnit4::class)
class ChatRepositoryEditsTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private companion object {
        /** Stands for every off-device tool (an MCP server's tool); what the gate must withhold. */
        val OFF_DEVICE_TOOL = ToolSpec("mcp_probe", "an off-device tool")
    }

    private class FakeEngine : ChatEngine {
        // Gemma, not GGUF: Nano and GGUF are never offered any tool, so a turn they answer would prove
        // nothing about the off-device gate this test is about.
        override val id = EngineId.GEMMA
        val calls = ArrayList<List<ChatMsg>>()
        /** Every tool list the engine was offered, one entry per turn. */
        val toolsSeen = ArrayList<List<ToolSpec>>()
    private class FakeLocal : ChatEngine {
        override val id = EngineId.GEMMA
        val calls = ArrayList<List<ChatMsg>>()
        val offered = ArrayList<List<String>>()
        var replies = 0
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls += history
            toolsSeen += tools
            offered += tools.map { it.name }
            emit(ChatEvent.Token("answer ${++replies}"))
            emit(ChatEvent.Done)
        }
    }

    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var engine: FakeEngine
    private lateinit var local: FakeLocal
    private lateinit var repo: ChatRepository
    private val changed = ArrayList<Long>()

    @Before fun setUp() {
        assumeOffDevice()
        db = Room.inMemoryDatabaseBuilder(targetContext, AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        settings = SettingsRepository(targetContext)
        local = FakeLocal()
        val router = Router(mapOf(EngineId.GEMMA to local), { true }, emptyList(), extraTools = { listOf(webTool) })
        repo = ChatRepository(db.messageDao(), db.sessionDao(), router, settings, onHistoryChanged = { changed += it })
        runBlocking { settings.setPrivate(false) }
    }

    @After fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    private val webTool = ToolSpec("mcp_web", "off-device test tool", emptyList())

    /** Runs [block] with the off-device tool gate on: the lab build ships it off, the gate itself must still hold. */
    private suspend fun gated(block: suspend () -> Unit) {
        val shipped = PrivacyFilter.TOOLS_BLOCKED
        PrivacyFilter.TOOLS_BLOCKED = true
        try { block() } finally { PrivacyFilter.TOOLS_BLOCKED = shipped }
    }

    /** Every engine in the app runs on the phone, and no call was offered an off-device tool. A cloud engine fails this. */
    private fun assertStayedOnPhone(calls: Int) {
        assertEquals("every engine must be on the phone", emptyList<EngineId>(), EngineId.entries.filterNot { it.local })
        assertEquals(calls, local.calls.size)
        assertTrue("offered: ${local.offered}", local.offered.none { webTool.name in it })
    }

    private suspend fun rows(session: Long) = db.messageDao().observeSession(session).first()

    @Test fun regenerate_replaces_the_newest_reply_and_keeps_the_question() = runBlocking<Unit> {
        val session = repo.ensureSession()
        repo.send("first")
        repo.send("second")
        val before = rows(session)
        val questionId = before[2].id

        val reply = repo.regenerate(before.last().id)

        assertEquals("answer 3", reply.content)
        val after = rows(session)
        assertEquals(listOf("first", "answer 1", "second", "answer 3"), after.map { it.content })
        assertEquals("the question row is answered again, not copied", questionId, after[2].id)
        assertEquals(listOf("first", "answer 1", "second"), local.calls.last().filter { it.role != Role.SYSTEM }.map { it.content })
        assertEquals(listOf(session), changed)
    }

    @Test fun regenerate_refuses_an_older_reply_and_changes_nothing() = runBlocking<Unit> {
        val session = repo.ensureSession()
        repo.send("first")
        repo.send("second")
        val before = rows(session)
        try { repo.regenerate(before[1].id); fail("older reply regenerated") } catch (e: EditRefused) {
            assertEquals(ChatEdits.NEWEST_ONLY, e.message)
        }
        assertEquals(before, rows(session))
        assertTrue(changed.isEmpty())
    }

    @Test fun edit_replaces_the_message_and_what_follows_and_sends_the_new_text() = runBlocking<Unit> {
        val session = repo.ensureSession()
        repo.send("first")
        repo.send("second")
        val firstId = rows(session).first().id

        repo.edit(firstId, "first, edited")

        assertEquals(listOf("first, edited", "answer 3"), rows(session).map { it.content })
        assertEquals(listOf("first, edited"), local.calls.last().filter { it.role != Role.SYSTEM }.map { it.content })
        assertEquals(listOf(session), changed)
    }

    @Test fun delete_a_question_takes_its_reply_and_a_reply_goes_alone() = runBlocking<Unit> {
        val session = repo.ensureSession()
        repo.send("first")
        repo.send("second")
        val r = rows(session)

        assertEquals(1, repo.deleteMessage(r[3].id))
        assertEquals(listOf("first", "answer 1", "second"), rows(session).map { it.content })
        assertEquals(2, repo.deleteMessage(r[0].id))
        assertEquals(listOf("second"), rows(session).map { it.content })
        assertEquals(listOf(session, session), changed)
    }

    @Test fun a_private_question_stays_on_the_phone_when_regenerated_or_edited() = runBlocking<Unit> { gated {
        val session = repo.ensureSession()
        // Asked in Private mode and failed, then Private mode was switched off.
        val q = db.messageDao().insert(MessageEntity(role = Role.USER.name, content = "secret question", sessionId = session, isPrivate = true))
        val reply = db.messageDao().insert(MessageEntity(role = Role.ASSISTANT.name, content = "failed", isError = true, sessionId = session, isPrivate = true))

        repo.regenerate(reply)
        // Every engine runs on the phone now, so the question does reach one. What must not happen is that
        // it leaves the phone: a private turn is offered no off-device tool, and the gate is closed while it
        // runs, so no MCP call can carry the text out.
        assertTrue("the private turn was offered an off-device tool", engine.toolsSeen.last().none { it.name == OFF_DEVICE_TOOL.name })

        val newest = rows(session).last().id
        assertTrue(rows(session).last().isPrivate)
        repo.edit(q, "secret question, edited")
        assertTrue("the private turn was offered an off-device tool", engine.toolsSeen.last().none { it.name == OFF_DEVICE_TOOL.name })
        assertTrue(rows(session).first().isPrivate)
        assertFalse(rows(session).any { it.id == newest })

        // Control: a plain turn is offered the tool, so the two assertions above mean something.
        repo.send("an ordinary question")
        assertTrue("a plain turn must be offered the off-device tool", engine.toolsSeen.last().any { it.name == OFF_DEVICE_TOOL.name })
    }

    @Test fun an_edited_on_device_only_question_keeps_its_mark_and_stays_off_the_phone() = runBlocking<Unit> {
        val session = repo.ensureSession()
        val q = db.messageDao().insert(MessageEntity(role = Role.USER.name, content = "about my screen", routeReason = LocalOnlyRows.MARKER, sessionId = session))

        repo.edit(q, "about my screen, edited")

        assertStayedOnPhone(1)
        assertTrue(LocalOnlyRows.isMarked(rows(session).first().routeReason))
    } }
}
