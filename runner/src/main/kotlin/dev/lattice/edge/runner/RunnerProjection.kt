package dev.lattice.edge.runner

/**
 * AR-1: what the Runner tab shows. Every view is project(G, S) with S = fold(apply, Λ); nothing here
 * writes a record, calls a seat or keeps state of its own. [RunnerDesk] is the only writer.
 *
 * It fails closed: an empty, damaged or unpinned log is [RunnerView.Refused] and never a board.
 */
sealed interface RunnerView {
    data class Refused(val reason: String) : RunnerView
    data class Ready(
        val title: String,
        val status: String,
        val records: Int,
        val headHash: String,
        val board: BoardView,
        val quests: List<QuestView>,
        val cfo: CfoView,
        val deck: List<DeckCard>,
    ) : RunnerView
}

/** A tile's mark. Each has its own glyph and word in the UI, so colour is never the only signal. */
enum class TileMark(val word: String) {
    DONE("Done"), YOU("You"), GATE("Gate"), WAIT("Wait"), TRAP("Trap"), FOG("Fog"), SKIPPED("Skipped")
}

/** The four columns of the board. A node's kind picks its column. */
enum class BoardColumn(val letter: Char, val label: String) { IDEA('A', "Idea"), BUILD('B', "Build"), TEST('C', "Test"), GATE('D', "Gate") }

data class BoardTile(val coord: String, val column: BoardColumn, val row: Int, val nodeId: String, val name: String, val mark: TileMark)

data class Trace(val from: String, val to: String, val word: TraceWord)

data class BoardView(val tiles: List<BoardTile>, val traces: List<Trace>, val liveTraces: Int, val pendingTraces: Int, val deadTraces: Int, val chutes: Int) {
    /** Steps that are over: done, or on a path the run did not take. */
    val settled: Int get() = tiles.count { it.mark == TileMark.DONE || it.mark == TileMark.SKIPPED }
    val rows: Int get() = tiles.maxOfOrNull { it.row } ?: 0
    fun at(column: BoardColumn, row: Int): BoardTile? = tiles.firstOrNull { it.column == column && it.row == row }
}

enum class TraceWord(val word: String) { LIVE("Live"), PENDING("Pending"), DEAD("Closed"), CHUTE("Chute") }

data class QuestEdge(val incoming: Boolean, val coord: String, val name: String, val trace: TraceWord)

data class QuestView(val tile: BoardTile, val kind: String, val seat: String?, val private: Boolean, val edges: List<QuestEdge>, val doneWhen: String)

/** Amounts are the run's own spend from B. Income is not in Λ, so it is never shown as a number. */
data class CfoView(val tokensUsed: Long, val tokensCap: Long, val costMicro: Long, val costCapMicro: Long, val nodeRuns: Long, val nodeRunsCap: Int, val parkedMs: Long) {
    val income: String get() = "UNKNOWN"
    val autoRuns: String get() = "Off. A run moves only when you tap."
}

/** One warrior. [index] is null for a seat the graph names that is not one of the six cards. */
data class DeckCard(
    val name: String, val role: String, val index: String?, val place: String, val tiles: Int, val done: Int,
    /** From the agent cards; null for a seat that has none. */
    val strong: String? = null, val weak: String? = null,
    /** True when the words above are the user's own. */
    val edited: Boolean = false,
) {
    val inRun: Boolean get() = tiles > 0
}

object RunnerProjection {
    private val PIN = Regex("(?:^| )sha=(\\S*)")

    private data class Warrior(val name: String, val role: String, val index: String, val place: String, val seats: Set<String>, val strong: String, val weak: String)

    private val ROSTER = listOf(
        Warrior("Q", "Strategist", "001", "Cloud", setOf("q"), "Strategy, audit", "No code execution"),
        Warrior("ROVER6", "Field exec", "002", "Cloud", setOf("rover6", "#rover6"), "Fast delivery, execution focus", "Needs your gate, no strategy"),
        Warrior("S4TA", "Agent in the chair", "003", "Cloud", setOf("s4ta"), "Overwatch, extraction", "No private data"),
        Warrior("VAL", "Local Gemma", "004", "On-device", setOf("val"), "Evidence first, strict gates", "No GPU, limited tools"),
        Warrior("BUNNY", "MiniMax reviewer", "005", "Cloud", setOf("bunny"), "Finding triage, component reuse", "Design only, no code changes"),
        Warrior("GEMINI", "Second opinion", "006", "Cloud", setOf("gemini"), "Prompt design, context caching", "Never offline"),
    )

    fun project(graph: RunnerGraph, records: List<LogRecord>): RunnerView {
        refusal(graph, records)?.let { return RunnerView.Refused(it) }
        val s = Fold(graph).fold(records)
        val board = board(graph, s)
        return RunnerView.Ready(
            title = graph.title,
            status = status(graph, s),
            records = records.size,
            headHash = records.last().hash,
            board = board,
            quests = board.tiles.map { quest(graph, s, board, it) }.sortedBy { urgency(it.tile.mark) },
            cfo = CfoView(
                s.b.tok, graph.limits.maxTokens, s.b.c, Money.micro(graph.limits.maxCostUsd) ?: 0L,
                s.b.n, graph.limits.maxNodeRuns, s.clkParked,
            ),
            deck = deck(graph, s),
        )
    }

    /** The six agents when no run is open. */
    fun restingDeck(): List<DeckCard> = ROSTER.map { DeckCard(it.name, it.role, it.index, it.place, 0, 0, it.strong, it.weak) }

    /** The same checks a resume makes, in the same order, plus the empty log. */
    private fun refusal(graph: RunnerGraph, records: List<LogRecord>): String? {
        if (records.isEmpty()) return "The run log is empty, so there is no state to show."
        LogVerifier.verify(records)?.let { return "The run log failed its check: $it" }
        val start = records.first().note
        val pin = PIN.findAll(start).map { it.groupValues[1] }.toList().singleOrNull()
            ?: return "The run log does not name exactly one graph."
        if (graph.canonicalSha256.isEmpty() || pin != graph.canonicalSha256) return "This run log belongs to a different graph."
        if (LogMeta.V2 !in LogMeta.body(start).split(" ")) return "This run log uses the old v1 format."
        return null
    }

    private fun status(graph: RunnerGraph, s: SpecState): String = when (val g = s.sigma) {
        SpecState.Status.Running -> "Running"
        SpecState.Status.Done -> "Finished"
        is SpecState.Status.Stopped -> if (g.why == "user_stop") "Stopped by you" else "Stopped: ${g.why.replace('_', ' ')}"
        is SpecState.Status.Parked -> "Waiting at ${graph.nodeById[g.v]?.name ?: g.v}"
    }

    private fun columnOf(kind: NodeKind): BoardColumn = when (kind) {
        NodeKind.INPUT, NodeKind.PROMPT -> BoardColumn.IDEA
        NodeKind.MODEL, NodeKind.TOOL, NodeKind.SUBGRAPH -> BoardColumn.BUILD
        NodeKind.DECIDE, NodeKind.BRANCH -> BoardColumn.TEST
        NodeKind.GATE, NodeKind.HUMAN, NodeKind.SINK -> BoardColumn.GATE
    }

    private fun board(graph: RunnerGraph, s: SpecState): BoardView {
        val strata = RenderPlanner.strata(graph)
        val next = IntArray(BoardColumn.entries.size)
        val tiles = graph.nodes.sortedBy { strata.getValue(it.id) }.map { n ->
            val column = columnOf(n.kind)
            val row = ++next[column.ordinal]
            BoardTile("${column.letter}$row", column, row, n.id, n.name, mark(n, s))
        }
        val lv = graph.forwardEdges.map { s.lv[it.key()] }
        return BoardView(
            tiles.sortedWith(compareBy({ it.row }, { it.column })),
            traces = graph.edges.map { e ->
                Trace(e.from, e.to, when {
                    e.isLoop -> TraceWord.CHUTE
                    s.lv[e.key()] == SpecState.Liveness.LIVE -> TraceWord.LIVE
                    s.lv[e.key()] == SpecState.Liveness.DEAD -> TraceWord.DEAD
                    else -> TraceWord.PENDING
                })
            },
            liveTraces = lv.count { it == SpecState.Liveness.LIVE },
            pendingTraces = lv.count { it == null || it == SpecState.Liveness.UNKNOWN },
            deadTraces = lv.count { it == SpecState.Liveness.DEAD },
            chutes = graph.edges.count { it.isLoop },
        )
    }

    private fun mark(n: RunnerNode, s: SpecState): TileMark {
        val parked = s.sigma as? SpecState.Status.Parked
        return when {
            s.d[n.id] == SpecState.Resolution.DONE -> TileMark.DONE
            s.d[n.id] == SpecState.Resolution.SKIPPED -> TileMark.SKIPPED
            parked?.v == n.id && parked.reason == SpecState.ParkReason.INFLIGHT -> TileMark.TRAP
            parked?.v == n.id -> TileMark.YOU
            // Sent with no result: after a crash nobody knows if it finished, so it is never "waiting".
            n.id in s.f -> TileMark.TRAP
            n.kind == NodeKind.GATE || n.kind == NodeKind.HUMAN -> TileMark.GATE
            n.id in s.q -> TileMark.WAIT
            else -> TileMark.FOG
        }
    }

    private fun urgency(m: TileMark): Int = when (m) {
        TileMark.TRAP -> 0
        TileMark.YOU -> 1
        TileMark.WAIT -> 2
        TileMark.GATE -> 3
        TileMark.FOG -> 4
        TileMark.DONE -> 5
        TileMark.SKIPPED -> 6
    }

    private fun quest(graph: RunnerGraph, s: SpecState, board: BoardView, tile: BoardTile): QuestView {
        val byId = board.tiles.associateBy { it.nodeId }
        val node = graph.nodeById.getValue(tile.nodeId)
        val edges = graph.edges.filter { it.from == tile.nodeId || it.to == tile.nodeId }.mapNotNull { e ->
            val incoming = e.to == tile.nodeId
            val other = byId[if (incoming) e.from else e.to] ?: return@mapNotNull null
            QuestEdge(incoming, other.coord, other.name, trace(e, s))
        }.sortedByDescending { it.incoming }
        return QuestView(tile, node.kind.wire, node.seat, node.params["private"] == "true" || node.id in s.priv, edges, doneWhen(node.kind))
    }

    private fun trace(e: RunnerEdge, s: SpecState): TraceWord = when {
        e.isLoop -> TraceWord.CHUTE
        s.lv[e.key()] == SpecState.Liveness.LIVE -> TraceWord.LIVE
        s.lv[e.key()] == SpecState.Liveness.DEAD -> TraceWord.DEAD
        else -> TraceWord.PENDING
    }

    private fun doneWhen(kind: NodeKind): String = when (kind) {
        NodeKind.GATE, NodeKind.HUMAN -> "Your answer is in the run log."
        NodeKind.BRANCH, NodeKind.DECIDE -> "A choice is in the run log."
        NodeKind.SINK -> "The final step is in the run log."
        else -> "A result is in the run log."
    }

    private fun deck(graph: RunnerGraph, s: SpecState): List<DeckCard> {
        val bySeat = graph.nodes.filter { !it.seat.isNullOrBlank() }.groupBy { it.seat!!.trim().lowercase() }
        fun done(nodes: List<RunnerNode>) = nodes.count { s.d[it.id] == SpecState.Resolution.DONE }
        val roster = ROSTER.map { w ->
            val mine = w.seats.flatMap { bySeat[it].orEmpty() }
            DeckCard(w.name, w.role, w.index, w.place, mine.size, done(mine), w.strong, w.weak)
        }
        val known = ROSTER.flatMap { it.seats }.toSet()
        val others = bySeat.filterKeys { it !in known }.toSortedMap().map { (seat, nodes) ->
            DeckCard(seat, "Other seat", null, "Named by this graph", nodes.size, done(nodes))
        }
        return roster.sortedByDescending { it.inRun } + others
    }
}

/** A stored run: its thread, the graph it is pinned to, and its log. */
class OpenRun(val thread: String, val graph: RunnerGraph, val records: List<LogRecord>)

/**
 * Finds the open run without creating anything. thread.txt names the thread, and that thread's graph
 * and log sit beside it in [dir], so one small file decides which run is open.
 */
object RunnerTabSource {
    const val NO_RUN = "There is no run on this phone yet."
    private val THREAD = Regex("^[A-Za-z0-9._-]{1,64}$")

    fun threadFile(dir: java.io.File) = java.io.File(dir, "thread.txt")
    fun graphFile(dir: java.io.File, thread: String) = java.io.File(dir, "$thread.graph.json")

    /** Null when there is no run. A run that is there but cannot be read throws. */
    private fun read0(dir: java.io.File): OpenRun? {
        // FileCheckpointStore makes its folder, so stop before it when there is none.
        if (!threadFile(dir).isFile) return null
        val thread = threadFile(dir).readText().trim()
        if (!THREAD.matches(thread)) throw CorruptLogException("The run's name is not valid.")
        val graph = graphFile(dir, thread).takeIf { it.isFile }?.let { GraphLoader.load(it.readText()).graph } ?: throw CorruptLogException("The graph file did not pass its check.")
        return OpenRun(thread, graph, FileCheckpointStore(dir).read(thread))
    }

    /** The run if it can be read, else null. [read] says why not. */
    fun open(dir: java.io.File): OpenRun? = try { read0(dir) } catch (e: CorruptLogException) { null } catch (e: java.io.IOException) { null }

    fun project(run: OpenRun): RunnerView = RunnerProjection.project(run.graph, run.records)

    fun read(dir: java.io.File): RunnerView = try {
        read0(dir)?.let(::project) ?: RunnerView.Refused(NO_RUN)
    } catch (e: CorruptLogException) {
        RunnerView.Refused("The run log failed its check: ${e.message}")
    } catch (e: java.io.IOException) {
        RunnerView.Refused("The run files could not be read.")
    }
}
