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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.lattice.edge.runner.BoardColumn
import dev.lattice.edge.runner.BoardTile
import dev.lattice.edge.runner.BoardView
import dev.lattice.edge.runner.CfoView
import dev.lattice.edge.runner.DeckCard
import dev.lattice.edge.runner.Money
import dev.lattice.edge.runner.QuestView
import dev.lattice.edge.runner.RunnerTabSource
import dev.lattice.edge.runner.RunnerView
import dev.lattice.edge.runner.TileMark
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.isColdOccult
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Runner: four read-only views of one run, Board, Quests, CFO and Deck (Agents of Phi canvas v1.4). All of it
 * comes from RunnerProjection, project(G, fold(apply, Λ)). There is no run, approve, retry or resend control
 * here, and there must be none until AR-2 (empty replay) and AR-5 pass green.
 */

/** The run files' folder inside the app's private storage. Nothing on this screen writes to it. */
private const val RUNNER_DIR = "runner"

internal enum class RunnerTab(val label: String) { BOARD("Board"), QUESTS("Quests"), CFO("CFO"), DECK("Deck") }

@Composable
fun RunnerScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var view by remember { mutableStateOf<RunnerView?>(null) }
    var tab by rememberSaveable { mutableStateOf(RunnerTab.BOARD) }
    var tile by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { view = withContext(Dispatchers.IO) { RunnerTabSource.read(File(ctx.filesDir, RUNNER_DIR)) } }
    RunnerContent(view, tab, { tab = it; tile = null }, tile, { tile = it; tab = RunnerTab.QUESTS }, onClose)
}

@Composable
internal fun RunnerContent(
    view: RunnerView?,
    tab: RunnerTab,
    onTab: (RunnerTab) -> Unit,
    selected: String?,
    onTile: (String) -> Unit,
    onClose: () -> Unit,
    scroll: ScrollState = rememberScrollState(),
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Runner", (view as? RunnerView.Ready)?.status ?: "Read-only") { PillButton("Close", onClose) }
            PillSegments(
                RunnerTab.entries, tab, { it.label }, onTab,
                Modifier.fillMaxWidth().padding(start = InstrumentSpacing.lg, end = InstrumentSpacing.lg, top = InstrumentSpacing.md),
            )
            Column(
                Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
            ) {
                when (view) {
                    null -> Quiet("Reading the run log")
                    is RunnerView.Refused -> Refused(view.reason)
                    is RunnerView.Ready -> when (tab) {
                        RunnerTab.BOARD -> Board(view, onTile)
                        RunnerTab.QUESTS -> Quests(view.quests, selected)
                        RunnerTab.CFO -> Cfo(view.cfo)
                        RunnerTab.DECK -> Deck(view.deck)
                    }
                }
            }
        }
    }
}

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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
        BoardColumn.entries.forEach {
            Text(
                "${it.letter} ${it.label}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold, color = runnerAccent(), textAlign = TextAlign.Center, maxLines = 1,
            )
        }
    }
    BoardRows(board, onTile)
    Panel {
        Eyebrow("Traces")
        Spacer(Modifier.height(InstrumentSpacing.xs))
        Quiet("${board.liveTraces} live, ${board.pendingTraces} pending, ${board.deadTraces} closed, ${board.chutes} chutes")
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
    for (row in 1..board.rows) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
            BoardColumn.entries.forEach { column ->
                val tile = board.at(column, row)
                if (tile == null) Spacer(Modifier.weight(1f)) else Tile(tile, Modifier.weight(1f).fillMaxHeight()) { onTile(tile.nodeId) }
            }
        }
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
private fun Quests(quests: List<QuestView>, selected: String?) {
    val open = quests.filter { it.tile.mark != TileMark.DONE && it.tile.mark != TileMark.SKIPPED }
    val shown = quests.firstOrNull { it.tile.nodeId == selected }?.let(::listOf) ?: open
    if (shown.isEmpty()) Quiet("No open quests. Tap a tile on the board to see how it connects.")
    shown.forEach { Quest(it) }
}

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
private fun Deck(cards: List<DeckCard>) {
    val (agents, others) = cards.partition { it.index != null }
    agents.forEach { AgentCard(it) }
    if (others.isNotEmpty()) {
        Panel {
            Eyebrow("Other seats in this run")
            others.forEach { Fact(it.name, deckWork(it)) }
        }
    }
}

/** One agent: who they are, where they run, what they are good and bad at, then their work in this run. */
@Composable
private fun AgentCard(c: DeckCard) = Panel(Modifier.clearAndSetSemantics { contentDescription = deckSpoken(c) }) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Text(c.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        c.index?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = runnerAccent()) }
    }
    Quiet("${c.role}, ${c.place.replaceFirstChar(Char::lowercase)}")
    if (c.strong != null && c.weak != null) {
        Spacer(Modifier.height(InstrumentSpacing.md))
        Trait("Strong", c.strong!!)
        Spacer(Modifier.height(InstrumentSpacing.xs))
        Trait("Weak", c.weak!!)
    }
    Spacer(Modifier.height(InstrumentSpacing.md))
    if (c.inRun) {
        // The gap between done and left carries the split, so it does not rest on colour.
        Row(Modifier.fillMaxWidth().height(InstrumentSpacing.xs), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs)) {
            val left = c.tiles - c.done
            if (c.done > 0) Spacer(Modifier.weight(c.done.toFloat()).fillMaxHeight().clip(MaterialTheme.shapes.extraSmall).background(SignalKind.LOCAL.ink()))
            if (left > 0) Spacer(Modifier.weight(left.toFloat()).fillMaxHeight().clip(MaterialTheme.shapes.extraSmall).border(InstrumentSize.hairline, cs.outline, MaterialTheme.shapes.extraSmall))
        }
        Spacer(Modifier.height(InstrumentSpacing.sm))
    }
    Text(deckWork(c), style = MaterialTheme.typography.labelLarge, color = if (c.inRun) cs.onSurface else cs.onSurfaceVariant)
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
