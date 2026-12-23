package dev.lattice.edge.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role as ChatRole
import dev.lattice.edge.runner.BoardColumn
import dev.lattice.edge.runner.BoardTile
import dev.lattice.edge.runner.BoardView
import dev.lattice.edge.runner.CfoView
import dev.lattice.edge.runner.DeckCard
import dev.lattice.edge.runner.DeskState
import dev.lattice.edge.runner.FileCheckpointStore
import dev.lattice.edge.runner.Money
import dev.lattice.edge.runner.MyQuest
import dev.lattice.edge.runner.PendingStep
import dev.lattice.edge.runner.QuestView
import dev.lattice.edge.runner.RunResult
import dev.lattice.edge.runner.RunnerDesk
import dev.lattice.edge.runner.RunnerTabSource
import dev.lattice.edge.runner.RunnerTemplate
import dev.lattice.edge.runner.RunnerView
import dev.lattice.edge.runner.StepDraft
import dev.lattice.edge.runner.StepMode
import dev.lattice.edge.runner.TileMark
import dev.lattice.edge.runner.TraceWord
import dev.lattice.edge.ui.components.ControlIconButton
import dev.lattice.edge.ui.components.ControlStyle
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.isColdOccult
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Runner: one run on four tabs, Board, Quests, CFO and Deck (Agents of Phi canvas v1.4). What a run shows comes
 * from RunnerProjection, project(G, fold(apply, Λ)); every change goes through RunnerDesk and only on a tap.
 * Nothing here starts by itself and nothing leaves the phone. A working step waits for a result: pasted by hand,
 * or drafted on a tap by the on-phone model into the result field. Only Save result puts it in the run.
 */

/** The run files' folder inside the app's private storage. */
private const val RUNNER_DIR = "runner"

internal enum class RunnerTab(val label: String) { BOARD("Board"), QUESTS("Quests"), CFO("CFO"), DECK("Deck"), PHI("Phi") }

/** Every change the tab can make. Each one returns the state read back from disk. */
/** The result being written for one step. [seen] ties it to that step, so a late draft never lands in the next one. */
internal class StepEntry {
    var seen by mutableIntStateOf(-1)
    var text by mutableStateOf("")
    var drafting by mutableStateOf(false)
    var drafted by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    var job: Job? = null

    fun open(step: Int) { if (seen != step) { stop(); seen = step; text = ""; drafted = false; note = null } }
    fun stop() { job?.cancel(); job = null; drafting = false }

    companion object {
        val Saver = listSaver<StepEntry, Any>(
            save = { listOf(it.seen, it.text, it.drafted) },
            restore = { v -> StepEntry().apply { seen = v[0] as Int; text = v[1] as String; drafted = v[2] as Boolean } },
        )
    }
}

/** Streams the on-phone model's draft for [step] into [entry]. Only ever given the on-phone engine. */
private suspend fun draft(engine: ChatEngine, step: PendingStep, entry: StepEntry) {
    val mine = { entry.seen == step.seen }
    if (!engine.available()) { if (mine()) entry.note = "There is no Gemma model on this phone yet. Add one in Settings."; return }
    var failed = false
    val done = withTimeoutOrNull(DRAFT_LIMIT_MS) {
        engine.stream(
            listOf(ChatMsg(ChatRole.SYSTEM, StepDraft.SYSTEM), ChatMsg(ChatRole.USER, StepDraft.user(step))),
            emptyList(), TurnContext(maxTokens = StepDraft.MAX_TOKENS, thinking = false),
        ).collect { e ->
            if (!mine()) return@collect
            when (e) {
                is ChatEvent.Token -> { entry.text += e.text; entry.drafted = true }
                is ChatEvent.Error -> { failed = true; entry.note = "Gemma stopped: ${e.message}" }
                else -> Unit
            }
        }
    }
    if (!mine()) return
    if (done == null) entry.note = "Gemma took too long, so the draft was stopped."
    else if (!failed && entry.text.isBlank()) entry.note = "Gemma returned nothing. Try again or write it yourself."
}

private const val DRAFT_LIMIT_MS = 180_000L

internal class RunnerActions(val change: ((RunnerDesk) -> DeskState) -> Unit, val copy: (String) -> Unit, val draft: (PendingStep) -> Unit = {})

@Composable
fun RunnerScreen(gemma: ChatEngine, onClose: () -> Unit, onResetModel: suspend () -> Unit = {}) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val desk = remember { RunnerDesk(File(ctx.filesDir, RUNNER_DIR)) }
    // Hoisted above the tabs: a Phi draft survives PHI -> BOARD -> PHI and lands on the tile it was asked for.
    val phiDraft = remember { PhiBoardDraftController(gemma, PhiBoardLog(FileCheckpointStore(File(ctx.filesDir, RUNNER_DIR))), scope) }
    var state by remember { mutableStateOf<DeskState?>(null) }
    var busy by remember { mutableStateOf(true) }
    var tab by rememberSaveable { mutableStateOf(RunnerTab.BOARD) }
    var tile by rememberSaveable { mutableStateOf<String?>(null) }
    val entry = rememberSaveable(saver = StepEntry.Saver) { StepEntry() }
    LaunchedEffect(Unit) { state = withContext(Dispatchers.IO) { desk.load() }; busy = false }
    val actions = remember {
        RunnerActions(
            change = { act -> if (!busy) { busy = true; scope.launch { try { state = withContext(Dispatchers.IO) { act(desk) } } finally { busy = false } } } },
            copy = { clipboard.setText(AnnotatedString(it)) },
            draft = { step ->
                entry.stop(); entry.text = ""; entry.note = null; entry.drafted = false; entry.drafting = true
                val job = scope.launch(start = CoroutineStart.LAZY) { draft(gemma, step, entry) }
                entry.job = job
                job.invokeOnCompletion { scope.launch { if (entry.job === job) { entry.job = null; entry.drafting = false } } }
                job.start()
            },
        )
    }
    RunnerContent(state, tab, { tab = it; tile = null }, tile, { tile = it; tab = RunnerTab.QUESTS }, onClose, actions, entry = entry, phiDraft = phiDraft, onResetModel = onResetModel, onBackFromQuest = { tile = null })
}

@Composable
internal fun RunnerContent(
    state: DeskState?,
    tab: RunnerTab,
    onTab: (RunnerTab) -> Unit,
    selected: String?,
    onTile: (String) -> Unit,
    onClose: () -> Unit,
    actions: RunnerActions,
    editing: String? = null,
    entry: StepEntry = remember { StepEntry() },
    phiDraft: PhiBoardDraftController? = null,
    onResetModel: suspend () -> Unit = {},
    scroll: ScrollState = rememberScrollState(),
    onBackFromQuest: () -> Unit = {},
) {
    val ready = state?.view as? RunnerView.Ready
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Runner", ready?.status ?: "No run open") { PillButton("Close", onClose) }
            PillSegments(
                RunnerTab.entries, tab, { it.label }, onTab,
                Modifier.fillMaxWidth().padding(start = InstrumentSpacing.lg, end = InstrumentSpacing.lg, top = InstrumentSpacing.md),
            )
            Column(
                Modifier.weight(1f).imePadding().verticalScroll(scroll).padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
            ) {
                if (state == null) { Quiet("Reading the run log"); return@Column }
                state.problem?.let { Panel { Text(it, style = MaterialTheme.typography.bodyMedium, color = SignalKind.FAULT.ink()) } }
                when (tab) {
                    RunnerTab.BOARD -> {
                        state.result?.let { ResultPanel(it, actions) }
                        if (state.active) StepPanel(state, actions, entry) else StartPanel(actions)
                        when (val v = state.view) {
                            is RunnerView.Ready -> Board(v, onTile)
                            is RunnerView.Refused -> if (v.reason != RunnerTabSource.NO_RUN) Refused(v.reason)
                        }
                    }
                    RunnerTab.QUESTS -> Quests(state.quests, ready?.quests.orEmpty(), selected, actions, onBackFromQuest)
                    RunnerTab.CFO -> if (ready != null) Cfo(ready.cfo) else Quiet("Spend shows here once a run is open.")
                    RunnerTab.DECK -> Deck(state.deck, actions, editing)
                    RunnerTab.PHI -> PhiBoard(phiDraft, onResetModel)
                }
            }
        }
    }
}

// ---- Start, answer, stop ------------------------------------------------------------------------

@Composable
private fun Field(label: String, value: String, onValue: (String) -> Unit, lines: Int = 1) = OutlinedTextField(
    value, onValue, Modifier.fillMaxWidth(), label = { Text(label) }, minLines = lines, maxLines = maxOf(lines, 6), singleLine = lines == 1,
    shape = MaterialTheme.shapes.medium,
    colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
)

@Composable
private fun StartPanel(actions: RunnerActions) = Panel {
    var template by rememberSaveable { mutableStateOf(RunnerTemplate.RELEASE) }
    var input by rememberSaveable { mutableStateOf("") }
    Eyebrow("Start a run")
    Spacer(Modifier.height(InstrumentSpacing.sm))
    PillSegments(RunnerTemplate.entries, template, { it.label }, { template = it }, Modifier.fillMaxWidth())
    Spacer(Modifier.height(InstrumentSpacing.sm))
    Field(template.ask, input, { input = it }, lines = 2)
    Spacer(Modifier.height(InstrumentSpacing.md))
    PillButton("Start", { actions.change { it.start(template.json(), input) } }, Modifier.fillMaxWidth(), filled = true, enabled = input.isNotBlank())
}

/** What the finished run ended with. */
@Composable
private fun ResultPanel(result: RunResult, actions: RunnerActions) = Panel {
    Eyebrow("Run finished")
    Spacer(Modifier.height(InstrumentSpacing.xs))
    Text(result.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    if (!result.private) {
        Spacer(Modifier.height(InstrumentSpacing.sm))
        PillButton("Copy result", { actions.copy(result.text) })
    }
}

/** The step that waits on you, with everything needed to answer it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepPanel(state: DeskState, actions: RunnerActions, entry: StepEntry) = Panel {
    val cs = MaterialTheme.colorScheme
    val step = state.pending
    // Every way to end a run asks first: an ended run cannot be continued.
    var asking by rememberSaveable(step?.seen) { mutableStateOf(false) }
    var failing by rememberSaveable(step?.seen) { mutableStateOf(false) }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(if (failing) "End this run here?" else "Stop this run?") },
            text = { Text("It ends here and cannot be continued. Its log is kept.") },
            confirmButton = { TextButton(onClick = { asking = false; actions.change { if (failing && step != null) it.answer(step, false) else it.stop() } }) { Text("End run") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Keep going") } },
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Eyebrow(if (step == null) "Run paused" else "Your turn: ${step.coord}")
        PillButton("Stop", { failing = false; asking = true }, style = ControlStyle.OUTLINED)
    }
    if (step == null) {
        Quiet("The run was cut off between two steps.")
        Spacer(Modifier.height(InstrumentSpacing.md))
        PillButton("Continue", { actions.change { it.carryOn() } }, Modifier.fillMaxWidth(), filled = true)
        return@Panel
    }
    // Keyed by the log's length, so text written for one step never carries into the next.
    LaunchedEffect(step.seen) { entry.open(step.seen) }
    val text = if (entry.seen == step.seen) entry.text else ""
    Text(step.name, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
    Spacer(Modifier.height(InstrumentSpacing.xs))
    Quiet(if (step.canDraft) step.ask.replace("then paste its result.", "then paste its result, or let Gemma draft it.") else step.ask)
    if (step.private) Quiet("Private: keep this on the phone.", runnerAccent())
    if (step.material.isNotBlank()) {
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Text(step.material, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (!step.private) PillButton("Copy step", { actions.copy("${step.name}\n${step.ask}\n\n${step.material}") })
    }
    if (step.mode == StepMode.PASTE || step.canEdit) {
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Field(if (step.mode == StepMode.PASTE) "Result" else "Your answer (optional)", text, { if (!entry.drafting) { entry.text = it; if (it.isEmpty()) entry.drafted = false } }, lines = 2)
    }
    if (step.canDraft) DraftRow(step, text, entry, actions)
    Spacer(Modifier.height(InstrumentSpacing.md))
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
        when (step.mode) {
            StepMode.CHOOSE -> step.choices.forEach { c -> PillButton(pathLabel(c), { actions.change { it.answer(step, true, c) } }, filled = true) }
            StepMode.PASTE -> PillButton("Save result", { actions.change { it.answer(step, true, text) } }, filled = true, enabled = text.isNotBlank() && !entry.drafting)
            StepMode.APPROVE -> PillButton("Approve", { actions.change { it.answer(step, true, text.ifBlank { null }) } }, filled = true)
        }
        PillButton(if (step.mode == StepMode.APPROVE) "Reject" else "Failed", { failing = true; asking = true }, style = ControlStyle.OUTLINED)
    }
    Spacer(Modifier.height(InstrumentSpacing.xs))
    Quiet(if (step.mode == StepMode.APPROVE) "Reject ends the run." else "Failed ends the run.")
}

/** Gemma's draft fills the field above and waits there. It never replaces words already in the field. */
@Composable
private fun DraftRow(step: PendingStep, text: String, entry: StepEntry, actions: RunnerActions) {
    Spacer(Modifier.height(InstrumentSpacing.sm))
    when {
        entry.drafting -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Quiet(if (text.isEmpty()) "Gemma is reading the step" else "Gemma is writing", runnerAccent())
            PillButton("Stop draft", { entry.stop() }, style = ControlStyle.OUTLINED)
        }
        text.isBlank() -> PillButton("Draft with Gemma", { actions.draft(step) })
        entry.drafted -> Quiet("Gemma's draft, written on this phone. Check it before you save." + if (StepDraft.isCut(step)) " It read only the first part of the material." else "", runnerAccent())
    }
    entry.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = SignalKind.FAULT.ink()) }
}

/** "out_of_budget" and "AUDIT_PASS" as words. The graph's own value is what gets saved. */
internal fun pathLabel(condition: String): String = condition.replace('_', ' ').lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }

/** The one accent, for headings and for what waits on you: the theme's own amber, deep enough for text on light. */
@Composable
internal fun runnerAccent(): Color = if (isColdOccult()) ColdOccultPalette.gold else LocalInstrumentColors.current.signalCaution

@Composable
private fun Quiet(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

@Composable
private fun Eyebrow(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = runnerAccent())

@Composable
private fun Refused(reason: String) = Panel {
    Eyebrow("Nothing to show")
    Spacer(Modifier.height(InstrumentSpacing.sm))
    Text(reason, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(InstrumentSpacing.xs))
    Quiet("Runner only draws a run whose log passes every check.")
}

// ---- Board ------------------------------------------------------------------------------------

private fun TileMark.glyph(): String = when (this) {
    TileMark.DONE -> "●"
    TileMark.YOU -> "○"
    TileMark.GATE -> "◇"
    TileMark.WAIT -> "◆"
    TileMark.TRAP -> "■"
    TileMark.FOG -> "?"
    TileMark.SKIPPED -> "–"
}

@Composable
private fun TileMark.ink(): Color = when (this) {
    TileMark.DONE -> SignalKind.LOCAL.ink()
    TileMark.YOU, TileMark.WAIT -> runnerAccent()
    TileMark.GATE -> SignalKind.REMOTE.ink()
    TileMark.TRAP -> SignalKind.FAULT.ink()
    TileMark.FOG, TileMark.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Board(view: RunnerView.Ready, onTile: (String) -> Unit) {
    val board = view.board
    Text(view.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    Quiet("${board.settled} of ${board.tiles.size} steps settled")
    LinearProgressIndicator(progress = { board.settled.toFloat() / board.tiles.size.coerceAtLeast(1) }, Modifier.fillMaxWidth(), color = TileMark.DONE.ink(), trackColor = wellColor(), drawStopIndicator = {})
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
        BoardColumn.entries.forEach {
            Text(
                "${it.letter} ${it.label}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold, color = runnerAccent(), textAlign = TextAlign.Center, maxLines = 1,
            )
        }
    }
    BoardRows(board, onTile)
    Panel {
        Eyebrow("Lines")
        Spacer(Modifier.height(InstrumentSpacing.xs))
        Quiet("Green: the path this run took (${board.liveTraces}). Dashed: not reached yet (${board.pendingTraces}). Dashed red: goes back to retry (${board.chutes}). Closed paths are not drawn (${board.deadTraces}).")
        Spacer(Modifier.height(InstrumentSpacing.md))
        Eyebrow("Marks")
        Spacer(Modifier.height(InstrumentSpacing.xs))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
            TileMark.entries.forEach { Text("${it.glyph()} ${it.word}", style = MaterialTheme.typography.labelMedium, color = it.ink()) }
        }
        Spacer(Modifier.height(InstrumentSpacing.md))
        Quiet("Log: ${view.records} records, chain checked, head ${view.headHash.take(12)}")
    }
}

@Composable
private fun BoardRows(board: BoardView, onTile: (String) -> Unit) {
    val spots = remember { mutableStateMapOf<String, Rect>() }
    val inks = mapOf(
        TraceWord.PENDING to MaterialTheme.colorScheme.onSurfaceVariant, TraceWord.CHUTE to TileMark.TRAP.ink(), TraceWord.LIVE to TileMark.DONE.ink(),
    )
    // Live traces are drawn last, so the path the run took is never hidden under one it has not reached.
    val traces = remember(board) { listOf(TraceWord.PENDING, TraceWord.CHUTE, TraceWord.LIVE).flatMap { w -> board.traces.filter { it.word == w } } }
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val half = InstrumentSpacing.sm.toPx() / 2
            traces.forEach { t ->
                val from = spots[t.from]; val to = spots[t.to]
                if (from != null && to != null) drawPath(
                    tracePath(from, to, half), inks.getValue(t.word),
                    style = Stroke(InstrumentSize.stroke.toPx(), pathEffect = if (t.word == TraceWord.LIVE) null else PathEffect.dashPathEffect(floatArrayOf(half, half))),
                )
            }
        },
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
    ) {
        for (row in 1..board.rows) {
            var top by remember { mutableFloatStateOf(0f) }
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min).onPlaced { top = it.positionInParent().y },
                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
            ) {
                BoardColumn.entries.forEach { column ->
                    val tile = board.at(column, row)
                    if (tile == null) Spacer(Modifier.weight(1f))
                    else Tile(tile, Modifier.weight(1f).fillMaxHeight().onPlaced { spots[tile.nodeId] = it.boundsInParent().translate(0f, top) }) { onTile(tile.nodeId) }
                }
            }
        }
    }
}

/**
 * A trace that stays in the gaps between tiles, like a track on a circuit board: straight across to the next
 * column, else out under the tile, along the gap beside the target's column, and in from the target's left.
 */
internal fun tracePath(from: Rect, to: Rect, half: Float): Path = Path().apply {
    val sameRow = from.top == to.top
    if (sameRow && to.left > from.right && to.left - from.right < half * 4) {
        moveTo(from.right, from.center.y); lineTo(to.left, to.center.y)
    } else if (from.left == to.left && to.top > from.bottom && to.top - from.bottom < half * 4) {
        moveTo(from.center.x, from.bottom); lineTo(to.center.x, to.top)
    } else {
        val under = from.bottom + half
        val beside = to.left - half
        moveTo(from.center.x, from.bottom); lineTo(from.center.x, under); lineTo(beside, under)
        lineTo(beside, to.center.y); lineTo(to.left, to.center.y)
    }
}

@Composable
private fun Tile(tile: BoardTile, modifier: Modifier, onClick: () -> Unit) {
    val ink = tile.mark.ink()
    val shape = MaterialTheme.shapes.small
    val strong = tile.mark == TileMark.YOU || tile.mark == TileMark.TRAP
    Column(
        modifier
            .heightIn(min = InstrumentSize.listItemMin)
            .clip(shape)
            .background(panelColor())
            .border(if (strong) InstrumentSize.stroke else InstrumentSize.hairline, ink, shape)
            .clickable(role = Role.Button, onClickLabel = "Open this quest", onClick = onClick)
            .padding(InstrumentSpacing.sm)
            .clearAndSetSemantics { contentDescription = "${tile.coord}, ${tile.name}, ${tile.mark.word}" },
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tile.coord, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = ink)
            Text(tile.mark.glyph(), style = MaterialTheme.typography.labelMedium, color = ink)
        }
        Text(tile.name, style = MaterialTheme.typography.labelMedium.copy(hyphens = Hyphens.Auto), color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

// ---- Quests -----------------------------------------------------------------------------------

@Composable
private fun Quests(mine: List<MyQuest>, steps: List<QuestView>, selected: String?, actions: RunnerActions, onBack: () -> Unit) {
    val one = steps.firstOrNull { it.tile.nodeId == selected }
    if (one != null) {
        TextButton(onBack) { Text("← My quests") }
        Quest(one)
        return
    }
    MyQuests(mine, actions)
    val open = steps.filter { it.tile.mark != TileMark.DONE && it.tile.mark != TileMark.SKIPPED }
    if (open.isNotEmpty()) Eyebrow("Open steps in this run")
    open.forEach { Quest(it) }
}

/** Your own list. It sits beside the run and never changes its log. */
@Composable
private fun MyQuests(quests: List<MyQuest>, actions: RunnerActions) = Panel {
    val cs = MaterialTheme.colorScheme
    var text by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Eyebrow("My quests")
        if (quests.isNotEmpty()) Quiet("${quests.count { it.done }} of ${quests.size} done")
    }
    quests.forEachIndexed { i, q ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).toggleable(q.done, role = Role.Checkbox) { on -> actions.change { it.checkQuest(q.id, on) } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(q.done, null, Modifier.padding(end = InstrumentSpacing.sm, top = InstrumentSpacing.md, bottom = InstrumentSpacing.md))
                Text(
                    q.text, style = MaterialTheme.typography.bodyMedium, color = if (q.done) cs.onSurfaceVariant else cs.onSurface,
                    textDecoration = if (q.done) TextDecoration.LineThrough else null,
                )
            }
            QuestButton("Move ${q.text} up", "↑", i > 0) { actions.change { it.moveQuest(q.id, -1) } }
            QuestButton("Move ${q.text} down", "↓", i < quests.lastIndex) { actions.change { it.moveQuest(q.id, 1) } }
            QuestButton("Remove ${q.text}", "×", true) { actions.change { it.removeQuest(q.id) } }
        }
    }
    Spacer(Modifier.height(InstrumentSpacing.sm))
    Field("New quest", text, { text = it })
    Spacer(Modifier.height(InstrumentSpacing.sm))
    PillButton("Add quest", { val t = text; text = ""; actions.change { it.addQuest(t) } }, Modifier.fillMaxWidth(), filled = true, enabled = text.isNotBlank())
}

@Composable
private fun QuestButton(label: String, glyph: String, enabled: Boolean, onClick: () -> Unit) =
    ControlIconButton(label, onClick, enabled = enabled) { ink -> Text(glyph, style = MaterialTheme.typography.titleMedium, color = ink) }

@Composable
private fun Quest(q: QuestView) = Panel {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Eyebrow("${q.tile.coord} ${q.kind}")
        Text("${q.tile.mark.glyph()} ${q.tile.mark.word}", style = MaterialTheme.typography.labelLarge, color = q.tile.mark.ink())
    }
    Spacer(Modifier.height(InstrumentSpacing.xs))
    Text(q.tile.name, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
    Quiet(listOfNotNull(q.seat?.let { "Seat: $it" }, if (q.private) "Private, stays on the phone" else null).joinToString(", ").ifEmpty { "No seat" })
    q.edges.forEach { e ->
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            Text(if (e.incoming) "In" else "Out", Modifier.width(InstrumentSpacing.xxxl), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Text("${e.coord} ${e.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            Text(e.trace.word, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
    }
    Spacer(Modifier.height(InstrumentSpacing.md))
    Eyebrow("Done when")
    Quiet(q.doneWhen)
    if (q.tile.mark == TileMark.TRAP) {
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Quiet("This step was sent and no result was logged. It is never sent again from here.", SignalKind.FAULT.ink())
    }
}

// ---- CFO --------------------------------------------------------------------------------------

internal fun runnerUsd(micro: Long): String = String.format(Locale.US, "$%.2f", Money.usd(micro))

@Composable
private fun Cfo(c: CfoView) {
    Panel {
        Eyebrow("Spend in this run")
        Fact("Cost", "${runnerUsd(c.costMicro)} of ${runnerUsd(c.costCapMicro)}")
        Fact("Tokens", "${runnerCount(c.tokensUsed)} of ${runnerCount(c.tokensCap)}")
        Fact("Steps run", "${runnerCount(c.nodeRuns)} of ${runnerCount(c.nodeRunsCap.toLong())}")
        Fact("Time parked", "${c.parkedMs / 60_000} min")
    }
    Panel {
        Eyebrow("Income")
        Fact("Cash in", c.income)
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Quiet("The run log holds no income records.")
    }
    Panel {
        Eyebrow("Auto-runs")
        Spacer(Modifier.height(InstrumentSpacing.xs))
        Text(c.autoRuns, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

internal fun runnerCount(n: Long): String = String.format(Locale.US, "%,d", n)

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), horizontalArrangement = Arrangement.SpaceBetween) {
        Quiet(label)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    }
}

// ---- Deck -------------------------------------------------------------------------------------

@Composable
private fun Deck(cards: List<DeckCard>, actions: RunnerActions, editing: String?) {
    val (agents, others) = cards.partition { it.index != null }
    var edit by rememberSaveable { mutableStateOf(editing) }
    agents.forEach { c -> if (c.index == edit) AgentEditor(c, actions) { edit = null } else AgentCard(c) { edit = c.index } }
    if (others.isNotEmpty()) {
        Panel {
            Eyebrow("Other seats in this run")
            others.forEach { Fact(it.name, deckWork(it)) }
        }
    }
}

/** One agent: who they are, where they run, what they are good and bad at, then their work in this run. */
@Composable
private fun AgentCard(c: DeckCard, onEdit: () -> Unit) = Panel {
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = deckSpoken(c) }) { AgentFacts(c) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(deckWork(c), style = MaterialTheme.typography.labelLarge, color = if (c.inRun) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        PillButton("Edit", onEdit, Modifier.semantics { contentDescription = "Edit ${c.name}" }, style = ControlStyle.OUTLINED)
    }
}

@Composable
private fun AgentEditor(c: DeckCard, actions: RunnerActions, onDone: () -> Unit) = Panel {
    val index = c.index ?: return@Panel
    var name by rememberSaveable(index) { mutableStateOf(c.name) }
    var role by rememberSaveable(index) { mutableStateOf(c.role) }
    var strong by rememberSaveable(index) { mutableStateOf(c.strong.orEmpty()) }
    var weak by rememberSaveable(index) { mutableStateOf(c.weak.orEmpty()) }
    Eyebrow("Edit $index")
    Spacer(Modifier.height(InstrumentSpacing.sm))
    Field("Name", name, { name = it })
    Field("Role", role, { role = it })
    Field("Strong", strong, { strong = it })
    Field("Weak", weak, { weak = it })
    Spacer(Modifier.height(InstrumentSpacing.md))
    Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
        PillButton("Save", { actions.change { it.editAgent(index, name, role, strong, weak) }; onDone() }, filled = true, enabled = name.isNotBlank())
        PillButton("Cancel", onDone, style = ControlStyle.OUTLINED)
        if (c.edited) PillButton("Reset", { actions.change { it.resetAgent(index) }; onDone() }, style = ControlStyle.OUTLINED)
    }
}

@Composable
private fun AgentFacts(c: DeckCard) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Text(c.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        c.index?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = runnerAccent()) }
    }
    Quiet("${c.role}, ${c.place.replaceFirstChar(Char::lowercase)}")
    if (!c.strong.isNullOrEmpty() || !c.weak.isNullOrEmpty()) {
        Spacer(Modifier.height(InstrumentSpacing.md))
        Trait("Strong", c.strong.orEmpty())
        Spacer(Modifier.height(InstrumentSpacing.xs))
        Trait("Weak", c.weak.orEmpty())
    }
    Spacer(Modifier.height(InstrumentSpacing.md))
    if (c.inRun) {
        // The gap between done and left carries the split, so it does not rest on colour.
        Row(Modifier.fillMaxWidth().height(InstrumentSpacing.xs), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs)) {
            val left = c.tiles - c.done
            if (c.done > 0) Spacer(Modifier.weight(c.done.toFloat()).fillMaxHeight().clip(MaterialTheme.shapes.extraSmall).background(SignalKind.LOCAL.ink()))
            if (left > 0) Spacer(Modifier.weight(left.toFloat()).fillMaxHeight().clip(MaterialTheme.shapes.extraSmall).border(InstrumentSize.hairline, cs.outline, MaterialTheme.shapes.extraSmall))
        }
    }
}

@Composable
private fun Trait(label: String, text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
        Text(label, Modifier.width(InstrumentSpacing.minTouchTarget), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

internal fun deckWork(c: DeckCard): String = if (c.inRun) "${c.done} of ${c.tiles} steps done" else "Not in this run"

internal fun deckSpoken(c: DeckCard): String =
    listOfNotNull(c.name, c.role, c.place, c.strong?.let { "Strong: $it" }, c.weak?.let { "Weak: $it" }, deckWork(c)).joinToString(", ")
