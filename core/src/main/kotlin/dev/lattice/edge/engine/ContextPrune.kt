package dev.lattice.edge.engine

import dev.lattice.edge.memory.MemorySearch
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Prune rules for a chat history that does not fit its window (CC.1). Pure rules: no model, no Android.
 * The caller supplies the vectors (the phone embeds each turn once and caches it by message id), so a
 * phone without an embedding model passes none and every rule here changes nothing.
 *
 * Nothing here decides *when* to run; CC.3 runs it only for a history that would not fit, and
 * [ContextBudget.fit] still does the final fitting. What these rules may touch is exactly what
 * [ContextBudget.fit] may already drop: turn groups before the last USER message. SYSTEM messages
 * (system header, memory block, screen block), the last USER message and anything after it are never
 * touched, and a group goes whole or stays whole, so a reply is never left without its question.
 *
 * Not here, on purpose (CC.3 wires them): caching each turn's vector by message id through the phone's
 * embedder, running only for a history that would not fit, and the no-model / no-download path (no vectors
 * given means nothing is pruned).
 *
 * Thresholds are parameters, measured on real embeddings by the CC.4 evaluation ([DUPLICATE_AT],
 * [RELEVANT_AT]; fixtures/context-eval, scripts/context_eval_embed.py); a fake embedder says nothing about them.
 */
object ContextPrune {
    /**
     * Rule 1 threshold, measured with EmbeddingGemma-300m (retrieval-query prompt, 768 dims) on the CC.4
     * fixture: re-asked questions score 0.757 at least (median 0.924); the closest different-topic pair
     * ("sort a list" vs "sort a dict") scores 0.570. 0.80 merges 98.6 % of re-asks and no different topic.
     */
    const val DUPLICATE_AT = 0.80f

    /**
     * Rule 2 threshold, same model and fixture: a question scores 0.549 at least (median 0.653) against the
     * turn that holds its answer and 0.348 at most against any other turn. 0.45 sits between the two.
     */
    const val RELEVANT_AT = 0.45f

    /** One turn group: a USER message and the replies that follow it, as indices into the history. */
    data class Group(val indices: List<Int>) {
        val first: Int get() = indices.first()
    }

    data class Result(val history: List<ChatMsg>, val removedGroups: Int, val removedMessages: Int) {
        val pruned: Boolean get() = removedGroups > 0
    }

    /**
     * The text to embed for [group]: its messages joined, cut to [MemorySearch.MAX_TEXT_CHARS]. The cut
     * keeps the start, so a long reply is represented by the question and the first part of the answer.
     */
    fun groupText(history: List<ChatMsg>, group: Group): String =
        MemorySearch.cutText(group.indices.joinToString(" ") { history[it].content })

    /**
     * The turn groups the rules may remove, oldest first: USER/ASSISTANT messages before the last USER
     * message, grouped as [ContextBudget.fit] groups them. A group that starts with a reply has lost its
     * question ([ContextBudget.fit] never keeps one at the front), so it is not a candidate here either.
     */
    fun candidates(history: List<ChatMsg>): List<Group> {
        val lastUser = history.indexOfLast { it.role == Role.USER }
        if (lastUser < 0) return emptyList()
        val groups = ArrayList<MutableList<Int>>()
        for (i in 0 until lastUser) {
            val role = history[i].role
            if (role != Role.USER && role != Role.ASSISTANT) continue
            if (role == Role.USER || groups.isEmpty()) groups += mutableListOf(i) else groups.last() += i
        }
        return groups.filter { history[it.first()].role == Role.USER }.map { Group(it) }
    }

    /** The current turn: the last USER message and everything after it. Never removed. */
    fun tail(history: List<ChatMsg>): Group? {
        val lastUser = history.indexOfLast { it.role == Role.USER }
        return if (lastUser < 0) null else Group((lastUser until history.size).toList())
    }

    /**
     * Rule 1: drop a candidate group that is a near-duplicate of a NEWER candidate group that stays, so the
     * newest wording is kept. A group with no vector is kept and is not compared against.
     * [duplicateAt] must be in (0, 1].
     *
     * The current turn is deliberately NOT a comparison point: it is only the new question, with no answer
     * yet, so an older exchange that asked the same thing holds the very answer the user is asking for
     * again. Dropping it would lose that answer exactly when it is needed. Relevance to the current question
     * is Rule 2's job ([fillOrder]), which ranks such a group first instead of removing it.
     */
    fun dropDuplicates(history: List<ChatMsg>, vectorOf: (Group) -> FloatArray?, duplicateAt: Float): Result {
        require(duplicateAt > 0f && duplicateAt <= 1f) { "duplicateAt must be in (0, 1]: $duplicateAt" }
        val candidates = candidates(history)
        if (candidates.isEmpty()) return Result(history, 0, 0)
        val keptVectors = ArrayList<FloatArray>()
        val remove = BooleanArray(history.size)
        var removedGroups = 0
        for (g in candidates.asReversed()) {
            val v = vectorOf(g) ?: continue
            if (keptVectors.any { MemorySearch.cosine(it, v) >= duplicateAt }) {
                g.indices.forEach { remove[it] = true }
                // The tool results of this exchange go with it; a tool result must not outlive its call.
                for (i in g.first until nextUser(history, g.first)) if (history[i].role == Role.TOOL) remove[i] = true
                removedGroups++
            } else {
                keptVectors += v
            }
        }
        if (removedGroups == 0) return Result(history, 0, 0)
        val out = history.filterIndexed { i, _ -> !remove[i] }
        return Result(out, removedGroups, history.size - out.size)
    }

    /** The index of the first USER message after [from], or the end of the history. */
    private fun nextUser(history: List<ChatMsg>, from: Int): Int {
        for (i in from + 1 until history.size) if (history[i].role == Role.USER) return i
        return history.size
    }

    private class Scored(val group: Group, val score: Float?, val age: Int)

    /**
     * Rule 2: the order in which candidate groups should be kept when room is short. Groups scoring at
     * least [relevantAt] against the current question [query] come first, best first (the newer one on a
     * tie); the rest follow newest first. With no [query] it is plain newest first, which is what
     * [ContextBudget.fit] does today. A group with no vector counts as not relevant.
     */
    fun fillOrder(history: List<ChatMsg>, vectorOf: (Group) -> FloatArray?, query: FloatArray?, relevantAt: Float): List<Group> {
        require(relevantAt > 0f && relevantAt <= 1f) { "relevantAt must be in (0, 1]: $relevantAt" }
        val candidates = candidates(history)
        if (query == null) return candidates.asReversed()
        val scored = candidates.mapIndexed { age, g -> Scored(g, vectorOf(g)?.let { MemorySearch.cosine(query, it) }, age) }
        val relevant = scored.filter { it.score != null && it.score >= relevantAt }
            .sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.age })
        val rest = scored.filterNot { it.score != null && it.score >= relevantAt }.sortedByDescending { it.age }
        return (relevant + rest).map { it.group }
    }

    /** Only the relevant head of [fillOrder]: groups scoring at least [relevantAt], best first. */
    fun relevant(history: List<ChatMsg>, vectorOf: (Group) -> FloatArray?, query: FloatArray, relevantAt: Float): List<Group> {
        require(relevantAt > 0f && relevantAt <= 1f) { "relevantAt must be in (0, 1]: $relevantAt" }
        return candidates(history)
            .mapIndexedNotNull { age, g -> vectorOf(g)?.let { Scored(g, MemorySearch.cosine(query, it), age) } }
            .filter { it.score!! >= relevantAt }
            .sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.age })
            .map { it.group }
    }
}
