package dev.lattice.edge.runner

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Paired tests for the read-only Runner tab: each rule has a case that shows a board and one that refuses. */
class RunnerProjectionTest {
    private val json = """
        {"format":"lattice-runner/graph@1","id":"tab","version":1,"title":"Tab test","owner_goal":"g",
         "limits":{"max_retries":1,"max_depth":1,"max_fan_out":4,"max_tokens":1000,"max_cost_usd":0,"total_wall_seconds":600,"max_node_runs":20},
         "nodes":[
          {"id":"in","kind":"input","params":{"field":"objective"}},
          {"id":"build","kind":"model","mode":"transmit","seat":"val"},
          {"id":"ok","kind":"gate","params":{"ask":"Ship it?"}},
          {"id":"out","kind":"sink"}],
         "edges":[{"from":"in","to":"build"},{"from":"build","to":"ok"},{"from":"ok","to":"out"}]}
    """.trimIndent()
    private val graph = GraphLoader.load(json).let { r -> requireNotNull(r.graph) { r.problems.toString() } }
    private var calls = 0
    private val seat = Seat { _, _ -> calls++; SeatResult("SECRET-OUTPUT", tokens = 7) }

    private fun run(store: CheckpointStore): GraphRunner =
        GraphRunner(graph, mapOf("val" to seat), store, clock = { 5L }).also { it.start("t", "go") }

    private fun parked(): List<LogRecord> = MemoryCheckpointStore().also { run(it) }.read("t")
    private fun ready(records: List<LogRecord>) = RunnerProjection.project(graph, records) as RunnerView.Ready
    private fun refused(records: List<LogRecord>, g: RunnerGraph = graph) = (RunnerProjection.project(g, records) as RunnerView.Refused).reason

    @Test fun empty_log_is_refused_although_the_fold_says_running() {
        assertEquals(SpecState.Status.Running, Fold(graph).fold(emptyList()).sigma)
        assertTrue(refused(emptyList()).contains("empty"))
    }

    @Test fun parked_run_shows_done_you_and_fog() {
        val v = ready(parked())
        val marks = v.board.tiles.associate { it.nodeId to it.mark }
        assertEquals(mapOf("in" to TileMark.DONE, "build" to TileMark.DONE, "ok" to TileMark.YOU, "out" to TileMark.FOG), marks)
        assertEquals("Waiting at ok", v.status)
        assertEquals("ok", v.quests.first().tile.nodeId)
    }

    @Test fun every_view_equals_the_fold_over_the_same_log() {
        val log = parked()
        val s = Fold(graph).fold(log)
        val v = ready(log)
        assertEquals(s.b.tok, v.cfo.tokensUsed); assertEquals(7L, v.cfo.tokensUsed)
        assertEquals(s.b.n, v.cfo.nodeRuns)
        assertEquals(s.lv.values.count { it == SpecState.Liveness.LIVE }, v.board.liveTraces)
        assertEquals(s.d.values.count { it == SpecState.Resolution.DONE }, v.board.tiles.count { it.mark == TileMark.DONE })
        assertEquals(1 to 1, v.deck.first { it.name == "VAL" }.let { it.tiles to it.done })
        assertEquals(v, ready(log))
    }

    @Test fun coordinates_follow_the_node_kind() {
        assertEquals(mapOf("in" to "A1", "build" to "B1", "ok" to "D1", "out" to "D2"), ready(parked()).board.tiles.associate { it.nodeId to it.coord })
    }

    @Test fun sent_without_a_result_is_a_trap_not_a_wait() {
        val log = parked()
        val cut = log.take(log.indexOfFirst { LogMeta.event(it.note) == "SENT" } + 1)
        assertEquals(TileMark.TRAP, ready(cut).board.tiles.first { it.nodeId == "build" }.mark)
    }

    @Test fun changed_reordered_or_foreign_logs_are_refused() {
        val log = parked()
        assertTrue(refused(log.mapIndexed { i, r -> if (i == 1) r.copy(note = r.note + "x") else r }).contains("failed its check"))
        assertTrue(refused(log.drop(1)).contains("failed its check"))
        assertTrue(refused(log, graph.copy(canonicalSha256 = "0".repeat(64))).contains("different graph"))
        assertTrue(refused(log, graph.copy(canonicalSha256 = "")).contains("different graph"))
    }

    @Test fun projecting_calls_no_seat_and_writes_no_record() {
        val store = MemoryCheckpointStore()
        run(store)
        val before = store.read("t").toList(); val callsBefore = calls
        ready(before)
        assertEquals(before, store.read("t")); assertEquals(callsBefore, calls)
    }

    @Test fun seat_outputs_never_reach_a_view() {
        val log = parked()
        assertTrue(log.any { it.output == "SECRET-OUTPUT" })
        assertFalse(ready(log).toString().contains("SECRET-OUTPUT"))
    }

    @Test fun income_is_unknown_and_auto_runs_are_gated() {
        val c = ready(parked()).cfo
        assertEquals("UNKNOWN", c.income); assertTrue(c.autoRuns.startsWith("Gated"))
    }

    @Test fun reading_a_missing_folder_creates_nothing() {
        val dir = File(Files.createTempDirectory("runner-tab").toFile(), "runner")
        assertTrue(RunnerTabSource.read(dir) is RunnerView.Refused)
        assertFalse(dir.exists())
    }

    @Test fun stored_run_reads_back_the_same_and_a_damaged_one_is_refused() {
        val dir = Files.createTempDirectory("runner-tab").toFile()
        val store = FileCheckpointStore(dir)
        run(store)
        File(dir, "graph.json").writeText(json); File(dir, "thread.txt").writeText("t\n")
        assertEquals(ready(store.read("t")), RunnerTabSource.read(dir))
        val log = dir.listFiles()!!.single { it.extension == "log" }
        log.writeText(log.readText().replaceFirst("READY", "NONSENSE"))
        assertTrue(RunnerTabSource.read(dir) is RunnerView.Refused)
    }

    @Test fun the_release_replay_sample_places_every_node_once() {
        val g = requireNotNull(GraphLoader.load(File("samples/release-2026-12-17.replay.json").readText()).graph)
        val store = MemoryCheckpointStore()
        GraphRunner(g, emptyMap(), store, clock = { 5L }).start("r", "go")
        val v = RunnerProjection.project(g, store.read("r")) as RunnerView.Ready
        assertEquals(g.nodes.size, v.board.tiles.map { it.coord }.toSet().size)
    }
}
