package dev.lattice.edge.data.memory

import dev.lattice.edge.data.MemoryProposalDao
import dev.lattice.edge.data.MemoryProposalEntity
import dev.lattice.edge.dream.MemoryFormation
import dev.lattice.edge.dream.ProposalKind
import dev.lattice.edge.dream.ProposalStatus
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** One pending memory fact as Memory > Suggestions shows it. */
data class MemorySuggestion(val id: Long, val key: String, val value: String, val createdAt: Long)

/**
 * Memory > Suggestions: the facts the background model proposed while chatting (dev.lattice.edge.dream.LiveMemoryFormer).
 * Keep writes the fact as Chi's own memory (explicit_user_input, the learning loop's rule: an accepted
 * proposal is Chi's word); Dismiss rejects it, and [RejectionRule] keeps it from coming back for 30 days.
 */
class MemorySuggestions(
    private val proposals: MemoryProposalDao,
    private val memory: MemoryStoreRepository,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    val pending: Flow<List<MemorySuggestion>> = proposals.observeByStatus(ProposalStatus.PENDING)
        .map { rows -> rows.filter { it.kind == ProposalKind.MEMORY_FACT }.mapNotNull(::suggestionOf) }

    /** Saves the fact ([value] may be Chi's edit). False when the store refused it; the proposal then stays pending. */
    suspend fun keep(s: MemorySuggestion, value: String): Boolean {
        val text = value.trim()
        if (text.isEmpty()) return false
        val res = memory.create(
            MemoryCreateRequest(
                namespace = MemoryFormation.NAMESPACE,
                key = s.key,
                value = JsonPrimitive(text),
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = "suggestion:${s.id}",
                actorRole = ACTOR,
            ),
        )
        if (res !is MemoryResult.Success) return false
        val status = if (text == s.value) ProposalStatus.ACCEPTED else ProposalStatus.EDITED_ACCEPTED
        proposals.decide(s.id, status, clock(), res.value.recordId)
        return true
    }

    suspend fun dismiss(s: MemorySuggestion) {
        proposals.decide(s.id, ProposalStatus.REJECTED, clock(), null)
    }

    private fun suggestionOf(p: MemoryProposalEntity): MemorySuggestion? = runCatching {
        val o = Json.parseToJsonElement(p.payloadJson) as JsonObject
        MemorySuggestion(p.id, o.getValue("key").jsonPrimitive.content, o.getValue("value").jsonPrimitive.content, p.createdAt)
    }.getOrNull()

    private companion object {
        const val ACTOR = "user"
    }
}
