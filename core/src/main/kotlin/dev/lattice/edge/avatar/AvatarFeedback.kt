package dev.lattice.edge.avatar

import dev.lattice.edge.ime.Macro
import dev.lattice.edge.model.EngineId

/** What the user did with an answer (#116). */
enum class FeedbackKind { KEPT, PINNED, RETRIED, DISMISSED }

/** Which kind of engine answered. Never a model name or an address. */
enum class RouteTag {
    LOCAL, REMOTE;

    companion object {
        /** The tag for the engine that answered; null when no engine started. */
        fun of(engine: EngineId?): RouteTag? = engine?.let { if (it.local) LOCAL else REMOTE }
    }
}

/**
 * Picks the engine of one ask from the shared streaming state (#116). When the ask was queued behind
 * another reply, the engines seen before that reply ends (state goes idle) belong to the other reply
 * and are skipped. If the idle moment is never seen, [engine] stays null (no route) rather than wrong.
 */
class AskEngineWatch(queued: Boolean) {
    private var ownTurn = !queued
    var engine: EngineId? = null
        private set

    /** One value of the streaming state: [running] false when idle, [engine] the engine streaming now. */
    fun observe(running: Boolean, engine: EngineId?) {
        if (!running) { ownTurn = true; return }
        if (ownTurn && engine != null) this.engine = engine
    }
}

/** How long an answer was on screen before the user acted. Separates an accidental flick from a deliberate close. */
enum class DwellBucket {
    UNDER_2S, FROM_2S_TO_10S, OVER_10S;

    companion object {
        const val SHORT_MS = 2_000L
        const val LONG_MS = 10_000L

        fun of(dwellMs: Long): DwellBucket = when {
            dwellMs < SHORT_MS -> UNDER_2S
            dwellMs <= LONG_MS -> FROM_2S_TO_10S
            else -> OVER_10S
        }
    }
}

/**
 * One feedback event. Enums and numbers only: the type holds no prompt, no answer and no other text,
 * and a test checks its constructor for any string-like parameter. Events stay on the device (memory
 * and the debug log).
 */
data class FeedbackEvent(
    val kind: FeedbackKind,
    val answerSeq: Long,
    val atMs: Long,
    val route: RouteTag?,
    val macro: Macro?,
    val dwell: DwellBucket,
)

/** Reward per kind for online adaptation. A table, so a consumer can change it. */
class FeedbackRewards(private val table: Map<FeedbackKind, Double> = DEFAULT) {
    /** Reward of [event]; a Dismissed under 2 s counts 0 because it is often an accidental touch. */
    fun of(event: FeedbackEvent): Double =
        if (event.kind == FeedbackKind.DISMISSED && event.dwell == DwellBucket.UNDER_2S) 0.0
        else table[event.kind] ?: DEFAULT.getValue(event.kind)

    companion object {
        val DEFAULT: Map<FeedbackKind, Double> = mapOf(
            FeedbackKind.KEPT to 1.0,
            FeedbackKind.PINNED to 1.0,
            FeedbackKind.RETRIED to -1.0,
            FeedbackKind.DISMISSED to -0.5,
        )
    }
}

/**
 * Decides which feedback events an answer produces. One answer, one judgement:
 *  - Kept and Pinned may both fire, once each.
 *  - A close after Kept or Pinned emits nothing, so copy-then-close is not negative.
 *  - Retried supersedes Dismissed; after Retried a close emits nothing.
 *  - Once the answer is closed (by the user or the system) it cannot be Retried: a dismissed answer is judged once.
 *  - A close the system made (rotation, screen guard, resize, Open app) emits nothing; see [closed].
 *  - An error answer emits nothing.
 * Calls for a stale answer (not the one begun last) are ignored. Emitted events go to [recent], a
 * bounded in-memory list, and to [sink] (for example a debug log line built with [describe]).
 */
class FeedbackLedger(private val sink: (FeedbackEvent) -> Unit = {}) {
    private var seq = -1L
    private var shownAtMs = 0L
    private var failed = true
    private var route: RouteTag? = null
    private var macro: Macro? = null
    private var kept = false
    private var pinned = false
    private var retried = false
    private var dismissed = false
    private var closed = false
    private val events = ArrayDeque<FeedbackEvent>()

    /** Events so far, oldest first, at most [MAX_EVENTS]. */
    fun recent(): List<FeedbackEvent> = events.toList()

    /** A new answer appeared (or an error row, with [failed] true). */
    fun begin(answerSeq: Long, nowMs: Long, failed: Boolean, route: RouteTag?, macro: Macro?) {
        seq = answerSeq
        shownAtMs = nowMs
        this.failed = failed
        this.route = route
        this.macro = macro
        kept = false; pinned = false; retried = false; dismissed = false; closed = false
    }

    fun kept(answerSeq: Long, nowMs: Long): FeedbackEvent? {
        if (!live(answerSeq) || kept) return null
        kept = true
        return emit(FeedbackKind.KEPT, nowMs)
    }

    fun pinned(answerSeq: Long, nowMs: Long): FeedbackEvent? {
        if (!live(answerSeq) || pinned) return null
        pinned = true
        return emit(FeedbackKind.PINNED, nowMs)
    }

    fun retried(answerSeq: Long, nowMs: Long): FeedbackEvent? {
        if (!live(answerSeq) || retried || dismissed || closed) return null
        retried = true
        return emit(FeedbackKind.RETRIED, nowMs)
    }

    /** The panel closed. Emits only when the answer was neither kept, pinned, retried nor already dismissed. */
    fun dismissed(answerSeq: Long, nowMs: Long): FeedbackEvent? {
        if (!live(answerSeq) || kept || pinned || retried || dismissed || closed) return null
        dismissed = true
        return emit(FeedbackKind.DISMISSED, nowMs)
    }

    /**
     * The panel closed. A [userInitiated] close is a [dismissed]; a system close (rotation, screen guard,
     * bubble resize, Open app) emits nothing, so it adds no noise. Either way the answer is closed and
     * can no longer be Retried.
     */
    fun closed(answerSeq: Long, nowMs: Long, userInitiated: Boolean): FeedbackEvent? {
        if (!live(answerSeq)) return null
        val e = if (userInitiated) dismissed(answerSeq, nowMs) else null
        closed = true
        return e
    }

    private fun live(answerSeq: Long) = answerSeq == seq && !failed

    private fun emit(kind: FeedbackKind, nowMs: Long): FeedbackEvent {
        val e = FeedbackEvent(kind, seq, nowMs, route, macro, DwellBucket.of(nowMs - shownAtMs))
        events.addLast(e)
        while (events.size > MAX_EVENTS) events.removeFirst()
        sink(e)
        return e
    }

    companion object {
        const val MAX_EVENTS = 200

        /** One debug-log line for [event]. Enum names and numbers only. */
        fun describe(event: FeedbackEvent, rewards: FeedbackRewards = FeedbackRewards()): String =
            "feedback kind=${event.kind} seq=${event.answerSeq} route=${event.route ?: "NONE"} " +
                "macro=${event.macro ?: "NONE"} dwell=${event.dwell} reward=${rewards.of(event)}"
    }
}
