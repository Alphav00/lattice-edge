package dev.lattice.edge.engine

import dev.lattice.edge.memory.MemorySearch
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.random.Random

/**
 * CC.4 on REAL embeddings: hand-written exchanges (fixtures/context-eval/topics.json) embedded once with
 * EmbeddingGemma-300m by scripts/context_eval_embed.py (vectors.json), so CI scores the shipped thresholds
 * [ContextPrune.DUPLICATE_AT] and [ContextPrune.RELEVANT_AT] without a model.
 *
 * Each case is a 60-turn chat: a fact said once early on ("my gym locker code is 4417"), 59 other exchanges
 * (about a third re-ask an earlier topic in other words, many next to a look-alike topic), and a last
 * question that needs the fact. Done-when for WO-F3: the fact is kept in at least 9 of 10 cases, and no
 * exchange is ever merged into a different topic.
 */
class ContextPruneRealEvalTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val dir = listOf(File("fixtures/context-eval"), File("../fixtures/context-eval")).first { it.isDirectory }
    private val src = json.parseToJsonElement(File(dir, "topics.json").readText()).jsonObject
    private val vectors: Map<String, FloatArray> =
        (json.parseToJsonElement(File(dir, "vectors.json").readText()).jsonObject["vectors"] as JsonObject).mapValues { (_, v) ->
            val buf = ByteBuffer.wrap(Base64.getDecoder().decode(v.jsonPrimitive.content)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            FloatArray(buf.remaining()).also { buf.get(it) }
        }

    private class Topic(val id: String, val asks: List<String>, val answers: List<String>)
    private class Needle(val id: String, val say: String, val ack: String, val ask: String)

    private val topics = src["topics"]!!.jsonArray.map { t ->
        val o = t.jsonObject
        Topic(o["id"]!!.jsonPrimitive.content, o["asks"]!!.jsonArray.map { it.jsonPrimitive.content }, o["answers"]!!.jsonArray.map { it.jsonPrimitive.content })
    }
    private val needles = src["needles"]!!.jsonArray.map { n ->
        val o = n.jsonObject
        Needle(o["id"]!!.jsonPrimitive.content, o["say"]!!.jsonPrimitive.content, o["ack"]!!.jsonPrimitive.content, o["ask"]!!.jsonPrimitive.content)
    }

    /** Topic id of each USER text, for scoring. */
    private val topicOfAsk = HashMap<String, String>()

    private fun case(seed: Int): List<ChatMsg> {
        val r = Random(seed)
        val needle = needles[seed % needles.size]
        val needleAt = 2 + r.nextInt(16)
        val h = ArrayList<ChatMsg>()
        h += ChatMsg(Role.SYSTEM, "You are a helpful on-device assistant.")
        val seen = ArrayList<Topic>()
        for (t in 0 until 59) {
            if (t == needleAt) {
                h += ChatMsg(Role.USER, needle.say); h += ChatMsg(Role.ASSISTANT, needle.ack)
                topicOfAsk[needle.say] = "needle:" + needle.id
                continue
            }
            val topic = if (seen.isNotEmpty() && r.nextInt(100) < 35) seen[r.nextInt(seen.size)] else topics[r.nextInt(topics.size)].also { seen += it }
            val ask = topic.asks[r.nextInt(topic.asks.size)]
            h += ChatMsg(Role.USER, ask); h += ChatMsg(Role.ASSISTANT, topic.answers[r.nextInt(topic.answers.size)])
            topicOfAsk[ask] = topic.id
        }
        h += ChatMsg(Role.USER, needle.ask)
        return h
    }

    private fun vec(text: String): FloatArray = vectors[MemorySearch.cutText(text)] ?: error("no vector for: ${text.take(60)} (re-run scripts/context_eval_embed.py)")

    private val window = ContextBudget.Window(totalTokens = 2048, reserveOutput = 256)

    private class Out(val history: List<ChatMsg>, val wrongMerges: Int)

    private fun dropOnly(h: List<ChatMsg>) = Out(ContextBudget.fit(h, window).history, 0)

    private fun pruneAndRelevance(h: List<ChatMsg>): Out {
        val vectorOf = { hist: List<ChatMsg> -> { g: ContextPrune.Group -> vec(ContextPrune.groupText(hist, g)) } }
        val pruned = ContextPrune.dropDuplicates(h, vectorOf(h), ContextPrune.DUPLICATE_AT).history
        // A removed exchange is a wrong merge when no exchange of its own topic is left after the prune.
        val left = pruned.filter { it.role == Role.USER }.mapNotNull { topicOfAsk[it.content] }.toSet()
        val wrong = h.filter { it.role == Role.USER && it !in pruned }.count { topicOfAsk[it.content] !in left }
        val query = vec(h.last().content)
        val keepFirst = ContextPrune.relevant(pruned, vectorOf(pruned), query, ContextPrune.RELEVANT_AT).map { it.first }
        return Out(ContextBudget.fit(pruned, window, keepFirst = keepFirst).history, wrong)
    }

    @Test fun the_fact_survives_a_60_turn_chat_and_no_topic_is_merged_into_another() {
        val cases = (1..10).map { case(it) }
        fun run(name: String, s: (List<ChatMsg>) -> Out): Pair<Int, Int> {
            var kept = 0; var wrong = 0; var turns = 0; var topicsKept = 0.0
            for ((i, c) in cases.withIndex()) {
                val o = s(c)
                assertEquals("system header must stay", c.first(), o.history.first())
                assertEquals("last question must stay", c.last(), o.history.last())
                val needle = needles[(i + 1) % needles.size]
                if (o.history.any { it.content == needle.say } && o.history.any { it.content == needle.ack }) kept++
                wrong += o.wrongMerges
                turns += o.history.count { it.role == Role.USER } - 1
                val all = c.filter { it.role == Role.USER }.mapNotNull { topicOfAsk[it.content] }.toSet()
                topicsKept += o.history.filter { it.role == Role.USER }.mapNotNull { topicOfAsk[it.content] }.toSet().size.toDouble() / all.size
            }
            println("EVAL-REAL %-28s fact kept %2d/10  wrong merges %d  turns kept %4.1f  topics kept %5.1f%%".format(name, kept, wrong, turns / 10.0, topicsKept * 10))
            return kept to wrong
        }
        println("EVAL-REAL window=${window.totalTokens} input budget=${window.inputBudget} turns=60 cases=10 model=EmbeddingGemma-300m")
        val (baseKept, _) = run("drop-only (main today)", ::dropOnly)
        val (kept, wrong) = run("prune %.2f + relevance %.2f".format(ContextPrune.DUPLICATE_AT, ContextPrune.RELEVANT_AT), ::pruneAndRelevance)
        assertTrue("WO-F3: the fact must be kept in at least 9 of 10 cases (was $kept)", kept >= 9)
        assertEquals("no exchange may be merged into a different topic", 0, wrong)
        assertTrue("the baseline should lose the fact, or this fixture proves nothing (baseline kept $baseKept)", baseKept <= 2)
    }

    @Test fun the_fixture_vectors_match_the_fixture_texts() {
        // Every group and question the cases use has a vector: a stale vectors.json fails here, not silently.
        for (seed in 1..10) {
            val c = case(seed)
            ContextPrune.candidates(c).forEach { vec(ContextPrune.groupText(c, it)) }
            vec(c.last().content)
        }
        assertEquals(768, vectors.values.first().size)
    }
}
