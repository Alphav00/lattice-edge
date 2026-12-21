package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CC.1 wiring: the Router prunes near-duplicate old turns only for an over-budget history it can embed. */
class RouterContextPruneTest {
    private class Fake(override val contextTokens: Int?) : ChatEngine {
        override val id = EngineId.GEMMA
        var history: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            this@Fake.history = history
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
    }

    /** Topic n of [chat]: "t<n> ..." user and reply. Topic 0 repeats 6 times, the others appear once. */
    private val chat: List<ChatMsg> = listOf(ChatMsg(Role.SYSTEM, "sys")) + (0 until 24).flatMap { i ->
        val topic = if (i % 4 == 0) 0 else i
        listOf(ChatMsg(Role.USER, "t$topic q$i " + "a".repeat(400)), ChatMsg(Role.ASSISTANT, "t$topic r$i " + "b".repeat(400)))
    } + ChatMsg(Role.USER, "last")

    /** One-hot by topic: the same topic gives the same vector, different topics are orthogonal. */
    private fun vector(text: String): FloatArray? {
        val topic = Regex("^t(\\d+) ").find(text)?.groupValues?.get(1)?.toInt() ?: return null
        return FloatArray(64).also { it[topic] = 1f }
    }

    private class Calls { var embeds = 0; val prunes = ArrayList<Triple<EngineId, Int, Int>>() }

    private fun router(engine: Fake, calls: Calls, embed: (suspend (String) -> FloatArray?)?, at: Float?) = Router(
        mapOf(EngineId.GEMMA to engine), network = { false }, tools = emptyList(),
        pruneEmbed = embed?.let { e -> { t: String -> calls.embeds++; e(t) } },
        pruneDuplicateAt = { at },
        onPrune = { id, g, m, _ -> calls.prunes += Triple(id, g, m) },
    )

    @Test fun an_over_budget_history_loses_older_repeats_and_keeps_system_and_the_last_question() = runTest {
        val gemma = Fake(4096)
        val calls = Calls()
        router(gemma, calls, { vector(it) }, 0.97f).run(RouteRequest(chat, private = true)).toList()
        assertEquals(listOf(Triple(EngineId.GEMMA, 5, 10)), calls.prunes)
        assertEquals("sys", gemma.history.first().content)
        assertEquals("last", gemma.history.last().content)
        // Only the newest topic-0 exchange is left; the fit may still drop old groups after the prune.
        assertEquals(1, gemma.history.count { it.role == Role.USER && it.content.startsWith("t0 ") })
        assertTrue(gemma.history.any { it.content.startsWith("t0 q20 ") })
    }

    @Test fun a_history_that_fits_is_never_embedded() = runTest {
        val gemma = Fake(64_000)
        val calls = Calls()
        router(gemma, calls, { vector(it) }, 0.97f).run(RouteRequest(chat, private = true)).toList()
        assertEquals(0, calls.embeds)
        assertEquals(chat, gemma.history)
    }

    @Test fun no_embedder_means_the_plain_fit() = runTest {
        val plain = Fake(4096)
        Router(mapOf(EngineId.GEMMA to plain), network = { false }, tools = emptyList()).run(RouteRequest(chat, private = true)).toList()
        val gemma = Fake(4096)
        val calls = Calls()
        router(gemma, calls, null, 0.97f).run(RouteRequest(chat, private = true)).toList()
        assertTrue(calls.prunes.isEmpty())
        assertEquals(plain.history, gemma.history)
    }

    @Test fun no_threshold_means_no_embedding_and_the_plain_fit() = runTest {
        val plain = Fake(4096)
        Router(mapOf(EngineId.GEMMA to plain), network = { false }, tools = emptyList()).run(RouteRequest(chat, private = true)).toList()
        val gemma = Fake(4096)
        val calls = Calls()
        router(gemma, calls, { vector(it) }, null).run(RouteRequest(chat, private = true)).toList()
        assertEquals(0, calls.embeds)
        assertEquals(plain.history, gemma.history)
    }

    @Test fun an_embedder_that_fails_changes_nothing() = runTest {
        val plain = Fake(4096)
        Router(mapOf(EngineId.GEMMA to plain), network = { false }, tools = emptyList()).run(RouteRequest(chat, private = true)).toList()
        for (embed in listOf<suspend (String) -> FloatArray?>({ null }, { error("embedder down") })) {
            val gemma = Fake(4096)
            val calls = Calls()
            router(gemma, calls, embed, 0.97f).run(RouteRequest(chat, private = true)).toList()
            assertTrue(calls.prunes.isEmpty())
            assertEquals(plain.history, gemma.history)
        }
    }

    @Test fun each_exchange_is_embedded_once_across_turns() = runTest {
        val calls = Calls()
        val r = router(Fake(4096), calls, { vector(it) }, 0.97f)
        r.run(RouteRequest(chat, private = true)).toList()
        val first = calls.embeds
        r.run(RouteRequest(chat, private = true)).toList()
        assertEquals(first, calls.embeds)
    }

    /** CC.2: an old exchange that answers the current question is kept although newest-first would drop it. */
    @Test fun an_old_exchange_relevant_to_the_question_is_kept_first() = runTest {
        val needle = listOf(ChatMsg(Role.USER, "t50 my locker code is 4417"), ChatMsg(Role.ASSISTANT, "t50 noted 4417"))
        val history = listOf(chat.first()) + needle + chat.drop(1).dropLast(1) + ChatMsg(Role.USER, "t50 what is my locker code")
        val plain = Fake(4096)
        Router(mapOf(EngineId.GEMMA to plain), network = { false }, tools = emptyList()).run(RouteRequest(history, private = true)).toList()
        assertTrue("newest-first alone drops it", plain.history.none { it.content.contains("4417") })
        val gemma = Fake(4096)
        val r = Router(
            mapOf(EngineId.GEMMA to gemma), network = { false }, tools = emptyList(),
            pruneEmbed = { vector(it) }, pruneRelevantAt = { 0.45f },
        )
        r.run(RouteRequest(history, private = true)).toList()
        assertTrue(gemma.history.any { it.content == "t50 my locker code is 4417" })
        assertTrue(gemma.history.any { it.content == "t50 noted 4417" })
        assertEquals("sys", gemma.history.first().content)
        assertEquals("t50 what is my locker code", gemma.history.last().content)
        // Order is kept: the old exchange stays before the newer turns.
        assertEquals(1, gemma.history.indexOfFirst { it.content.contains("4417") })
    }

    /** CC.3: dropped blocks are summarised after the turn, and the next turn carries the summary. */
    @Test fun left_out_blocks_are_summarised_off_the_turn_and_come_back_next_turn() = runTest {
        val gemma = Fake(4096)
        val prompts = ArrayList<String>()
        val compressed = ArrayList<Int>()
        val events = ArrayList<RouterEvent>()
        val r = Router(
            mapOf(EngineId.GEMMA to gemma), network = { false }, tools = emptyList(),
            compressor = dev.lattice.edge.engine.ContextCompressor(),
            summarise = { p -> prompts += p; "Summary " + prompts.size },
            compressScope = this,
            onCompress = { _, n -> compressed += n },
        )
        r.run(RouteRequest(chat, private = true)).toList(events)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(6, 6), compressed)
        assertTrue(prompts.all { it.contains("User: t") })
        assertTrue(events.filterIsInstance<RouterEvent.ContextTrimmed>().single().summarised == 0)
        events.clear()
        r.run(RouteRequest(chat, private = true)).toList(events)
        val summary = gemma.history.single { it.summary }
        assertEquals(1, gemma.history.indexOf(summary))
        assertTrue(summary.content.contains("Summary 1") && summary.content.contains("Summary 2"))
        assertEquals(12, events.filterIsInstance<RouterEvent.ContextTrimmed>().single().summarised)
        assertEquals("last", gemma.history.last().content)
    }

    @Test fun a_failing_summariser_leaves_the_plain_fit() = runTest {
        val plain = Fake(4096)
        Router(mapOf(EngineId.GEMMA to plain), network = { false }, tools = emptyList()).run(RouteRequest(chat, private = true)).toList()
        val gemma = Fake(4096)
        val r = Router(
            mapOf(EngineId.GEMMA to gemma), network = { false }, tools = emptyList(),
            compressor = dev.lattice.edge.engine.ContextCompressor(), summarise = { error("nano down") }, compressScope = this,
        )
        r.run(RouteRequest(chat, private = true)).toList()
        testScheduler.advanceUntilIdle()
        r.run(RouteRequest(chat, private = true)).toList()
        assertEquals(plain.history, gemma.history)
    }
}
