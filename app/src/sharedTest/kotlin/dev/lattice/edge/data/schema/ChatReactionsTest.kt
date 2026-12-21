package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.chat.ChatMemory
import dev.lattice.edge.chat.ChatReactions
import dev.lattice.edge.chat.ChatRepository
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.ReactionContextMode
import dev.lattice.edge.memory.ReactionEffect
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.OffDeviceToolGate
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import dev.lattice.edge.tools.ConfirmationBroker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reactions (phase 1) against a real in-memory Room database, the real Memory Store and the real
 * SettingsRepository (Robolectric DataStore): add, remove and toggle, the cascade when a chat is
 * cleared, the lexicon and its asks, and the lines the next turn carries. In data.schema so CI runs
 * it with the Robolectric tests (`-ProomMigrationTests`). Settings persist between tests in one JVM,
 * so every test sets what it reads.
 */
@RunWith(AndroidJUnit4::class)
class ChatReactionsTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private companion object {
        /** Stands for every off-device tool (an MCP server's tool); what the gate must withhold. */
        val OFF_DEVICE_TOOL = ToolSpec("mcp_probe", "an off-device tool")
    }

    private class FakeEngine : ChatEngine {
        // Gemma, not GGUF: Nano and GGUF are never offered any tool, so a turn they answer would prove
        // nothing about the off-device gate this test is about.
        override val id = EngineId.GEMMA
        var lastHistory: List<ChatMsg> = emptyList()
        /** Every tool list the engine was offered, one entry per turn. */
        val toolsSeen = ArrayList<List<ToolSpec>>()
        /**
         * True when, while a turn ran, the off-device gate would refuse a call carrying the local-only
         * meaning. Sampled inside the stream: the mask is installed only while the turn runs, so it cannot
         * be read after the turn.
         */
        var localOnlyRefused = false
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            lastHistory = history
            toolsSeen += tools
            localOnlyRefused = localOnlyRefused ||
                OffDeviceToolGate.carriesLocalOnly("""{"meaning":"secret-unicorn-meaning"}""")
            emit(ChatEvent.Token("ok"))
            emit(ChatEvent.Done)
        }
    }

    private val up = "\uD83D\uDC4D"
    private val down = "\uD83D\uDC4E"
    private val heart = "\u2764"
    private val unicorn = "\uD83E\uDD84"

    private lateinit var db: AppDatabase
    private lateinit var store: MemoryStoreRepository
    private lateinit var settings: SettingsRepository
    private lateinit var reactions: ChatReactions
    private var session = 0L

    @Before fun setUp() = runBlocking<Unit> {
        assumeOffDevice()
        db = Room.inMemoryDatabaseBuilder(targetContext, AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        store = MemoryStoreRepository(db, ConfirmationBroker(allowNonInteractiveBypass = true))
        settings = SettingsRepository(targetContext)
        reactions = ChatReactions(db.messageReactionDao(), store, settings)
        settings.setReactionDefaultsSeeded(false)
        listOf(up, down, heart, unicorn).forEach { settings.clearReactionAsk(EmojiKey.normalize(it)) }
        session = db.sessionDao().insert(SessionEntity(title = "t"))
        settings.setCurrentSession(session)
    }

    @After fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    private suspend fun message(role: Role, text: String, s: Long = session): Long =
        db.messageDao().insert(MessageEntity(role = role.name, content = text, sessionId = s))

    private suspend fun stored(messageId: Long): List<String> =
        db.messageReactionDao().forMessage(messageId).map { it.emoji }

    @Test fun add_remove_and_toggle() = runBlocking<Unit> {
        val reply = message(Role.ASSISTANT, "hi")
        assertTrue(reactions.toggle(reply, up) is ChatReactions.Toggle.Added)
        assertTrue(reactions.toggle(reply, "$heart\uFE0F") is ChatReactions.Toggle.Added)
        assertEquals(listOf(up, "$heart\uFE0F"), stored(reply))
        // The other form of the same emoji removes it.
        assertEquals(ChatReactions.Toggle.Removed, reactions.toggle(reply, heart))
        assertEquals(listOf(up), stored(reply))
        assertEquals(ChatReactions.Toggle.Removed, reactions.toggle(reply, up))
        assertEquals(emptyList<String>(), stored(reply))
        assertEquals(ChatReactions.Toggle.Refused, reactions.toggle(reply, "ok"))
        assertEquals(emptyList<String>(), stored(reply))
        // Re-adding works and the observed map follows.
        reactions.toggle(reply, down)
        assertEquals(mapOf(reply to listOf(down)), reactions.observeSession(session).first())
    }

    @Test fun a_non_symbol_emoji_toggles_and_its_text_form_is_refused() = runBlocking<Unit> {
        val reply = message(Role.ASSISTANT, "hi")
        val added = reactions.toggle(reply, "\u203C\uFE0F") as ChatReactions.Toggle.Added
        assertEquals("\u203C", added.key)
        assertTrue(EmojiKey.looksLikeEmoji(EmojiKey.display(added.key)))
        assertEquals(ChatReactions.Toggle.Refused, reactions.toggle(reply, "\u2139"))
        assertEquals(ChatReactions.Toggle.Removed, reactions.toggle(reply, "\u203C\uFE0F"))
        assertEquals(emptyList<String>(), stored(reply))
    }

    @Test fun a_reaction_on_a_deleted_message_is_refused_not_thrown() = runBlocking<Unit> {
        val log = DebugLog()
        val logged = ChatReactions(db.messageReactionDao(), store, settings, log)
        val reply = message(Role.ASSISTANT, "hi")
        db.messageDao().clearSession(session)
        // The foreign key fails (INSERT OR IGNORE does not cover it); toggle reports Refused instead of crashing.
        assertEquals(ChatReactions.Toggle.Refused, logged.toggle(reply, up))
        assertEquals(emptyList<String>(), stored(reply))
        assertTrue(log.events.value.any { it.kind == "reaction" && it.detail == "refused: message gone" })
    }

    @Test fun debug_log_never_holds_an_emoji_or_a_meaning() = runBlocking<Unit> {
        val log = DebugLog()
        val logged = ChatReactions(db.messageReactionDao(), store, settings, log)
        val meaning = "my-private-unicorn-meaning"
        val reply = message(Role.ASSISTANT, "hi")
        logged.seedDefaultsOnce()
        val key = (logged.toggle(reply, unicorn) as ChatReactions.Toggle.Added).key
        logged.skip(key)
        assertTrue(logged.saveMeaning(key, meaning, ReactionEffect.SIGNAL) is MemoryResult.Success)
        logged.toggle(reply, up)
        logged.toggle(reply, up)
        assertTrue(logged.update(logged.entryFor(key)!!, "$meaning-2", ReactionEffect.SIGNAL, localOnly = true) is MemoryResult.Success)

        // ChatMemory on the same turn context: counts only.
        settings.setReactionContext(ReactionContextMode.LEXICON_AND_LAST)
        val memory = ChatMemory(records = { store.list() }, debugLog = log, io = Dispatchers.Unconfined, reactions = { logged.turnContext() })
        assertTrue(memory.attach(RouteRequest(listOf(ChatMsg(Role.USER, "q"))), enabled = true).memory != null)

        val events = log.events.value
        assertTrue(events.isNotEmpty())
        val emoji = (EmojiLexicon.DEFAULTS.map { it.emoji } + listOf(up, down, heart, unicorn)).map(EmojiKey::normalize)
        val meanings = EmojiLexicon.DEFAULTS.map { it.meaning } + meaning
        events.forEach { e ->
            val text = listOfNotNull(e.kind, e.engine, e.detail).joinToString(" ")
            emoji.forEach { em -> assertFalse(text, EmojiKey.normalize(text).contains(em)) }
            meanings.forEach { m -> assertFalse(text, text.contains(m)) }
        }
    }

    @Test fun reactions_go_when_the_chat_is_cleared_or_the_message_is_deleted() = runBlocking<Unit> {
        val reply = message(Role.ASSISTANT, "hi")
        val other = db.sessionDao().insert(SessionEntity(title = "other"))
        val otherReply = message(Role.ASSISTANT, "there", other)
        reactions.toggle(reply, up)
        reactions.toggle(otherReply, up)

        db.messageDao().clearSession(session)
        assertEquals(emptyList<String>(), stored(reply))
        assertEquals(listOf(up), stored(otherReply))

        // The foreign key cascades on its own too (Room turns foreign keys on for this database).
        db.openHelper.writableDatabase.execSQL("DELETE FROM messages WHERE id = $otherReply")
        assertEquals(emptyList<String>(), stored(otherReply))
        assertEquals(emptyMap<String, Int>(), reactions.useCounts())
    }

    @Test fun defaults_are_seeded_once_and_a_deleted_default_stays_deleted() = runBlocking<Unit> {
        reactions.seedDefaultsOnce()
        val lex = reactions.lexicon()
        assertEquals(EmojiLexicon.DEFAULT_EMOJIS.map(EmojiKey::normalize).toSet(), lex.map { it.emoji }.toSet())
        lex.forEach {
            assertEquals(MemorySourceType.EXPLICIT_USER_INPUT, it.record.provenance.sourceType)
            assertEquals(EmojiLexicon.SOURCE_REF_DEFAULT, it.record.provenance.sourceRef)
        }
        assertEquals(ReactionEffect.RETRY, reactions.entryFor(EmojiKey.normalize("\uD83D\uDD01"))!!.effect)

        assertTrue(reactions.delete(reactions.entryFor(up)!!) is MemoryResult.Success)
        reactions.seedDefaultsOnce()
        assertNull(reactions.entryFor(up))
        assertEquals(4, reactions.lexicon().size)
    }

    @Test fun a_new_emoji_is_asked_about_at_most_three_times() = runBlocking<Unit> {
        val reply = message(Role.ASSISTANT, "hi")
        repeat(3) {
            val r = reactions.toggle(reply, unicorn) as ChatReactions.Toggle.Added
            assertTrue(r.ask)
            reactions.skip(r.key)
            reactions.toggle(reply, unicorn) // remove again
        }
        val fourth = reactions.toggle(reply, unicorn) as ChatReactions.Toggle.Added
        assertFalse(fourth.ask)
        // A seeded default is never asked about.
        val known = reactions.toggle(reply, up) as ChatReactions.Toggle.Added
        assertFalse(known.ask)
        assertEquals(EmojiLexicon.DEFAULTS[0].meaning, known.entry!!.meaning)
    }

    @Test fun a_saved_meaning_is_explicit_input_and_stops_the_asking() = runBlocking<Unit> {
        val reply = message(Role.ASSISTANT, "hi")
        val key = (reactions.toggle(reply, heart) as ChatReactions.Toggle.Added).key
        reactions.skip(key)
        val res = reactions.saveMeaning(key, "love it", ReactionEffect.SIGNAL)
        assertTrue(res.toString(), res is MemoryResult.Success)
        val e = reactions.entryFor(key)!!
        assertEquals("love it", e.meaning)
        assertEquals(2, e.asked) // skipped once, saved on the second ask
        assertEquals(MemorySourceType.EXPLICIT_USER_INPUT, e.record.provenance.sourceType)
        assertEquals(EmojiLexicon.NAMESPACE, e.record.namespace)
        assertEquals(0, settings.reactionAsks()[key] ?: 0)

        assertTrue(reactions.update(e, "adore it", ReactionEffect.RETRY, localOnly = true) is MemoryResult.Success)
        val edited = reactions.entryFor(key)!!
        assertEquals("adore it", edited.meaning)
        assertEquals(ReactionEffect.RETRY, edited.effect)
        assertTrue(edited.localOnly)
        assertEquals(mapOf(key to 1), reactions.useCounts())
    }

    @Test fun turn_context_follows_the_setting() = runBlocking<Unit> {
        message(Role.USER, "q1")
        val first = message(Role.ASSISTANT, "a1")
        reactions.toggle(first, down)

        settings.setReactionContext(ReactionContextMode.OFF)
        assertNull(reactions.turnContext())

        settings.setReactionContext(ReactionContextMode.LEXICON)
        val lexOnly = reactions.turnContext()!!
        assertTrue(lexOnly.lexicon)
        assertEquals(emptyList<String>(), lexOnly.lastReaction)

        settings.setReactionContext(ReactionContextMode.LEXICON_AND_LAST)
        assertEquals(listOf(down), reactions.turnContext()!!.lastReaction)

        // Only the newest assistant row counts: a newer reply without reactions says nothing.
        message(Role.USER, "q2")
        message(Role.ASSISTANT, "a2")
        assertEquals(emptyList<String>(), reactions.turnContext()!!.lastReaction)
    }

    @Test fun the_next_turn_carries_the_lexicon_and_the_last_reaction_and_a_local_only_meaning_stays_on_the_phone() = runBlocking<Unit> {
        val engine = FakeEngine()
        val repo = ChatRepository(
            db.messageDao(), db.sessionDao(),
            Router(
                engines = mapOf(EngineId.GEMMA to engine),
                network = { true },
                tools = emptyList(),
                // Stands for every off-device tool (an MCP server's tool): what the gate must withhold.
                extraTools = { listOf(OFF_DEVICE_TOOL) },
            ),
            settings,
            memory = ChatMemory(records = { store.list() }, io = Dispatchers.Unconfined, reactions = { reactions.turnContext() }),
        )
        settings.setMemoryInChat(true)
        settings.setReactionContext(ReactionContextMode.LEXICON_AND_LAST)
        reactions.seedDefaultsOnce()
        val key = EmojiKey.normalize(unicorn)
        assertTrue(reactions.saveMeaning(key, "secret-unicorn-meaning", ReactionEffect.SIGNAL, localOnly = true) is MemoryResult.Success)

        repo.send("first")
        val reply = db.messageDao().observeSession(session).first().last()
        assertEquals(Role.ASSISTANT.name, reply.role)
        reactions.toggle(reply.id, down)

        repo.send("second")
        val mem = engine.lastHistory.single { it.memory }.content
        assertTrue(mem, mem.contains("Chi's reactions: "))
        assertTrue(mem, mem.contains("$down = bad answer"))
        assertTrue(mem, mem.contains("Chi reacted $down to your last reply."))
        // The engine is on the phone, so the local-only meaning is in the block it reads. What must not
        // happen is that it leaves the phone in a tool call: the off-device tool is offered, but a call
        // carrying the value is refused (the PER_CALL rows of OffDeviceBoundaryTest, the same guarantee
        // :core pins).
        assertTrue(mem, mem.contains("secret-unicorn-meaning"))
        assertTrue(
            "the off-device tool must be offered on an ordinary turn",
            engine.toolsSeen.last().any { it.name == OFF_DEVICE_TOOL.name },
        )
        assertTrue("a call carrying the local-only meaning must be refused", engine.localOnlyRefused)
        // Nothing about reactions is stored in the chat.
        db.messageDao().observeSession(session).first().forEach { row ->
            assertFalse(row.content.contains("Chi's reactions"))
            assertFalse(row.routeReason.orEmpty().contains("reacted"))
        }

        settings.setReactionContext(ReactionContextMode.OFF)
        repo.send("third")
        assertTrue(engine.lastHistory.none { it.memory && it.content.contains("Chi re") })
    }
}
