package dev.lattice.edge.chat

import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.router.RouteRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Adds Memory Store context to a chat turn. The records are read off the main thread on every turn
 * and turned into per-engine blocks ([MemoryContext.blocks]); the Router attaches them. The Debug
 * panel gets counts only, never memory text (#61).
 */
class ChatMemory(
    private val records: suspend () -> List<MemoryRecord>,
    private val debugLog: DebugLog? = null,
    private val clock: () -> Instant = { Instant.now() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** [req] with its memory blocks set; [req] itself when [enabled] is false, the read fails or nothing is selected. */
    suspend fun attach(req: RouteRequest, enabled: Boolean): RouteRequest {
        if (!enabled) return req
        // The read, the selection and the rendering all run on [io], never on the caller's (Main) thread.
        val blocks = try {
            withContext(io) { MemoryContext.blocks(records(), clock()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog?.add("memory", detail = "read failed: ${e.javaClass.simpleName}")
            return req
        }
        debugLog?.add(
            "memory",
            detail = "local ${blocks.local.used} (+${blocks.local.omitted} over cap), " +
                "nano ${blocks.nano.used}, cloud ${blocks.cloud.used}",
        )
        return if (blocks.local.isEmpty && blocks.localOnlyValues.isEmpty()) req else req.copy(memory = blocks)
    }
}

/** Pulls the "memory: N" part out of a stored routeReason, as "memory: N". */
fun memoryNoteOf(routeReason: String?): String? =
    routeReason?.split("; ")?.firstOrNull { it.startsWith(MEMORY_PREFIX) }

internal const val MEMORY_PREFIX = "memory: "
