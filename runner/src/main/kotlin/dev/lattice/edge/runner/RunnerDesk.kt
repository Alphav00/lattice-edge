package dev.lattice.edge.runner

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A graph the app ships, read from this module's resources. [ask] labels the run's first input. */
enum class RunnerTemplate(val label: String, val ask: String, private val file: String) {
    RELEASE("Release", "The plan", "release-loop.template.json"),
    APP("App or game", "The idea: what it is and who it is for", "ship-app-or-game.template.json"),
    SUMMARY("Summarize", "The page's address", "summarize-page.pc.json");

    fun json(): String = checkNotNull(RunnerTemplate::class.java.getResourceAsStream("/$file")) { "$file is missing from the build." }
        .use { it.readBytes().toString(Charsets.UTF_8) }
}

/** How the waiting step is answered. PASTE: you did the work and paste the result. CHOOSE: pick a path. APPROVE: yes or no. */
enum class StepMode { PASTE, CHOOSE, APPROVE }

/** The step that waits on you. [seen] is the log's length when it was read, so a late tap can never answer a newer step. */
data class PendingStep(
    val nodeId: String, val coord: String, val name: String, val seen: Int, val mode: StepMode, val ask: String,
    /** What the step works on, to copy out or to check before approving. */
    val material: String,
    val choices: List<String>, val canEdit: Boolean, val private: Boolean,
    /** True for writing steps only. A model cannot merge, build or test, so a tool step's result is never drafted. */
    val canDraft: Boolean,
)

data class MyQuest(val id: Int, val text: String, val done: Boolean)

data class DeskState(
    val view: RunnerView,
    val pending: PendingStep?,
    /** A run exists, its log is sound and it has not ended. Only one run is open at a time. */
    val active: Boolean,
    val quests: List<MyQuest>,
    val deck: List<DeckCard>,
    val problem: String? = null,
    /** What a finished run ended with. */
    val result: RunResult? = null,
    /** Read-only advocate advisory for [pending]. Never mutates board state. */
    val advisory: BoardAdvisory? = null,
    /** Verifiable lineage receipts reconstructed from `BOARD_ACTION` records in the active run log. */
    val receipts: List<BoardReceipt> = emptyList(),
    /** Execution receipts logged by wired worker seats (status, elapsed time, timeout bound, spend). */
    val seatReceipts: List<SeatReceipt> = emptyList(),
    /** True when the open run stopped before finishing, so a fresh run can retry it. */
    val retryable: Boolean = false,
)

/** Durable receipt recorded whenever a wired worker seat executes or times out in [RunnerDesk]. */
data class SeatReceipt(
    val thread: String,
    val nodeId: String,
    val seatId: String,
    val status: String,
    val elapsedMs: Long,
    val timeoutMs: Long,
    val tokens: Long,
    val costUsd: Double,
    val timestampMs: Long,
    val detail: String? = null,
)

data class SinkResult(val nodeId: String, val name: String, val text: String, val private: Boolean)

/** What a finished run ended with: every done sink, in graph order. */
data class RunResult(val results: List<SinkResult>) {
    /** The first sink's text, kept for single-sink callers. */
    val text: String get() = results.firstOrNull()?.text.orEmpty()
    val private: Boolean get() = results.isNotEmpty() && results.all { it.private }
}

/**
 * The Runner tab's one writer. A run moves only when [start], [answer] or [stop] is called, which the
 * app does on a tap; nothing is scheduled. When [gemmaSeat] or [extraSeats] are provided, each seat
 * runs behind a bounded wall-clock timeout ([seatTimeoutMs]) and appends a durable [SeatReceipt].
 * Unwired seats continue to hold for a result pasted by hand. Quests and deck edits are the user's
 * own notes beside the run: they never touch the log.
 */
class RunnerDesk(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Optional on-device Gemma worker seat bound to [GEMMA_SEAT_ID]. */
    private val gemmaSeat: Seat? = null,
    /** Additional wired seats keyed by seat id (must be allowed on-device seats). */
    private val extraSeats: Map<String, Seat> = emptyMap(),
    /** Hard timeout bound per seat call, in milliseconds. */
    private val seatTimeoutMs: Long = DEFAULT_SEAT_TIMEOUT_MS,
    /** Monotonic nanosecond clock for elapsed duration measurement (wall [clock] is for timestamps only). */
    private val nanoClock: () -> Long = System::nanoTime,
) {
    init {
        require(seatTimeoutMs in 1L..MAX_SEAT_TIMEOUT_MS) {
            "seatTimeoutMs must be in 1..$MAX_SEAT_TIMEOUT_MS."
        }
        val allowedSeats = AdvocateRules().onDeviceSeats
        for (seatId in extraSeats.keys) {
            require(seatId in allowedSeats) {
                "Seat '$seatId' is not allowed in extraSeats; allowed on-device seats: $allowedSeats."
            }
        }
        require(!(gemmaSeat != null && GEMMA_SEAT_ID in extraSeats)) {
            "Duplicate binding for seat '$GEMMA_SEAT_ID' in both gemmaSeat and extraSeats."
        }
    }

    private val json = Json { prettyPrint = true }
    private val questFile = File(dir, "quests.json")
    private val deckFile = File(dir, "deck.json")
    private val pendingReceiptFile = File(dir, "pending-board-receipt.json")
    private val seatReceiptsFile = File(dir, "seat-receipts.jsonl")
    private val seatReceiptsBackupFile = File(dir, "seat-receipts.jsonl.1")
    private val seatReceiptLockFile = File(dir, "seat-receipts.lock")
    // Single-threaded daemon executor serializes seat calls so a timed-out native call blocks the next until it exits.
    private val seatExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "runner-seat-worker").apply { isDaemon = true }
    }
    private var cachedSimSha: String? = null
    private var cachedSimReport: SimulationReport? = null

    @Synchronized fun load(problem: String? = null): DeskState {
        var note = problem
        fun <T> orNote(fallback: T, read: () -> T): T = try { read() } catch (e: IOException) { note = note ?: e.message; fallback }
        val open = RunnerTabSource.open(dir)
        val view = RunnerTabSource.read(dir)
        val state = if (open != null && view is RunnerView.Ready) Fold(open.graph).fold(open.records) else null
        val edits = orNote(emptyMap()) { readEdits() }
        val cards = (view as? RunnerView.Ready)?.deck ?: RunnerProjection.restingDeck()
        val nextPending = if (open != null && state != null) pending(open, state, view as RunnerView.Ready) else null
        val advisory = if (open != null && nextPending != null) {
            BoardAdvocate.inspect(nextPending, simulateCached(open.graph))
        } else null
        val receipts = open?.records?.mapNotNull { BoardAdvocate.parseReceipt(it) }.orEmpty()
        val seatReceipts = orNote(emptyList()) { readSeatReceipts(open?.thread) }
        return DeskState(
            view = view,
            pending = nextPending,
            active = state != null && !state.absorbing,
            quests = orNote(emptyList()) { readQuests() },
            deck = cards.map { c -> edits[c.index]?.let { c.copy(name = it.name, role = it.role, strong = it.strong, weak = it.weak, edited = true) } ?: c },
            problem = note,
            result = if (open != null && state?.sigma == SpecState.Status.Done) result(open.graph, state) else null,
            advisory = advisory,
            receipts = receipts,
            seatReceipts = seatReceipts,
            retryable = state?.sigma is SpecState.Status.Stopped,
        )
    }

    // ---- The run ------------------------------------------------------------------------------

    @Synchronized fun start(graphJson: String, input: String): DeskState = guarded {
        if (load().active) return@guarded "Stop the open run before you start another."
        if (input.isBlank()) return@guarded "Type what the run starts from first."
        val graph = GraphLoader.load(graphJson).graph ?: return@guarded "The graph file did not pass its check."
        dir.mkdirs()
        val store = FileCheckpointStore(dir)
        var n = clock()
        while (store.read("run-$n").isNotEmpty()) n++
        val thread = "run-$n"
        write(RunnerTabSource.graphFile(dir, thread), graphJson)
        val out = GraphRunner(graph, wiredSeats(thread), store, clock = clock).start(thread, input.trim())
        if (out is RunOutcome.Refused) {
            RunnerTabSource.graphFile(dir, thread).delete()
            return@guarded "This graph was refused before anything ran: " + (out.report.graphFindings + out.report.steps.filter { it.verdict == Verdict.REFUSE }.flatMap { it.reasons }).joinToString(" ")
        }
        // The pointer moves last, so a crash before this line leaves the previous run in place.
        write(RunnerTabSource.threadFile(dir), thread)
        problemOf(out)
    }

    @Synchronized fun answer(
        step: PendingStep, approve: Boolean, output: String? = null,
        tokens: Long? = null, costUsd: Double? = null, private: Boolean = false, attribution: String? = null,
    ): DeskState = guarded {
        val open = RunnerTabSource.open(dir) ?: return@guarded RunnerTabSource.NO_RUN
        if (open.records.size != step.seen) return@guarded "That step already moved on. Nothing was changed."
        if (approve && step.mode == StepMode.PASTE && output.isNullOrBlank()) return@guarded "Paste the result first."
        if (approve && step.choices.isNotEmpty() && output !in step.choices) return@guarded "Pick one of the paths."
        if (approve && step.mode == StepMode.PASTE) spendProblem(tokens, costUsd)?.let { return@guarded it }
        problemOf(runner(open).resume(open.thread, Answer(
            step.nodeId, approve, output?.trim()?.ifEmpty { null },
            tokens = tokens ?: 0L, costUsd = costUsd ?: 0.0, private = private, attribution = attribution,
        )))
    }

    /** Unknown manual spend is refused instead of being recorded as zero. Zero is allowed when typed. */
    private fun spendProblem(tokens: Long?, costUsd: Double?): String? = when {
        tokens == null || costUsd == null -> "Enter the token count and cost (0 if none) before saving."
        tokens < 0 -> "The token count must be 0 or more."
        !costUsd.isFinite() || costUsd < 0.0 -> "The cost must be a finite USD amount, 0 or more."
        else -> null
    }

    /**
     * Explicit user-led board transition with epoch/version guard and hash-chained lineage receipt.
     * Stages a pending receipt sidecar before advancing the log and clears it once the informational
     * `BOARD_ACTION` record is appended, so [carryOn] recovers any receipt interrupted mid-write.
     */
    @Synchronized fun decide(
        step: PendingStep,
        action: BoardAction,
        output: String? = null,
        reason: String? = null,
        authority: String = BoardAdvocate.DEFAULT_AUTHORITY,
        tokens: Long? = null,
        costUsd: Double? = null,
        private: Boolean = false,
        attribution: String? = null,
    ): DeskState = guarded {
        val open = RunnerTabSource.open(dir) ?: return@guarded RunnerTabSource.NO_RUN
        if (open.records.size != step.seen) return@guarded "That step already moved on. Nothing was changed."
        when (action) {
            BoardAction.ACCEPT -> if (step.mode == StepMode.CHOOSE) return@guarded "Use Advance to pick a path on a choice step."
            BoardAction.ADVANCE -> if (step.mode != StepMode.CHOOSE) return@guarded "Advance is only available on a choice step."
            BoardAction.REJECT, BoardAction.OVERRIDE -> Unit
        }
        val approve = action != BoardAction.REJECT
        if (action == BoardAction.OVERRIDE && reason.isNullOrBlank()) return@guarded "Write a short reason before overriding."
        if (approve && step.mode == StepMode.PASTE && output.isNullOrBlank()) return@guarded "Paste the result first."
        if (approve && step.choices.isNotEmpty() && output !in step.choices) return@guarded "Pick one of the paths."
        if (approve && step.mode == StepMode.PASTE) spendProblem(tokens, costUsd)?.let { return@guarded it }
        val cleanOutput = output?.trim()?.ifEmpty { null }
        val ts = clock()
        val staged = PendingReceipt(
            thread = open.thread,
            nodeId = step.nodeId,
            action = action,
            epoch = step.seen,
            timestampMs = ts,
            graphSha256 = open.graph.canonicalSha256,
            authority = authority,
            reason = reason,
        )
        writePendingReceipt(staged)
        val prob = try {
            problemOf(runner(open).resume(open.thread, Answer(
                step.nodeId, approve, cleanOutput,
                tokens = tokens ?: 0L, costUsd = costUsd ?: 0.0, private = private, attribution = attribution,
            )))
        } catch (e: RuntimeException) {
            pendingReceiptFile.delete()
            throw e
        } catch (e: IOException) {
            pendingReceiptFile.delete()
            throw e
        }
        if (prob != null) {
            pendingReceiptFile.delete()
            return@guarded prob
        }
        appendReceipt(FileCheckpointStore(dir), staged)
        pendingReceiptFile.delete()
        null
    }

    /** Starts a fresh run with the same graph and input after a stopped run. */
    @Synchronized fun retry(): DeskState {
        val open = RunnerTabSource.open(dir) ?: return load(RunnerTabSource.NO_RUN)
        return try {
            val state = Fold(open.graph).fold(open.records)
            if (state.sigma !is SpecState.Status.Stopped) return load("Only a stopped run can be retried.")
            val input = open.records.firstOrNull { it.nodeId == Fold.RUN_ID }?.output.orEmpty()
            if (input.isBlank()) return load("This run has no saved start input to retry.")
            val graphJson = RunnerTabSource.graphFile(dir, open.thread).readText()
            start(graphJson, input)
        } catch (e: CorruptLogException) {
            load("The run log failed its check: ${e.message}")
        } catch (e: IOException) {
            load(e.message ?: "The phone could not read that run.")
        }
    }

    /** Carries on a run that was cut off between two steps, such as by the app closing. */
    @Synchronized fun carryOn(): DeskState = guarded {
        val open = RunnerTabSource.open(dir) ?: return@guarded RunnerTabSource.NO_RUN
        recoverPendingReceipt(open)
        problemOf(runner(open).resume(open.thread))
    }

    @Synchronized fun stop(): DeskState = guarded {
        val open = RunnerTabSource.open(dir) ?: return@guarded RunnerTabSource.NO_RUN
        problemOf(runner(open).resume(open.thread, Answer.stop()))
    }

    private fun simulateCached(graph: RunnerGraph): SimulationReport? {
        val sha = graph.canonicalSha256
        if (cachedSimSha == sha) return cachedSimReport
        val report = runCatching { Advocate.simulate(graph) }.getOrNull()
        cachedSimSha = sha
        cachedSimReport = report
        return report
    }

    private data class PendingReceipt(
        val thread: String,
        val nodeId: String,
        val action: BoardAction,
        val epoch: Int,
        val timestampMs: Long,
        val graphSha256: String,
        val authority: String,
        val reason: String?,
    )

    private fun writePendingReceipt(r: PendingReceipt) {
        val fields = buildMap<String, JsonPrimitive> {
            put("thread", JsonPrimitive(r.thread))
            put("nodeId", JsonPrimitive(r.nodeId))
            put("action", JsonPrimitive(r.action.name))
            put("epoch", JsonPrimitive(r.epoch))
            put("timestampMs", JsonPrimitive(r.timestampMs))
            put("graphSha256", JsonPrimitive(r.graphSha256))
            put("authority", JsonPrimitive(r.authority))
            if (r.reason != null) put("reason", JsonPrimitive(r.reason))
        }
        write(pendingReceiptFile, json.encodeToString(JsonObject.serializer(), JsonObject(fields)))
    }

    private fun readPendingReceipt(): PendingReceipt? = readJson(pendingReceiptFile, "Pending board receipt") { root ->
        val obj = root.jsonObject
        val actionName = obj.text("action")
        val action = BoardAction.entries.firstOrNull { it.name == actionName } ?: throw IllegalArgumentException(actionName)
        PendingReceipt(
            thread = obj.text("thread"),
            nodeId = obj.text("nodeId"),
            action = action,
            epoch = obj.text("epoch").toInt(),
            timestampMs = obj.text("timestampMs").toLong(),
            graphSha256 = obj.text("graphSha256"),
            authority = obj.text("authority"),
            reason = obj["reason"]?.jsonPrimitive?.contentOrNull,
        )
    }

    private fun appendReceipt(store: FileCheckpointStore, r: PendingReceipt) {
        val head = store.read(r.thread).lastOrNull() ?: return
        val body = BoardAdvocate.provenanceRef(r.authority, r.action, r.epoch, r.timestampMs, r.graphSha256, r.reason)
        val note = "${LogMeta.escape(body)}${LogMeta.SEP}${BoardAdvocate.LINEAGE_EVENT} clk=${r.timestampMs}"
        store.append(LogRecord.make(r.thread, head.seq + 1, r.nodeId, NodeState.READY, null, note, head.hash))
    }

    private fun recoverPendingReceipt(open: OpenRun) {
        if (!pendingReceiptFile.isFile) return
        val staged = readPendingReceipt() ?: return
        if (staged.thread == open.thread && open.records.size > staged.epoch) {
            val alreadyLogged = open.records.mapNotNull { BoardAdvocate.parseReceipt(it) }
                .any { it.nodeId == staged.nodeId && it.action == staged.action && it.epoch == staged.epoch }
            if (!alreadyLogged) appendReceipt(FileCheckpointStore(dir), staged)
        }
        pendingReceiptFile.delete()
    }

    private fun runner(open: OpenRun) = GraphRunner(open.graph, wiredSeats(open.thread), FileCheckpointStore(dir), clock = clock)

    /** Builds the live seat map (replacing `emptyMap()`), wrapping every seat with a hard timeout and receipt log. */
    private fun wiredSeats(thread: String): Map<String, Seat> {
        val raw = buildMap<String, Seat> {
            putAll(extraSeats)
            if (gemmaSeat != null) put(GEMMA_SEAT_ID, gemmaSeat)
        }
        return raw.mapValues { (seatId, seat) -> boundedSeat(thread, seatId, seat) }
    }

    private fun boundedSeat(thread: String, seatId: String, delegate: Seat): Seat = object : Seat {
        override fun run(node: RunnerNode, input: String): SeatResult =
            throw IllegalStateException("Seat $seatId requires dispatch caps.")

        override fun run(node: RunnerNode, input: String, caps: Caps): SeatResult =
            boundedRun(thread, seatId, node, input, caps, delegate)
    }

    private fun boundedRun(
        thread: String,
        seatId: String,
        node: RunnerNode,
        input: String,
        caps: Caps,
        delegate: Seat,
    ): SeatResult {
        val startedNanos = nanoClock()
        val safeSeat = sanitizeId(seatId)
        val safeNode = sanitizeId(node.id)
        val future = seatExecutor.submit<SeatResult> {
            val worker = Thread.currentThread()
            val prevName = worker.name
            worker.name = "runner-seat-$safeSeat-$safeNode"
            try {
                delegate.run(node, input, caps)
            } finally {
                worker.name = prevName
            }
        }
        return try {
            val res = future.get(seatTimeoutMs, TimeUnit.MILLISECONDS)
            val elapsedMs = maxOf(0L, (nanoClock() - startedNanos) / 1_000_000L)
            val nowMs = clock()
            if (res.tokens < 0L || !res.costUsd.isFinite() || res.costUsd < 0.0) {
                val msg = "Seat $safeSeat returned invalid spend (tokens=${res.tokens}, costUsd=${res.costUsd}) ($PARTIAL_SPEND_NOTE)."
                tryAppendSeatReceipt(
                    SeatReceipt(
                        thread = thread,
                        nodeId = node.id,
                        seatId = seatId,
                        status = "error",
                        elapsedMs = elapsedMs,
                        timeoutMs = seatTimeoutMs,
                        tokens = 0L,
                        costUsd = 0.0,
                        timestampMs = nowMs,
                        detail = msg,
                    ),
                )
                throw IllegalStateException(msg)
            }
            tryAppendSeatReceipt(
                SeatReceipt(
                    thread = thread,
                    nodeId = node.id,
                    seatId = seatId,
                    status = "ok",
                    elapsedMs = elapsedMs,
                    timeoutMs = seatTimeoutMs,
                    tokens = res.tokens,
                    costUsd = res.costUsd,
                    timestampMs = nowMs,
                ),
            )
            res
        } catch (e: TimeoutException) {
            future.cancel(true)
            val elapsedMs = maxOf(0L, (nanoClock() - startedNanos) / 1_000_000L)
            val nowMs = clock()
            val msg = "Seat $safeSeat timed out after ${seatTimeoutMs}ms ($PARTIAL_SPEND_NOTE)."
            tryAppendSeatReceipt(
                SeatReceipt(
                    thread = thread,
                    nodeId = node.id,
                    seatId = seatId,
                    status = "timeout",
                    elapsedMs = elapsedMs,
                    timeoutMs = seatTimeoutMs,
                    tokens = 0L,
                    costUsd = 0.0,
                    timestampMs = nowMs,
                    detail = msg,
                ),
            )
            throw IllegalStateException(msg)
        } catch (e: InterruptedException) {
            future.cancel(true)
            val elapsedMs = maxOf(0L, (nanoClock() - startedNanos) / 1_000_000L)
            val nowMs = clock()
            val msg = "Seat $safeSeat was interrupted ($PARTIAL_SPEND_NOTE)."
            try {
                tryAppendSeatReceipt(
                    SeatReceipt(
                        thread = thread,
                        nodeId = node.id,
                        seatId = seatId,
                        status = "interrupted",
                        elapsedMs = elapsedMs,
                        timeoutMs = seatTimeoutMs,
                        tokens = 0L,
                        costUsd = 0.0,
                        timestampMs = nowMs,
                        detail = msg,
                    ),
                )
            } finally {
                // Restore interrupt flag after receipt I/O so FileChannel.lock() does not throw ClosedByInterruptException.
                Thread.currentThread().interrupt()
            }
            throw IllegalStateException(msg, e)
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            val elapsedMs = maxOf(0L, (nanoClock() - startedNanos) / 1_000_000L)
            val nowMs = clock()
            val scrubbed = scrubDetail(cause.message ?: cause.javaClass.simpleName) ?: cause.javaClass.simpleName
            val detail = scrubDetail("$scrubbed ($PARTIAL_SPEND_NOTE)")
            tryAppendSeatReceipt(
                SeatReceipt(
                    thread = thread,
                    nodeId = node.id,
                    seatId = seatId,
                    status = "error",
                    elapsedMs = elapsedMs,
                    timeoutMs = seatTimeoutMs,
                    tokens = 0L,
                    costUsd = 0.0,
                    timestampMs = nowMs,
                    detail = detail,
                ),
            )
            if (cause is RuntimeException) throw cause
            throw RuntimeException(scrubbed, cause)
        }
    }

    private fun tryAppendSeatReceipt(receipt: SeatReceipt) {
        try {
            appendSeatReceipt(receipt)
        } catch (_: IOException) {
            // Receipt persistence failure must never fail a completed seat call or mask the original seat error.
        }
    }

    private fun <T> withSeatReceiptLock(shared: Boolean, block: () -> T): T {
        val key = try {
            seatReceiptsFile.canonicalPath
        } catch (_: IOException) {
            seatReceiptsFile.absolutePath
        }
        val jvmLock = seatFileLocks.computeIfAbsent(key) { Any() }
        return synchronized(jvmLock) {
            dir.mkdirs()
            RandomAccessFile(seatReceiptLockFile, "rw").use { raf ->
                raf.channel.lock(0L, Long.MAX_VALUE, shared).use {
                    block()
                }
            }
        }
    }

    private fun appendSeatReceipt(receipt: SeatReceipt) {
        val sanitizedDetail = scrubDetail(receipt.detail)
        val obj = JsonObject(buildMap {
            put("thread", JsonPrimitive(receipt.thread))
            put("nodeId", JsonPrimitive(receipt.nodeId))
            put("seatId", JsonPrimitive(receipt.seatId))
            put("status", JsonPrimitive(receipt.status))
            put("elapsedMs", JsonPrimitive(maxOf(0L, receipt.elapsedMs)))
            put("timeoutMs", JsonPrimitive(receipt.timeoutMs))
            put("tokens", JsonPrimitive(receipt.tokens))
            put("costUsd", JsonPrimitive(receipt.costUsd))
            put("timestampMs", JsonPrimitive(receipt.timestampMs))
            if (sanitizedDetail != null) put("detail", JsonPrimitive(sanitizedDetail))
        })
        val line = Json.encodeToString(JsonObject.serializer(), obj) + "\n"
        withSeatReceiptLock(shared = false) {
            if (seatReceiptsFile.isFile && seatReceiptsFile.length() >= MAX_SEAT_RECEIPTS_FILE_BYTES) {
                if (seatReceiptsBackupFile.exists()) seatReceiptsBackupFile.delete()
                Files.move(
                    seatReceiptsFile.toPath(),
                    seatReceiptsBackupFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            FileOutputStream(seatReceiptsFile, true).use {
                it.write(line.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
        }
    }

    private fun readSeatReceipts(thread: String?): List<SeatReceipt> {
        if (thread == null || !seatReceiptsFile.isFile) return emptyList()
        val lines = withSeatReceiptLock(shared = true) {
            readTailLines(seatReceiptsFile, MAX_SEAT_RECEIPTS_READ_BYTES)
        }
        val matched = lines
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                try {
                    val obj = json.parseToJsonElement(line).jsonObject
                    val t = obj.text("thread")
                    if (t != thread) return@mapNotNull null
                    val elapsedMs = obj.text("elapsedMs").toLong()
                    val timeoutMs = obj.text("timeoutMs").toLong()
                    val tokens = obj.text("tokens").toLong()
                    val costUsd = obj.text("costUsd").toDouble()
                    if (elapsedMs < 0L || timeoutMs <= 0L || tokens < 0L || !costUsd.isFinite() || costUsd < 0.0) {
                        return@mapNotNull null
                    }
                    SeatReceipt(
                        thread = t,
                        nodeId = obj.text("nodeId"),
                        seatId = obj.text("seatId"),
                        status = obj.text("status"),
                        elapsedMs = elapsedMs,
                        timeoutMs = timeoutMs,
                        tokens = tokens,
                        costUsd = costUsd,
                        timestampMs = obj.text("timestampMs").toLong(),
                        detail = scrubDetail(obj["detail"]?.jsonPrimitive?.contentOrNull),
                    )
                } catch (_: SerializationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } catch (_: IllegalStateException) {
                    null
                } catch (_: NoSuchElementException) {
                    null
                }
            }
        return if (matched.size > MAX_SEAT_RECEIPTS_IN_STATE) {
            matched.takeLast(MAX_SEAT_RECEIPTS_IN_STATE)
        } else {
            matched
        }
    }

    private fun readTailLines(file: File, maxBytes: Long): List<String> {
        if (!file.isFile) return emptyList()
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            if (len == 0L) return emptyList()
            val start = maxOf(0L, len - maxBytes)
            raf.seek(start)
            val bytes = ByteArray((len - start).toInt())
            raf.readFully(bytes)
            val text = bytes.toString(Charsets.UTF_8)
            val lines = text.split('\n')
            return if (start > 0L && lines.isNotEmpty()) lines.drop(1) else lines
        }
    }

    private fun scrubDetail(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw
            .replace(Regex("[\\u0000-\\u001F\\u007F]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length > MAX_SEAT_DETAIL_CHARS) {
            cleaned.take(MAX_SEAT_DETAIL_CHARS - 3) + "..."
        } else {
            cleaned
        }
    }

    private fun sanitizeId(id: String): String =
        id.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unknown" }.take(MAX_ID_LABEL)

    /** Ended runs explain themselves on the board; only what the board cannot show becomes a message. */
    private fun problemOf(out: RunOutcome): String? = when (out) {
        is RunOutcome.NoChange -> out.reason
        is RunOutcome.Stopped -> out.reason.takeIf { it.startsWith("The log") }
        else -> null
    }

    private fun guarded(change: () -> String?): DeskState = load(
        try { change() } catch (e: CorruptLogException) { "The run log failed its check: ${e.message}" } catch (e: IOException) { e.message ?: "The phone could not save that." },
    )

    private fun result(graph: RunnerGraph, s: SpecState): RunResult? {
        val sinks = graph.nodes.filter { it.kind == NodeKind.SINK && s.d[it.id] == SpecState.Resolution.DONE }
        if (sinks.isEmpty()) return null
        return RunResult(sinks.map { sink ->
            SinkResult(sink.id, sink.name.ifBlank { sink.id }, s.m[sink.id].orEmpty(), sink.id in s.priv)
        })
    }

    private fun pending(open: OpenRun, s: SpecState, view: RunnerView.Ready): PendingStep? {
        val parked = s.sigma as? SpecState.Status.Parked ?: return null
        val graph = open.graph
        val node = graph.nodeById.getValue(parked.v)
        val isBranch = node.kind == NodeKind.BRANCH
        fun loopUsed(edge: RunnerEdge) = open.records.count {
            it.nodeId == edge.from && LogMeta.body(it.note) == "loop ${edge.from}->${edge.to}"
        }
        // A branch offers its live paths, including a loop path until that loop has spent its budget.
        // A work step before a branch is still work: it takes its result, not the branch's path word.
        val choices = when {
            parked.reason == SpecState.ParkReason.ASK -> emptyList()
            isBranch -> graph.edges.filter { it.from == node.id }.filter { e ->
                e.condition != null && (!e.isLoop || loopUsed(e) < (e.budget?.maxIterations ?: 0))
            }.mapNotNull { it.condition }.distinct()
            else -> emptyList()
        }
        val mode = when {
            isBranch -> StepMode.CHOOSE
            parked.reason == SpecState.ParkReason.HOLD || parked.reason == SpecState.ParkReason.INFLIGHT -> StepMode.PASTE
            else -> StepMode.APPROVE
        }
        val input = graph.forwardEdges.filter { it.to == node.id && s.lv[it.key()] == SpecState.Liveness.LIVE }.mapNotNull { s.m[it.from] }.joinToString("\n")
        return PendingStep(
            nodeId = node.id, coord = view.board.tiles.first { it.nodeId == node.id }.coord, name = node.name, seen = open.records.size, mode = mode,
            ask = when {
                parked.reason == SpecState.ParkReason.INFLIGHT -> "This step was cut off before its result was saved. Check whether it finished."
                parked.reason == SpecState.ParkReason.ASK -> "This step acts outside the phone, so it needs your yes."
                isBranch -> "The retries are used up. Pick where the run goes."
                else -> node.params["ask"] ?: node.params["asks"] ?: if (mode == StepMode.CHOOSE) "Do this step, then pick how it went." else "Do this step, then paste its result."
            },
            material = input, choices = choices,
            // An edit replaces what the step passes on, so only a human step, whose answer is the point, takes one.
            canEdit = mode == StepMode.APPROVE && node.kind == NodeKind.HUMAN,
            canDraft = mode == StepMode.PASTE && node.kind == NodeKind.MODEL && parked.reason == SpecState.ParkReason.HOLD,
            private = node.id in s.priv || graph.forwardEdges.any { it.to == node.id && it.from in s.priv },
        )
    }

    // ---- My quests ----------------------------------------------------------------------------

    @Synchronized fun addQuest(text: String): DeskState = guarded {
        val t = text.trim().take(MAX_TEXT)
        if (t.isEmpty()) return@guarded "Type the quest first."
        val all = readQuests()
        saveQuests(all + MyQuest((all.maxOfOrNull { it.id } ?: 0) + 1, t, false))
    }

    @Synchronized fun checkQuest(id: Int, done: Boolean): DeskState = guarded { saveQuests(readQuests().map { if (it.id == id) it.copy(done = done) else it }) }

    @Synchronized fun removeQuest(id: Int): DeskState = guarded { saveQuests(readQuests().filterNot { it.id == id }) }

    /** Moves a quest one place up (-1) or down (+1). At either end nothing changes. */
    @Synchronized fun moveQuest(id: Int, by: Int): DeskState = guarded {
        val all = readQuests().toMutableList()
        val from = all.indexOfFirst { it.id == id }
        val to = from + by
        if (from >= 0 && to in all.indices) { all.add(to, all.removeAt(from)); saveQuests(all) } else null
    }

    private fun readQuests(): List<MyQuest> = readJson(questFile, "Your quest list") { root ->
        root.jsonArray.map { e -> e.jsonObject.let { MyQuest(it.text("id").toInt(), it.text("text"), it.getValue("done").jsonPrimitive.booleanOrNull ?: false) } }
    } ?: emptyList()

    private fun saveQuests(all: List<MyQuest>): String? {
        write(questFile, json.encodeToString(JsonArray.serializer(), JsonArray(all.map { JsonObject(mapOf("id" to JsonPrimitive(it.id), "text" to JsonPrimitive(it.text), "done" to JsonPrimitive(it.done))) })))
        return null
    }

    // ---- Deck ---------------------------------------------------------------------------------

    private data class Edit(val name: String, val role: String, val strong: String, val weak: String)

    @Synchronized fun editAgent(index: String, name: String, role: String, strong: String, weak: String): DeskState = guarded {
        val e = Edit(name.trim().take(MAX_NAME), role.trim().take(MAX_TEXT), strong.trim().take(MAX_TEXT), weak.trim().take(MAX_TEXT))
        if (e.name.isEmpty()) return@guarded "An agent needs a name."
        if (RunnerProjection.restingDeck().none { it.index == index }) return@guarded "That agent is not in the deck."
        saveEdits(readEdits() + (index to e))
    }

    @Synchronized fun resetAgent(index: String): DeskState = guarded { saveEdits(readEdits() - index) }

    private fun readEdits(): Map<String, Edit> = readJson(deckFile, "Your deck edits") { root ->
        root.jsonObject.mapValues { (_, v) -> v.jsonObject.let { Edit(it.text("name"), it.text("role"), it.text("strong"), it.text("weak")) } }
    } ?: emptyMap()

    private fun saveEdits(all: Map<String, Edit>): String? {
        write(deckFile, json.encodeToString(JsonObject.serializer(), JsonObject(all.mapValues { (_, e) ->
            JsonObject(mapOf("name" to JsonPrimitive(e.name), "role" to JsonPrimitive(e.role), "strong" to JsonPrimitive(e.strong), "weak" to JsonPrimitive(e.weak)))
        })))
        return null
    }

    // ---- Files --------------------------------------------------------------------------------

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.contentOrNull ?: throw IllegalArgumentException(key)

    /** Null when there is no file. A damaged file is an error, so a save never replaces it with an empty list. */
    private fun <T> readJson(file: File, what: String, read: (kotlinx.serialization.json.JsonElement) -> T): T? {
        if (!file.isFile) return null
        return try { read(json.parseToJsonElement(file.readText())) } catch (e: SerializationException) { throw IOException("$what could not be read, so it was left as it is.") } catch (e: IllegalArgumentException) { throw IOException("$what could not be read, so it was left as it is.") } catch (e: NoSuchElementException) { throw IOException("$what could not be read, so it was left as it is.") }
    }

    /** Whole file or nothing: written beside the target, synced, then moved over it. */
    private fun write(file: File, text: String) {
        dir.mkdirs()
        val part = File(dir, "${file.name}.part")
        java.io.FileOutputStream(part).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val GEMMA_SEAT_ID = "on_device"
        const val DEFAULT_SEAT_TIMEOUT_MS = 30_000L
        const val MAX_SEAT_TIMEOUT_MS = 300_000L
        const val MAX_SEAT_RECEIPTS_FILE_BYTES = 512L * 1024L
        const val MAX_SEAT_RECEIPTS_READ_BYTES = 128L * 1024L
        const val MAX_SEAT_RECEIPTS_IN_STATE = 200
        const val MAX_SEAT_DETAIL_CHARS = 240
        private const val MAX_ID_LABEL = 32
        private const val MAX_TEXT = 200
        private const val MAX_NAME = 24
        private const val PARTIAL_SPEND_NOTE = "partial spend unknown"
        private val seatFileLocks = ConcurrentHashMap<String, Any>()
    }
}
