package dev.lattice.edge.dream

import android.os.SystemClock
import dev.lattice.edge.data.MessageDao
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.NanoEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.screen.LocalOnlyRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The background model (Chi 2026-12-17: "a model for running and a model running in the background for active
 * context compression and memory formation"). It first asks the chat model's own weights through a second
 * conversation ([GemmaEngine.background]: shared weights, run between turns, steps aside for a chat turn) and
 * falls back to Gemini Nano on AICore. It never loads a model and never goes off the phone.
 * One job at a time ([mutex]); [status] is one line for Status > Debug (engine and timing, never text).
 */
class BackgroundModel(
    private val gemma: GemmaEngine,
    private val nano: NanoEngine,
    private val debugLog: DebugLog? = null,
    /** Memory check for the second conversation (#145, [dev.lattice.edge.engine.MemoryAdmission.secondConversation]); null to go ahead. */
    private val admitSecond: (contextTokens: Int) -> String? = { null },
) {
    data class Result(val text: String, val engine: String, val ms: Long)

    private val mutex = Mutex()
    private val _status = MutableStateFlow("Not used yet")
    val status: StateFlow<String> = _status

    /** [prompt]'s answer from the shared Gemma weights, else Nano; null when neither answers. */
    suspend fun run(prompt: String, maxTokens: Int, job: String): Result? = mutex.withLock {
        val t0 = SystemClock.elapsedRealtime()
        val viaGemma = runCatching { gemma.background(prompt, maxTokens, admitSecond) }.getOrElse { if (it is CancellationException) throw it else null }
        val result = if (viaGemma != null) {
            Result(viaGemma, ENGINE_GEMMA, SystemClock.elapsedRealtime() - t0)
        } else {
            val t1 = SystemClock.elapsedRealtime()
            nanoText(prompt)?.let { Result(it, ENGINE_NANO, SystemClock.elapsedRealtime() - t1) }
        }
        val refusal = gemma.backgroundRefusal?.let { " (second conversation refused: ${it.take(60)})" }.orEmpty()
        _status.value = result?.let { "Last job $job on ${it.engine}, ${it.ms} ms$refusal" } ?: "Last job $job: no background model answered$refusal"
        debugLog?.add("background", result?.engine, result?.ms, detail = "$job chars=${result?.text?.length ?: 0}$refusal")
        result
    }

    /** One request on the shared Gemma weights only, with the same memory check (the Debug measurement). */
    suspend fun gemmaOnly(prompt: String, maxTokens: Int): String? = gemma.background(prompt, maxTokens, admitSecond)

    /** One request on Gemini Nano; null when Nano is not available or fails. */
    suspend fun nanoText(prompt: String): String? {
        if (!nano.available()) return null
        val out = StringBuilder()
        var failed = false
        nano.stream(listOf(ChatMsg(Role.USER, prompt)), emptyList()).collect { ev ->
            when (ev) {
                is ChatEvent.Token -> out.append(ev.text)
                is ChatEvent.Error -> failed = true
                else -> Unit
            }
        }
        return if (failed) null else out.toString().trim().ifEmpty { null }
    }

    companion object {
        const val ENGINE_GEMMA = "gemma-background"
        const val ENGINE_NANO = "nano"
    }
}

/**
 * Memory formation while chatting: after a chat turn, in the gap before the next one, the background model
 * reads the newest exchanges and proposes facts ([MemoryFormation]). Every fact is a PENDING proposal in
 * memory_proposals; nothing becomes memory until Chi taps Keep (learning loop, 2026-12-09).
 * Left out: private-mode rows, screen rows (marked on-device only), error rows, and anything at or below
 * the dream cutoff. Runs only when Settings > Learning > "Learn while chatting" is on.
 */
class LiveMemoryFormer(
    private val scope: CoroutineScope,
    private val model: BackgroundModel,
    private val messages: MessageDao,
    private val records: suspend () -> List<dev.lattice.edge.memory.MemoryRecord>,
    private val store: DreamStore,
    private val settings: SettingsRepository,
    private val debugLog: DebugLog? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Call after a chat turn's reply is stored. Returns at once; the work runs in [scope] after [GAP_MS]. */
    fun afterTurn(sessionId: Long) {
        if (!busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                delay(GAP_MS)
                if (!settings.dreamSettings().learnWhileChatting) return@launch
                withTimeoutOrNull(JOB_TIMEOUT_MS) { form(sessionId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                debugLog?.add("background", detail = "memory formation failed: ${e.javaClass.simpleName}")
            } finally {
                busy.set(false)
            }
        }
    }

    private suspend fun form(sessionId: Long) {
        val cutoff = settings.dreamCutoffMessageId() ?: 0L
        val exchanges = exchanges(messages.sessionRows(sessionId).filter { it.id > cutoff })
        if (exchanges.isEmpty()) return
        val known = records().filter { it.active }.associate { it.key to MemoryText.of(it) }
        val prompt = MemoryFormation.prompt(exchanges, known.keys)
        val now = clock()
        val answer = model.run(prompt, MAX_TOKENS, "memory") ?: return
        val proposals = MemoryFormation.parse(answer.text, exchanges, known)
        val runId = store.startRun(now, MemoryFormation.TRIGGER, answer.engine, constraintsMet = true)
        var made = 0
        for (p in proposals) {
            val past = store.pastProposals(ProposalKind.MEMORY_FACT, p.key, p.identityHash)
            if (RejectionRule.check(NewProposal(ProposalKind.MEMORY_FACT, p.key, p.identityHash), past, now, now) != null) continue
            store.insertProposal(MemoryFormation.row(p, runId, now))
            made++
        }
        store.finishRun(
            runId,
            DreamRunRecord(
                startedAt = now, endedAt = clock(), trigger = MemoryFormation.TRIGGER, engine = answer.engine, constraintsMet = true,
                promptTextSent = "", rawOutputMasked = "", inputCounts = "exchanges=${exchanges.size}",
                proposalsMade = made, discardedJson = "{}", outcome = DreamOutcome.COMPLETED, errorText = null,
            ),
        )
        debugLog?.add("background", answer.engine, answer.ms, detail = "memory proposals=$made of ${proposals.size}")
    }

    /**
     * USER rows paired with the reply after them; private, on-device-only and error turns left out. Chat rows
     * have no attachment field: a screen turn, with or without its picture description, is the only kind that
     * carries outside content, and it is marked on-device only ([LocalOnlyRows]), so it is left out here.
     */
    private fun exchanges(rows: List<MessageEntity>): List<FormationExchange> {
        val out = ArrayList<FormationExchange>()
        for ((i, r) in rows.withIndex()) {
            if (r.role != Role.USER.name || r.isPrivate || LocalOnlyRows.isMarked(r.routeReason)) continue
            val reply = rows.getOrNull(i + 1)?.takeIf { it.role == Role.ASSISTANT.name && !it.isError && !it.isPrivate && !LocalOnlyRows.isMarked(it.routeReason) } ?: continue
            out += FormationExchange(r.id, r.content, reply.content)
        }
        return out.takeLast(MemoryFormation.MAX_EXCHANGES)
    }

    companion object {
        /** Wait after a reply before forming memories, so a quick follow-up message goes first. */
        const val GAP_MS = 2_000L
        const val JOB_TIMEOUT_MS = 30_000L
        const val MAX_TOKENS = 160
    }
}

/** A record's value as plain text (a JSON string's content, anything else as JSON). */
internal object MemoryText {
    fun of(r: dev.lattice.edge.memory.MemoryRecord): String = DreamRecordMapper.valueText(r)
}
