package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.ALL_MIGRATIONS
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.data.NoteSource
import dev.lattice.edge.data.ScratchPad
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.data.memory.WikiPages
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.memory.MemoryErrorCode
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryWiki
import dev.lattice.edge.screen.LocalOnlyRows
import dev.lattice.edge.tools.AndroidToolRunner
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolExecutionContext
import dev.lattice.edge.ui.memory.MemoryEditorState
import dev.lattice.edge.ui.memory.MemoryProposal
import dev.lattice.edge.ui.memory.newRecordRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scratch pad (notes), the Pin and Propose memory effects, recall privacy and wiki pages, against a
 * real Room database. Runs with the Room migration tests: Robolectric in CI (`-ProomMigrationTests`)
 * and as an instrumented test on the Pixel.
 *
 * Device safety: nothing here writes SettingsRepository (Private mode is a lambda), and the test
 * database is never `lattice-edge.db` or `lattice_ime.db`; the init block refuses such a name.
 */
@RunWith(AndroidJUnit4::class)
class ScratchPadTest {
    init {
        require(DB_NAME !in REAL_DB_NAMES) { "Test database name $DB_NAME is a real app database" }
    }

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var db: AppDatabase
    private var privateMode = false
    private var clock = 1_000L
    private val log = DebugLog()
    private lateinit var pad: ScratchPad
    private lateinit var runner: AndroidToolRunner

    @Before fun setUp() {
        targetContext.deleteDatabase(DB_NAME)
        db = Room.databaseBuilder(targetContext, AppDatabase::class.java, DB_NAME)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        pad = ScratchPad(db.noteDao(), privateMode = { privateMode }, debugLog = log, clock = { clock }, sourceMessage = { db.messageDao().get(it) })
        runner = AndroidToolRunner(targetContext, db.noteDao(), ConfirmationBroker(), privateMode = { privateMode })
    }

    @After fun tearDown() {
        db.close()
        targetContext.deleteDatabase(DB_NAME)
    }

    @Test fun test_database_name_is_not_a_real_app_database() {
        assertFalse(DB_NAME in REAL_DB_NAMES)
    }

    @Test fun pin_stores_the_reply_text_as_tapped_and_its_message_id() = runBlocking<Unit> {
        val reply = "  Line one\n\n- a list item with **bold**  \n"
        val id = pad.pin(messageId = 42, replyText = reply)!!
        val note = db.noteDao().get(id)!!
        assertEquals(reply, note.text)
        assertEquals(NoteSource.PIN, note.source)
        assertEquals(42L, note.sourceMessageId)
        assertFalse(note.isPrivate)
        assertNull(note.updatedAt)
        assertNull(note.deletedAt)
        assertNull(pad.pin(43, "   "))
        // Counts only in the Debug panel.
        assertTrue(log.events.value.none { "Line one" in it.detail })

        privateMode = true
        val privateId = pad.pin(44, "secret reply")!!
        assertTrue(db.noteDao().get(privateId)!!.isPrivate)
    }

    @Test fun pin_skips_a_live_duplicate_of_the_same_reply() = runBlocking<Unit> {
        val first = pad.pin(messageId = 42, replyText = "the reply")!!
        // Pin removed and added again, or chosen again in the meaning sheet: no second note.
        assertNull(pad.pin(messageId = 42, replyText = "the reply"))
        assertEquals(listOf(first), pad.observeLive().first().map { it.id })
        // Another reply, or other text for the same reply, is a new note.
        assertNotNull(pad.pin(messageId = 43, replyText = "the reply"))
        assertNotNull(pad.pin(messageId = 42, replyText = "the reply, edited"))
        // A note Chi typed with the same text does not block a pin.
        pad.add("another reply", isPrivate = false)
        assertNotNull(pad.pin(messageId = 44, replyText = "another reply"))
        // Once the pin is deleted, pinning again makes a new live note.
        assertTrue(pad.delete(first))
        val again = pad.pin(messageId = 42, replyText = "the reply")
        assertNotNull(again)
        assertTrue(again != first)
        assertEquals(1, pad.observeLive().first().count { it.sourceMessageId == 42L && it.text == "the reply" })
    }

    @Test fun live_private_texts_hold_only_live_private_notes() = runBlocking<Unit> {
        val dao = db.noteDao()
        dao.insert(NoteEntity(text = "open", isPrivate = false))
        dao.insert(NoteEntity(text = "hidden", isPrivate = true))
        val gone = dao.insert(NoteEntity(text = "hidden and deleted", isPrivate = true))
        assertTrue(pad.delete(gone))
        assertEquals(listOf("hidden"), dao.livePrivateTexts())
    }

    @Test fun recall_skips_tombstones_and_leaves_private_notes_out_on_a_cloud_route() = runBlocking<Unit> {
        val dao = db.noteDao()
        dao.insert(NoteEntity(text = "milk public", createdAt = 1))
        dao.insert(NoteEntity(text = "milk private", createdAt = 2, isPrivate = true))
        val gone = dao.insert(NoteEntity(text = "milk deleted", createdAt = 3))
        assertTrue(pad.delete(gone))
        val query = """{"query":"milk"}"""

        val cloud = runner.runWithContext(LocalTools.RECALL, query, ToolExecutionContext())
        assertTrue(cloud, "milk public" in cloud)
        assertFalse(cloud, "milk private" in cloud)
        assertFalse(cloud, "milk deleted" in cloud)
        // run() without a context is not an on-device call either.
        assertFalse("milk private" in runner.run(LocalTools.RECALL, query))
        // An empty query lists the latest notes under the same rules.
        val latest = runner.runWithContext(LocalTools.RECALL, """{"query":""}""", ToolExecutionContext())
        assertFalse(latest, "milk private" in latest || "milk deleted" in latest)

        val onDevice = runner.runOnDevice(LocalTools.RECALL, query)
        assertTrue(onDevice, "milk public" in onDevice)
        assertTrue(onDevice, "milk private" in onDevice)
        assertFalse(onDevice, "milk deleted" in onDevice)
    }

    @Test fun remember_marks_notes_private_while_private_mode_is_on() = runBlocking<Unit> {
        val approved = ToolExecutionContext(preApproved = true)
        assertEquals("Saved", runner.runWithContext(LocalTools.REMEMBER, """{"note":"open note"}""", approved))
        privateMode = true
        assertEquals("Saved", runner.runWithContext(LocalTools.REMEMBER, """{"note":"hidden note"}""", approved))
        val notes = db.noteDao().observeLive().first().associateBy { it.text }
        assertFalse(notes.getValue("open note").isPrivate)
        assertTrue(notes.getValue("hidden note").isPrivate)
        assertEquals(NoteSource.TOOL, notes.getValue("hidden note").source)
    }

    @Test fun edit_delete_and_restore() = runBlocking<Unit> {
        val id = pad.add("first draft", isPrivate = false)!!
        clock = 2_000L
        assertTrue(pad.edit(id, "second draft", isPrivate = true))
        val edited = db.noteDao().get(id)!!
        assertEquals("second draft", edited.text)
        assertTrue(edited.isPrivate)
        assertEquals(2_000L, edited.updatedAt)
        assertEquals(NoteSource.USER, edited.source)

        assertTrue(pad.delete(id))
        assertTrue(pad.observeLive().first().isEmpty())
        assertEquals(listOf(id), pad.observeDeleted().first().map { it.id })
        assertFalse(pad.edit(id, "edit a deleted note", isPrivate = false))

        assertTrue(pad.restore(id))
        assertEquals(listOf(id), pad.observeLive().first().map { it.id })
        assertTrue(pad.observeDeleted().first().isEmpty())
    }

    @Test fun proposed_memory_is_saved_by_chi_with_the_reply_as_its_origin() = runBlocking<Unit> {
        val repo = MemoryStoreRepository(db, ConfirmationBroker())
        val proposal = MemoryProposal.fromReply(messageId = 7, reply = "Chi prefers tea in the morning.")
        val ed = MemoryEditorState.forProposal(proposal)
        assertEquals("user", ed.namespace)
        assertEquals("", ed.key)
        assertEquals(MemoryProposal.ORIGIN_LABEL, ed.origin)
        // Nothing is stored until a save.
        assertTrue(repo.list().isEmpty())

        ed.key = "drink.morning"
        val draft = ed.draft()
        val value = JsonPrimitive("Chi prefers tea in the morning.")
        val saved = (repo.create(newRecordRequest(draft, value, ed.sourceRef)) as MemoryResult.Success<MemoryRecord>).value
        assertEquals("reply:7", saved.provenance.sourceRef)
        assertEquals(MemorySourceType.EXPLICIT_USER_INPUT, saved.provenance.sourceType)
        assertEquals(value, saved.value)
    }

    @Test fun wiki_pages_save_through_the_memory_store_and_keep_their_tags() = runBlocking<Unit> {
        val wiki = WikiPages(MemoryStoreRepository(db, ConfirmationBroker()))
        val created = wiki.save(null, "garden", "Garden", "Plant [[tomatoes]] in May.", inChat = true, localOnly = true)
        assertTrue(created is MemoryResult.Success)
        val page = wiki.list().single()
        assertEquals("garden", page.slug)
        assertEquals(listOf("tomatoes"), page.links)
        assertTrue(page.inChat)
        assertTrue(page.localOnly)
        assertEquals(WikiPages.SOURCE_REF, page.record.provenance.sourceRef)

        val updated = wiki.save(page, "ignored", "Garden", "Water daily.", inChat = false, localOnly = true)
        assertTrue(updated is MemoryResult.Success)
        val again = wiki.list().single()
        assertEquals("garden", again.slug)
        assertFalse(again.inChat)
        assertEquals(emptyList<String>(), again.links)

        // A bad slug and a placeholder body are refused with a message, and nothing is written.
        val badSlug = wiki.save(null, "Not A Slug", "X", "body", inChat = false, localOnly = false)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (badSlug as MemoryResult.Failure).failure.code)
        val placeholder = wiki.save(null, "draft", "Draft", "Fill this in" + ".".repeat(3), inChat = false, localOnly = false)
        assertEquals(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, (placeholder as MemoryResult.Failure).failure.code)
        assertNotNull(placeholder.failure.message)
        assertEquals(listOf("garden"), wiki.list().map { it.slug })
        assertTrue(MemoryWiki.isValidSlug("garden"))
    }

    @Test fun pin_inherits_private_and_on_device_only_from_the_source_message() = runBlocking<Unit> {
        // Private mode is off at pin time in every case below.
        val privateReply = db.messageDao().insert(MessageEntity(role = "ASSISTANT", content = "private reply", isPrivate = true))
        val screenReply = db.messageDao().insert(
            MessageEntity(role = "ASSISTANT", content = "screen reply", routeReason = "on-device; ${LocalOnlyRows.MARKER}"),
        )
        val plainReply = db.messageDao().insert(MessageEntity(role = "ASSISTANT", content = "plain reply"))
        assertTrue(db.noteDao().get(pad.pin(privateReply, "private reply")!!)!!.isPrivate)
        assertTrue(db.noteDao().get(pad.pin(screenReply, "screen reply")!!)!!.isPrivate)
        assertFalse(db.noteDao().get(pad.pin(plainReply, "plain reply")!!)!!.isPrivate)
        // A message that no longer exists keeps the Private mode rule.
        assertFalse(db.noteDao().get(pad.pin(9_999, "gone reply")!!)!!.isPrivate)
    }

    @Test fun max_message_id_is_zero_when_empty_and_the_largest_id_otherwise() = runBlocking<Unit> {
        assertEquals(0L, db.messageDao().maxId())
        db.messageDao().insert(MessageEntity(role = "USER", content = "a"))
        val last = db.messageDao().insert(MessageEntity(role = "USER", content = "b"))
        assertEquals(last, db.messageDao().maxId())
    }

    private companion object {
        /** Never `lattice-edge.db` or `lattice_ime.db`: see the class KDoc. */
        const val DB_NAME = "scratch-pad-test.db"
        val REAL_DB_NAMES = setOf("lattice-edge.db", "lattice_ime.db")
    }
}
