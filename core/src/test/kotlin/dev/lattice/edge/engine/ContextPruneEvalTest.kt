package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * CC.4: the evaluation harness. Strategies are plain functions from a history to the history an engine
 * would see, so prune-only today and compress later are scored on the same chats the same way.
 *
 * Warning kept from the first run: with only 128 hash buckets, collisions made distinct topics look alike,
 * so prune at 0.85 merged them and topic coverage FELL (61% to 52%) while needle recall rose. A real
 * embedding model also has a high baseline similarity between unrelated texts, so the same failure can
 * happen on the phone. That is why the threshold is measured on real chats and never assumed.
 *
 * What this run is NOT: the chats are synthetic and the embedder is a fake bag-of-words hash, so the
 * numbers prove the machinery and the direction, not a threshold. A threshold ships only after the same
 * harness runs on real chats with the phone's real embedding model.
 */
class ContextPruneEvalTest {
    private class Case(val history: List<ChatMsg>, val topicCount: Int)

    /** Deterministic embedder: counts of hashed words (3+ letters), L2-normalised. */
    private fun embed(text: String): FloatArray {
        val v = FloatArray(2048)
        for (w in text.lowercase().split(Regex("[^a-z0-9]+"))) if (w.length >= 3) v[Math.floorMod(w.hashCode(), 2048)] += 1f
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        if (n > 0f) for (i in v.indices) v[i] /= n
        return v
    }

    private fun makeCase(seed: Int): Case {
        val r = Random(seed)
        val turns = 70
        val needleAt = r.nextInt(turns)
        val h = ArrayList<ChatMsg>()
        h += ChatMsg(Role.SYSTEM, "system header")
        val seen = ArrayList<Int>()
        var next = 0
        for (t in 0 until turns) {
            if (t == needleAt) {
                h += ChatMsg(Role.USER, "Remember that my locker number is 214 please")
                h += ChatMsg(Role.ASSISTANT, "Noted: your locker number is 214 and I will remember it")
                continue
            }
            val topic = if (seen.isNotEmpty() && r.nextInt(100) < 35) seen[r.nextInt(seen.size)] else (next++).also { seen += it }
            val polite = if (r.nextBoolean()) " please" else ""
            h += ChatMsg(Role.USER, "tell me about w${topic}a and w${topic}b w${topic}c$polite")
            h += ChatMsg(Role.ASSISTANT, "Here is what I know about w${topic}a and w${topic}b: w${topic}d is the key point, also w${topic}e and w${topic}f")
        }
        h += ChatMsg(Role.USER, "What is my locker number")
        return Case(h, next)
    }

    private val window = ContextBudget.Window(totalTokens = 2048, reserveOutput = 256)
    /** Thresholds are for the fake embedder only: they say nothing about the real one. */
    private val sweep = listOf(0.70f, 0.80f, 0.90f, 0.95f, 0.99f)
    /**
     * A PLACEHOLDER for the fake embedder, not a chosen threshold. It only lets the harness assert that the
     * machinery works. The sweep above it is scored on the same 300 synthetic chats, so none of these values
     * may be read as tuned or carried to the real embedder: CC.4 is not met until real chats are scored.
     */
    private val placeholderThresholdForFakeEmbedder = 0.95f

    private fun dropOnly(h: List<ChatMsg>): List<ChatMsg> = ContextBudget.fit(h, window).history

    private fun pruneThenDrop(duplicateAt: Float): (List<ChatMsg>) -> List<ChatMsg> = { h ->
        val cache = HashMap<String, FloatArray>()
        val vectorOf = { g: ContextPrune.Group -> cache.getOrPut(ContextPrune.groupText(h, g)) { embed(ContextPrune.groupText(h, g)) } }
        ContextBudget.fit(ContextPrune.dropDuplicates(h, vectorOf, duplicateAt).history, window).history
    }

    private class Score(val recall: Double, val coverage: Double, val keptTurns: Double)

    private fun score(cases: List<Case>, strategy: (List<ChatMsg>) -> List<ChatMsg>): Score {
        var hit = 0
        var cov = 0.0
        var kept = 0.0
        val topic = Regex("w(\\d+)a")
        for (c in cases) {
            val out = strategy(c.history)
            assertEquals("system header must stay", c.history.first(), out.first())
            assertEquals("last question must stay", c.history.last(), out.last())
            if (out.any { it.content.contains("locker number is 214") }) hit++
            cov += out.mapNotNull { topic.find(it.content)?.groupValues?.get(1) }.toSet().size.toDouble() / c.topicCount
            kept += out.count { it.role == Role.USER } - 1
        }
        return Score(hit.toDouble() / cases.size, cov / cases.size, kept / cases.size)
    }

    @Test fun prune_then_drop_keeps_more_of_what_matters_than_drop_only_on_synthetic_chats() {
        val cases = (1..300).map { makeCase(it) }
        val strategies = linkedMapOf<String, (List<ChatMsg>) -> List<ChatMsg>>("drop-only (today)" to ::dropOnly)
        for (t in sweep) strategies["prune (%.2f) + drop".format(t)] = pruneThenDrop(t)
        val scores = strategies.mapValues { score(cases, it.value) }
        println("EVAL cases=${cases.size} window=${window.totalTokens} input budget=${window.inputBudget} (synthetic chats, fake embedder)")
        for ((name, s) in scores) println("EVAL %-26s needle recall %5.1f%%  topic coverage %5.1f%%  turns kept %4.1f".format(name, s.recall * 100, s.coverage * 100, s.keptTurns))
        val base = scores.getValue("drop-only (today)")
        val pruned = scores.getValue("prune (%.2f) + drop".format(placeholderThresholdForFakeEmbedder))
        assertTrue("machinery check: prune must not lose needle recall here", pruned.recall >= base.recall)
        assertTrue("machinery check: prune must not lose topic coverage here", pruned.coverage >= base.coverage)
    }
}
