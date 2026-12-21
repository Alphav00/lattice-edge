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
import dev.lattice.edge.runner.DeskState
import dev.lattice.edge.runner.RunnerDesk
import dev.lattice.edge.runner.RunnerTemplate
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The Runner tab in each state a run can be in, from the real desk and engine on a temporary folder. */
class RunnerShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 1236, screenHeight = 2745, density = Density.XXHIGH, xdpi = 480, ydpi = 480),
        maxPercentDifference = 0.1,
    )

    /** A real run on a temporary folder: the release template, answered by hand up to the plan gate. */
    private val dir = java.nio.file.Files.createTempDirectory("runner-shots").toFile()
    private val desk = RunnerDesk(dir, clock = { 60_000L })
    private fun opened(): DeskState = desk.start(RunnerTemplate.RELEASE.json(), "Ship the keyboard fixes as one build")
    private fun at(node: String): DeskState {
        var s = opened()
        while (s.pending!!.nodeId != node) s = desk.answer(s.pending!!, true, s.pending!!.choices.firstOrNull() ?: "Done: 3 work orders written")
        return s
    }
    private fun withQuests(): DeskState { desk.addQuest("Review the wireframes"); desk.addQuest("Run the phone script"); desk.addQuest("Pick the launch price"); return desk.checkQuest(1, true) }

    private fun shot(name: String, tab: RunnerTab, s: DeskState, selected: String? = null, editing: String? = null, entry: StepEntry = StepEntry(), modes: List<ThemeMode> = listOf(ThemeMode.COLD_OCCULT, ThemeMode.INSTRUMENT_LIGHT), wrap: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        for (mode in modes) paparazzi.snapshot("${name}_${mode.name.lowercase()}") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                LatticeEdgeTheme(mode) { wrap { AppFrame(TAB_HUB, {}, hex = false) { RunnerContent(s, tab, {}, selected, {}, {}, RunnerActions({}, {}), editing, entry) } } }
            }
        }
    }

    private val others = listOf(ThemeMode.INSTRUMENT_DARK, ThemeMode.HELLSCAPE, ThemeMode.AERO_2000)
    private val cold = listOf(ThemeMode.COLD_OCCULT)
    private val narrow: @Composable (@Composable () -> Unit) -> Unit = { Box(Modifier.width(360.dp)) { it() } }

    @Test fun start() = shot("runner_start", RunnerTab.BOARD, desk.load())
    @Test fun boardPaste() = shot("runner_board", RunnerTab.BOARD, at("build"))
    private fun writing(s: DeskState, going: Boolean) = StepEntry().apply {
        seen = s.pending!!.seen; drafting = going; drafted = true
        text = "1. Fix the space bar label.\n2. Keep the suggestion strip one line high.\n3. Missing: which phones to test on."
    }
    @Test fun drafting() { val s = opened(); shot("runner_drafting", RunnerTab.BOARD, s, entry = writing(s, true), modes = cold) }
    @Test fun drafted() { val s = opened(); shot("runner_drafted", RunnerTab.BOARD, s, entry = writing(s, false)) }
    @Test fun finished() {
        val pick = mapOf("audit" to "AUDIT_PASS", "local_gates" to "green", "review" to "clean")
        var s = opened()
        while (s.active) s = desk.answer(s.pending!!, true, pick[s.pending!!.nodeId] ?: "Shipped: keyboard fixes, one build, signed off.")
        shot("runner_finished", RunnerTab.BOARD, s)
    }
    @Test fun boardApprove() = shot("runner_board_gate", RunnerTab.BOARD, at("plan_gate"), modes = cold + others)
    @Test fun boardChoose() = shot("runner_board_paths", RunnerTab.BOARD, at("local_gates"))
    @Test fun boardNarrow() = shot("runner_board_narrow", RunnerTab.BOARD, at("local_gates"), modes = cold, wrap = narrow)
    @Test fun stopped() { opened(); shot("runner_stopped", RunnerTab.BOARD, desk.stop(), modes = cold) }
    @Test fun problem() = shot("runner_problem", RunnerTab.BOARD, desk.start(RunnerTemplate.RELEASE.json(), " "))
    @Test fun quests() { at("build"); shot("runner_quests", RunnerTab.QUESTS, withQuests()) }
    @Test fun questsNarrow() = shot("runner_quests_narrow", RunnerTab.QUESTS, withQuests(), modes = cold, wrap = narrow)
    @Test fun questFromBoard() = shot("runner_quest_one", RunnerTab.QUESTS, at("build"), selected = "build", modes = cold)
    @Test fun cfo() = shot("runner_cfo", RunnerTab.CFO, at("audit"))
    @Test fun deck() = shot("runner_deck", RunnerTab.DECK, at("build"), modes = cold + ThemeMode.INSTRUMENT_LIGHT + others)
    @Test fun deckEdit() = shot("runner_deck_edit", RunnerTab.DECK, desk.editAgent("001", "Q", "Strategist", "Strategy, audit", "No code execution"), editing = "001")

    @Test fun the_hub_has_exactly_one_runner_node() {
        assertEquals(1, hubNodes(HubUi()).count { it.target == HubTarget.RUNNER })
        assertEquals("Manual", hubNodes(HubUi()).single { it.target == HubTarget.RUNNER }.value)
    }

    @Test fun path_labels_are_words() {
        assertEquals("Out of budget", pathLabel("out_of_budget")); assertEquals("Audit pass", pathLabel("AUDIT_PASS"))
    }
}
