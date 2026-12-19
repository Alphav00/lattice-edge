package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.runner.Answer
import dev.lattice.edge.runner.GraphLoader
import dev.lattice.edge.runner.GraphRunner
import dev.lattice.edge.runner.MemoryCheckpointStore
import dev.lattice.edge.runner.RunOutcome
import dev.lattice.edge.runner.RunnerProjection
import dev.lattice.edge.runner.RunnerView
import dev.lattice.edge.runner.Seat
import dev.lattice.edge.runner.SeatResult
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Runner tab's four views and its refusal, from a real engine log over the release sample graph. */
class RunnerShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 1236, screenHeight = 2745, density = Density.XXHIGH, xdpi = 480, ydpi = 480),
        maxPercentDifference = 0.1,
    )

    /** A test run: stub seats answer and one gate is approved, so the run is parked at the next one. */
    private val view: RunnerView by lazy {
        val graph = requireNotNull(GraphLoader.load(File("../runner/samples/release-2026-12-17.replay.json").readText()).graph)
        val store = MemoryCheckpointStore()
        val stub = Seat { _, _ -> SeatResult("ok", tokens = 1200) }
        val runner = GraphRunner(graph, graph.nodes.mapNotNull { it.seat }.associateWith { stub }, store, clock = { 60_000L * store.read("shot").size })
        var out: RunOutcome = runner.start("shot", "go")
        repeat(1) { (out as? RunOutcome.Parked)?.let { p -> out = runner.resume("shot", Answer(p.nodeId, output = "ok")) } }
        RunnerProjection.project(graph, store.read("shot"))
    }

    private fun shot(name: String, tab: RunnerTab, v: RunnerView = view, selected: String? = null, modes: List<ThemeMode> = listOf(ThemeMode.COLD_OCCULT, ThemeMode.INSTRUMENT_LIGHT), wrap: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        for (mode in modes) paparazzi.snapshot("${name}_${mode.name.lowercase()}") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                LatticeEdgeTheme(mode) { wrap { AppFrame(TAB_HUB, {}, hex = false) { RunnerContent(v, tab, {}, selected, {}, {}) } } }
            }
        }
    }

    @Test fun board() = shot("runner_board", RunnerTab.BOARD)
    @Test fun quests() = shot("runner_quests", RunnerTab.QUESTS)
    @Test fun cfo() = shot("runner_cfo", RunnerTab.CFO)
    @Test fun deck() = shot("runner_deck", RunnerTab.DECK)
    @Test fun deckOtherThemes() = shot("runner_deck", RunnerTab.DECK, modes = listOf(ThemeMode.INSTRUMENT_DARK, ThemeMode.HELLSCAPE, ThemeMode.AERO_2000))
    @Test fun boardNarrow() = shot("runner_board_narrow", RunnerTab.BOARD, modes = listOf(ThemeMode.COLD_OCCULT)) { Box(Modifier.width(360.dp)) { it() } }
    @Test fun questFromBoard() = shot("runner_quest_one", RunnerTab.QUESTS, selected = (view as RunnerView.Ready).board.tiles.first { it.coord == "B2" }.nodeId, modes = listOf(ThemeMode.COLD_OCCULT))
    @Test fun refused() = shot("runner_refused", RunnerTab.BOARD, RunnerView.Refused("There is no run on this phone yet."))

    @Test fun the_hub_has_exactly_one_runner_node() {
        assertEquals(1, hubNodes(HubUi()).count { it.target == HubTarget.RUNNER })
        assertEquals("Read-only", hubNodes(HubUi()).single { it.target == HubTarget.RUNNER }.value)
    }

    @Test fun the_fixture_is_a_projected_run() = assertTrue(view is RunnerView.Ready)
}
