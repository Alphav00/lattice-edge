package dev.lattice.edge.dream

import dev.lattice.edge.model.EngineId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/** Why a dream did not start, or ended early. Stored in the journal as [name]. */
enum class DreamRefusal {
    CHAT_STREAMING,
    RECENT_CHAT,
    ALREADY_RUNNING,
    NO_CUTOFF,
    DREAMING_OFF,
    ENGINE_NOT_GEMMA,
    GEMMA_NOT_INSTALLED,
    OPEN_WEBUI_NOT_ALLOWED,
    OPEN_WEBUI_UNHEALTHY,
    METERED_NETWORK,
}

/** The cancellation a chat turn sends to a running dream that holds Gemma. */
class DreamPreemptedException : CancellationException("a chat turn took the model")

/**
 * Chat always wins the model (brief F2). Every chat path that can run Gemma (ChatRepository.send, the
 * keyboard) calls [chatStarted] before it routes and [chatEnded] when it is done. [chatStarted] cancels
 * a running dream that holds Gemma; a dream on Open WebUI does not hold the model and keeps running.
 * A dream may start only when no chat turn is streaming and the last one ended at least [quietMillis] ago.
 * In-memory: a new process has had no chat turn, so it starts quiet.
 */
class DreamLease(
    private val clock: () -> Long = System::currentTimeMillis,
    val quietMillis: Long = QUIET_MILLIS,
) {
    private val lock = Any()
    private var chatTurns = 0
    private var lastChatAt = 0L
    private var dreamJob: Job? = null
    private var dreamHoldsGemma = false
    private var preempted: Job? = null

    fun chatStarted() {
        val victim: Job?
        synchronized(lock) {
            chatTurns++
            lastChatAt = clock()
            victim = dreamJob?.takeIf { dreamHoldsGemma && it.isActive }
            if (victim != null) preempted = victim
        }
        victim?.cancel(DreamPreemptedException())
    }

    fun chatEnded() {
        synchronized(lock) {
            chatTurns = (chatTurns - 1).coerceAtLeast(0)
            lastChatAt = clock()
        }
    }

    /** Null when [job] now holds the lease; else why it may not start. */
    fun tryAcquire(job: Job, engine: EngineId): DreamRefusal? = synchronized(lock) {
        when {
            chatTurns > 0 -> DreamRefusal.CHAT_STREAMING
            lastChatAt > 0L && clock() - lastChatAt < quietMillis -> DreamRefusal.RECENT_CHAT
            dreamJob?.isActive == true -> DreamRefusal.ALREADY_RUNNING
            else -> {
                dreamJob = job
                dreamHoldsGemma = engine == EngineId.GEMMA
                if (preempted === job) preempted = null
                null
            }
        }
    }

    fun release(job: Job) {
        synchronized(lock) {
            if (dreamJob === job) { dreamJob = null; dreamHoldsGemma = false }
        }
    }

    /** True when [job] was cancelled by [chatStarted]. */
    fun wasPreempted(job: Job): Boolean = synchronized(lock) { preempted === job }

    val chatStreaming: Boolean get() = synchronized(lock) { chatTurns > 0 }

    companion object {
        const val QUIET_MILLIS: Long = 10L * 60 * 1000
    }
}

/** What the dream engine gate sees; the app fills it from settings, the coordinator and the network. */
data class DreamEngineFacts(
    val settings: DreamSettings,
    /** The heavy local engine the coordinator holds now, or the user's Local pick; null when none. */
    val activeLocal: EngineId?,
    val gemmaInstalled: Boolean,
    val unmetered: Boolean,
    val owuiHealthy: Boolean,
)

sealed interface DreamEngineDecision {
    data class Run(val engine: EngineId, val cloud: Boolean) : DreamEngineDecision
    data class Refuse(val reason: DreamRefusal) : DreamEngineDecision
}

/**
 * Picks the one engine a run uses, before any text is built (it never changes mid-run). On-device means
 * Gemma only, and only when no other local engine is active (dreaming never makes the coordinator
 * release GGUF). Open WebUI needs its own switch, an unmetered network and a healthy server.
 */
object DreamEngineGate {
    fun decide(f: DreamEngineFacts): DreamEngineDecision = when (f.settings.engine) {
        DreamEngineChoice.ON_DEVICE -> when {
            f.activeLocal != null && f.activeLocal != EngineId.GEMMA -> DreamEngineDecision.Refuse(DreamRefusal.ENGINE_NOT_GEMMA)
            !f.gemmaInstalled -> DreamEngineDecision.Refuse(DreamRefusal.GEMMA_NOT_INSTALLED)
            else -> DreamEngineDecision.Run(EngineId.GEMMA, cloud = false)
        }
        DreamEngineChoice.OPEN_WEBUI -> when {
            !f.settings.allowOpenWebUi -> DreamEngineDecision.Refuse(DreamRefusal.OPEN_WEBUI_NOT_ALLOWED)
            !f.unmetered -> DreamEngineDecision.Refuse(DreamRefusal.METERED_NETWORK)
            !f.owuiHealthy -> DreamEngineDecision.Refuse(DreamRefusal.OPEN_WEBUI_UNHEALTHY)
            else -> DreamEngineDecision.Run(EngineId.OWUI, cloud = true)
        }
    }
}
