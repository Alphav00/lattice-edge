package dev.lattice.edge.chat

import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryContextBlock
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.ReactionTurn
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.RouteRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Adds Memory Store context to a chat turn. The records are read off the main thread on every turn
 * and turned into per-engine blocks ([MemoryContext.blocks]); the Router attaches them. The Debug
 * panel gets counts only, never memory text, emoji meanings or reactions (#61).
 *
 * [reactions] (emoji lexicon and the reaction on the previous reply) is read on the same turn, only
 * while memory is on; null from it, or no lambda, adds nothing. A failed reactions read leaves the
 * records block as it would be without reactions.
 *
 * [privateNotes] (the text of live private scratch pad notes) is read on every turn, memory on or off:
 * its masking set ([MemoryContext.privateNoteValues]) joins the turn's local-only values, so the Router
 * keeps web and MCP tools off for a turn that holds a private note. No note text reaches the Debug panel.
 */
class ChatMemory(
    private val records: suspend () -> List<MemoryRecord>,
    private val debugLog: DebugLog? = null,
    private val clock: () -> Instant = { Instant.now() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val reactions: (suspend () -> ReactionTurn?)? = null,
    private val privateNotes: (suspend () -> List<String>)? = null,
    /**
     * Semantic search (MemorySearchIndex): record id to similarity with the turn's question, or null
     * when search cannot run. Null from it, a failure, or no lambda keeps the newest-first order.
     */
    private val relevance: (suspend (records: List<MemoryRecord>, question: String, now: Instant) -> Map<String, Float>?)? = null,
) {
    /**
     * [req] with its memory blocks set; [req] itself when nothing is selected and no private note
     * needs masking. With [enabled] false the blocks are empty and carry only the private note masks.
     */
    suspend fun attach(req: RouteRequest, enabled: Boolean): RouteRequest {
        val masked = privateNoteMasks()
        if (!enabled) {
            return if (masked.isEmpty()) req else req.copy(memory = EMPTY_BLOCKS.withMasked(masked))
        }
        // The read, the selection and the rendering all run on [io], never on the caller's (Main) thread.
        val turn = try {
            reactions?.let { read -> withContext(io) { read() } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog?.add("memory", detail = "reactions read failed: ${e.javaClass.simpleName}")
            null
        }
        val blocks = try {
            withContext(io) {
                val all = records()
                val now = clock()
                MemoryContext.blocks(
                    all, now, reactions = turn, relevance = relevanceOf(all, req, now),
                    maxCharsLocal = MemoryContext.localMaxChars(req.contextTokens),
                )
            }.withMasked(masked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog?.add("memory", detail = "read failed: ${e.javaClass.simpleName}")
            return if (masked.isEmpty()) req else req.copy(memory = EMPTY_BLOCKS.withMasked(masked))
        }
        debugLog?.add(
            "memory",
            detail = "local ${blocks.local.used} (+${blocks.local.omitted} over cap), " +
                "nano ${blocks.nano.used}, wiki ${blocks.local.wikiUsed}" +
                (if (turn != null) ", lexicon ${blocks.local.lexiconUsed}, last reaction ${if (blocks.lastReaction) 1 else 0}" else ""),
        )
        return if (blocks.local.isEmpty && blocks.localOnlyValues.isEmpty()) req else req.copy(memory = blocks)
    }

    /** Search scores for the last user message of [req]; null without [relevance], without a question, or on failure. */
    private suspend fun relevanceOf(all: List<MemoryRecord>, req: RouteRequest, now: Instant): Map<String, Float>? {
        val search = relevance ?: return null
        val question = req.history.lastOrNull { it.role == Role.USER }?.content?.takeIf { it.isNotBlank() } ?: return null
        return try {
            search(all, question, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog?.add("memory", detail = "search failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * The masking set of the live private notes, empty without [privateNotes]. A failed read is
     * logged by type only and masks nothing.
     */
    private suspend fun privateNoteMasks(): Set<String> {
        val read = privateNotes ?: return emptySet()
        return try {
            withContext(io) { MemoryContext.privateNoteValues(read()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog?.add("memory", detail = "private notes read failed: ${e.javaClass.simpleName}")
            emptySet()
        }
    }

    private companion object {
        val EMPTY_BLOCKS = MemoryContextBlocks(MemoryContextBlock.EMPTY, MemoryContextBlock.EMPTY)
    }
}

/** Pulls the "memory: N" part out of a stored routeReason, as "memory: N". */
fun memoryNoteOf(routeReason: String?): String? =
    routeReason?.split("; ")?.firstOrNull { it.startsWith(MEMORY_PREFIX) }

internal const val MEMORY_PREFIX = "memory: "

/**
 * CC.3: "N older" (exchanges summarised) when the answering engine got older exchanges as an on-phone summary, from the
 * "summarised: N" part of the route reason; null otherwise.
 */
fun summaryNoteOf(routeReason: String?): String? =
    routeReason?.split("; ")?.firstOrNull { it.startsWith(SUMMARY_PREFIX) }
        ?.removePrefix(SUMMARY_PREFIX)?.toIntOrNull()?.let { "$it older" }

internal const val SUMMARY_PREFIX = "summarised: "
