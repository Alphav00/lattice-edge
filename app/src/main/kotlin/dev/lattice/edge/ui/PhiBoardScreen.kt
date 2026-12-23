package dev.lattice.edge.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ui.components.ControlStyle
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.PhiSize
import dev.lattice.edge.ui.theme.PhiSpacing

/*
 * Phi tab: Chi's Agents of Phi board (Board A1-D7, tile inspector, Deck bench and roster) as a native screen.
 * Everything is typed by hand on the phone and kept in the app's private SharedPreferences ("phi_board"). The seed
 * figures are the project notes of 19 Dec 2026 and are labelled as such; nothing here reads a repository or a device.
 */

private val Void = Color(0xFF08090F)
private val PanelBg = Color(0xFF141626)
private val WellBg = Color(0xFF0D0E18)
private val Gold = Color(0xFFE6C47A)
private val Cyan = Color(0xFF68E8DF)
private val Crimson = Color(0xFFFF6B8B)
private val Amethyst = Color(0xFFC4A7FF)
private val Cream = Color(0xFFF2EDE2)
private val Muted = Color(0xFFB7B2CC)
private val FogInk = Color(0xFF9B96B3)
private val Hair = Color(0xFF2A2C40)

internal enum class PhiState(val label: String, val mark: String, val ink: Color, val bg: Color, val line: Color) {
    DONE("Done", "●", Cyan, Color(0xFF0E2326), Cyan),
    YOU("You are here", "○", Color(0xFF0A0B12), Cyan, Cyan),
    GATE("Gate", "◫", Amethyst, Color(0xFF1D1835), Amethyst),
    WAIT("Waiting", "◆", Gold, Color(0xFF272010), Gold),
    TRAP("Trap", "■", Crimson, Color(0xFF2C1220), Crimson),
    FOG("Fog", "◌", FogInk, WellBg, Color(0xFF3A3C55)),
}

internal class PhiTile(val id: String, val title: String, val sub: String, val state: PhiState)

internal class PhiLane(val name: String, val tag: String, val tiles: List<PhiTile>)

private fun t(id: String, title: String, sub: String, s: PhiState) = PhiTile(id, title, sub, s)

internal val PhiLanes: List<PhiLane> = listOf(
    PhiLane("Phone", "1 · Act", listOf(t("A1", "Spec", "ok", PhiState.DONE), t("B1", "Patch", "cee214b", PhiState.DONE), t("C1", "You", "C0–C5", PhiState.YOU), t("D1", "Fix #1", "locked", PhiState.GATE))),
    PhiLane("Runner", "2 · Act", listOf(t("A2", "Spec", "v1.3.1", PhiState.DONE), t("B2", "Core", "tests ok", PhiState.DONE), t("C2", "Audit", "wait", PhiState.WAIT), t("D2", "Studio", "open", PhiState.FOG))),
    PhiLane("Revenue", "3 · Ale", listOf(t("A3", "Ops", "v1.1", PhiState.DONE), t("B3", "3 Inputs", "open", PhiState.TRAP), t("C3", "Offer", "locked", PhiState.FOG), t("D3", "Sell", "$", PhiState.FOG))),
    PhiLane("Candy", "4 · Cam", listOf(t("A4", "v14.2", "ok", PhiState.DONE), t("B4", "Alpha", "29 fr", PhiState.FOG), t("C4", "Import", "", PhiState.FOG), t("D4", "Theme", "", PhiState.FOG))),
    PhiLane("Hex s3", "5 · Chu", listOf(t("A5", "Spec", "HP-01", PhiState.DONE), t("B5", "Chute", "3 fail", PhiState.TRAP), t("C5", "Hold", "wait", PhiState.FOG), t("D5", "Build", "", PhiState.FOG))),
    PhiLane("/memory", "6 · Ale", listOf(t("A6", "Spec", "v2", PhiState.DONE), t("B6", "No Rcpt", "check", PhiState.TRAP), t("C6", "Mon 9A", "", PhiState.FOG), t("D6", "Promo", "", PhiState.FOG))),
    PhiLane("Relay", "7 · Ale", listOf(t("A7", "Audit", "done", PhiState.DONE), t("B7", "Down", "03:00Z", PhiState.TRAP), t("C7", "Quota", "check", PhiState.WAIT), t("D7", "Ack", "", PhiState.FOG))),
)

private val PhiLinks = listOf("B2 ↗ C1" to Gold, "C2 ↘ C3" to Amethyst, "C7 ↗ C2" to Amethyst, "B5 ↩ A5" to Crimson)

private class PhiSeat(val key: String, val name: String, val tag: String, val role: String, val line: String, val no: String, val foot: String, val local: Boolean)

private val PhiSeats = listOf(
    PhiSeat("q", "Q", "Cloud", "Strategist", "⊘ Priv · burn high", "#001", "4 errata", false),
    PhiSeat("rover6", "#ROVER6", "Exec", "Field exec", "Q-Tri · AR-3 shim", "#002", "7 errata", false),
    PhiSeat("s4ta", "S4TA", "Overw.", "Agent in chair", "⊘ Priv · extract", "#003", "4 errata", false),
    PhiSeat("val", "VAL", "Local", "Local Gemma", "✓ Priv OK · 1-slot", "#004", "RCA v1.2", true),
    PhiSeat("bunny", "BUNNY", "Sub 5h", "MiniMax sub", "⊘ Priv · \$0 extra", "#005", "Audit #1", false),
    PhiSeat("gemini", "GEMINI", "Mail", "Second opinion", "⊘ Priv · task ACK", "#006", "gemini@", false),
)

private val SeatStates = listOf("ready", "busy", "paused", "offline")

private class PhiStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("phi_board", Context.MODE_PRIVATE)
    fun state(t: PhiTile): PhiState = sp.getString("tile.${t.id}", null)?.let { n -> PhiState.entries.firstOrNull { it.name == n } } ?: t.state
    fun setState(id: String, s: PhiState) = sp.edit().putString("tile.$id", s.name).apply()
    fun note(id: String): String = sp.getString("note.$id", "") ?: ""
    fun setNote(id: String, v: String) = sp.edit().putString("note.$id", v).apply()
    fun seat(k: String): String = sp.getString("seat.$k", null) ?: "ready"
    fun setSeat(k: String, v: String) = sp.edit().putString("seat.$k", v).apply()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhiBoard(controller: PhiBoardDraftController? = null, onResetModel: suspend () -> Unit = {}) {
    val ctx = LocalContext.current
    val store = remember { PhiStore(ctx) }
    val states = remember { mutableStateMapOf<String, PhiState>().also { m -> PhiLanes.forEach { l -> l.tiles.forEach { m[it.id] = store.state(it) } } } }
    val seats = remember { mutableStateMapOf<String, String>().also { m -> PhiSeats.forEach { m[it.key] = store.seat(it.key) } } }
    var sel by rememberSaveable { mutableStateOf("C2") }
    val all = PhiLanes.flatMap { it.tiles }
    // The hand-typed note, kept above the panels so an accepted draft can be written into it.
    var note by remember(sel) { mutableStateOf(store.note(sel)) }
    // Accepting never overwrites: an existing note keeps its own words and the draft follows a separator line.
    val acceptDraft: (TileDraft, String?) -> Unit = { staged, applyState ->
        val existing = store.note(sel)
        val text = if (staged.parsed.parseOk) staged.parsed.note else staged.parsed.raw.trim()
        val next = if (existing.isBlank()) text else existing + "\n---\n" + text
        store.setNote(sel, next)
        note = next
        // A suggested state is only ever applied by the Accept + set tap, never by the draft itself.
        if (applyState != null) PhiState.entries.firstOrNull { it.name == applyState }?.let { s -> states[sel] = s; store.setState(sel, s) }
        controller?.accept(sel, applyState, if (existing.isBlank()) "set" else "append", staged.parsed.parseOk)
    }
    Column(verticalArrangement = Arrangement.spacedBy(PhiSpacing.xl)) {
        PhiPanel {
            Column(verticalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
                Row(Modifier.fillMaxWidth().padding(start = PhiSize.laneIndent), horizontalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
                    listOf("A · Idea", "B · Build", "C · Test", "D · Gate").forEach {
                        Text(it, Modifier.weight(1f), color = Gold, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
                PhiLanes.forEach { lane ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
                        Column(
                            Modifier.size(width = PhiSize.tile, height = PhiSize.tile).background(WellBg, RoundedCornerShape(PhiSize.cornerTile)).border(InstrumentSize.hairline, Color(0xFF3A3350), RoundedCornerShape(PhiSize.cornerTile)).padding(horizontal = PhiSpacing.sm),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(lane.name, color = Cream, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                            Text(lane.tag, color = Gold, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                        }
                        lane.tiles.forEach { tile ->
                            val st = states[tile.id] ?: tile.state
                            val shape = RoundedCornerShape(PhiSize.cornerTile)
                            val dim = st == PhiState.FOG
                            Column(
                                Modifier.weight(1f).height(PhiSize.tile).background(st.bg, shape)
                                    .border(BorderStroke(if (tile.id == sel) PhiSize.edgeStrong else PhiSize.edgeThin, if (tile.id == sel) Cream else st.line), shape)
                                    .clickable { sel = tile.id }
                                    .semantics { contentDescription = "Tile ${tile.id}, ${tile.title} ${tile.sub}, ${st.label}" }
                                    .padding(horizontal = PhiSpacing.sm, vertical = InstrumentSpacing.xs),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(tile.id, color = st.ink, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    Text(st.mark, color = st.ink, fontSize = 9.sp)
                                }
                                Text(tile.title, color = if (st == PhiState.YOU) st.ink else if (dim) Muted else Cream, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(tile.sub, color = if (st == PhiState.YOU) st.ink else FogInk, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(PhiSpacing.grid), verticalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
            PhiLinks.forEach { (l, c) -> Text(l, color = c, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, modifier = Modifier.border(InstrumentSize.hairline, c, RoundedCornerShape(PhiSize.cornerChip)).padding(horizontal = PhiSpacing.grid, vertical = InstrumentSpacing.xxs)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.md), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
            PhiState.entries.forEach { Text("${it.mark} ${it.label}", color = if (it == PhiState.YOU) Cyan else it.ink, fontSize = 11.sp) }
        }
        val cur = all.first { it.id == sel }
        val curState = states[sel] ?: cur.state
        PhiPanel(border = curState.line) {
            Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                Text("Tile ${cur.id} · ${PhiLanes.first { l -> l.tiles.any { it.id == sel } }.name} lane", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(cur.title + if (cur.sub.isNotEmpty()) " · ${cur.sub}" else "", color = Cream, fontSize = 18.sp, fontFamily = FontFamily.Serif)
                Text("Set this tile", color = Muted, fontSize = 11.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(PhiSpacing.grid), verticalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
                    PhiState.entries.forEach { s ->
                        val on = s == curState
                        Box(
                            Modifier.heightIn(min = PhiSize.rowMin).background(if (on) s.line else WellBg, RoundedCornerShape(PhiSize.cornerTile)).border(InstrumentSize.hairline, s.line, RoundedCornerShape(PhiSize.cornerTile))
                                .clickable { states[sel] = s; store.setState(sel, s); controller?.clearShadow(sel) }.padding(horizontal = InstrumentSpacing.md),
                            contentAlignment = Alignment.Center,
                        ) { Text(s.label, color = if (on) Void else Cream, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                }
                OutlinedTextField(note, { note = it; store.setNote(sel, it); controller?.clearShadow(sel) }, Modifier.fillMaxWidth(), label = { Text("Note for ${cur.id}") }, minLines = 2)
                if (controller != null) {
                    val busy = controller.inFlightTileId != null
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(PhiSpacing.grid), verticalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
                        PillButton("Draft with Gemma", { controller.draft(sel, cur.title, cur.sub, curState.name, store.note(sel)) }, enabled = !busy)
                        if (busy) PillButton("Cancel", { controller.cancel() }, style = ControlStyle.OUTLINED)
                        PillButton("Reset model", { controller.resetModel(onResetModel) }, style = ControlStyle.OUTLINED)
                    }
                    if (busy) Text("VAL is drafting tile ${controller.inFlightTileId}; the draft lands on that tile, not on this one.", color = Cyan, fontSize = 11.sp)
                    controller.message?.let { Text(it, color = Gold, fontSize = 11.sp) }
                }
                PhiHandoffInspector(phiHandoffPreview(sel, cur.title, cur.sub, curState.name, note, controller?.shadowScores?.get(sel), controllerAvailable = controller != null))
                Text("A tile only counts as Done after your Pixel run.", color = Muted, fontSize = 11.sp)
            }
        }
        // The staging card: what VAL said about this tile, held apart from the note above until the user accepts it.
        val staged = controller?.pending?.get(sel)
        if (staged != null) {
            PhiPanel(border = Cyan) {
                Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    Text("VAL · draft", color = Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    if (!staged.parsed.parseOk) Text("raw fallback", color = Crimson, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    Text(if (staged.parsed.parseOk) staged.parsed.note else staged.parsed.raw.trim(), color = Cream, fontSize = 12.sp)
                    staged.parsed.proposedState?.let { s ->
                        Text("suggestion only: $s", color = Amethyst, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.border(InstrumentSize.hairline, Amethyst, RoundedCornerShape(PhiSize.cornerChip)).padding(horizontal = PhiSpacing.sm, vertical = InstrumentSize.hairline))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(PhiSpacing.grid), verticalArrangement = Arrangement.spacedBy(PhiSpacing.grid)) {
                        PillButton("Accept note", { acceptDraft(staged, null) })
                        val proposed = staged.parsed.proposedState
                        if (proposed != null) PillButton(if (proposed == "DONE") "Apply DONE (Pixel verified)" else "Accept + set $proposed", { acceptDraft(staged, proposed) })
                        PillButton("Reject", { controller?.reject(sel) }, style = ControlStyle.OUTLINED)
                    }
                }
            }
        }
        PhiPanel {
            Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                Text("ACTIVE FIELD BENCH (1 LOCAL SLOT · NO OOM)", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    Column(Modifier.weight(1f).background(Color(0xFF0E2326), RoundedCornerShape(PhiSize.cornerCard)).border(PhiSize.edgeThin, Cyan, RoundedCornerShape(PhiSize.cornerCard)).padding(PhiSpacing.xl)) {
                        Text("Local slot (1/1)", color = Cyan, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text("Val · on-device", color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("Private OK · \$0", color = Muted, fontSize = 11.sp)
                    }
                    Column(Modifier.weight(1f).background(Color(0xFF1D1835), RoundedCornerShape(PhiSize.cornerCard)).border(PhiSize.edgeThin, Amethyst, RoundedCornerShape(PhiSize.cornerCard)).padding(PhiSpacing.xl)) {
                        Text("Off-line sub", color = Amethyst, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text("Bunny · MiniMax", color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("No private · 5h/7d", color = Muted, fontSize = 11.sp)
                    }
                }
            }
        }
        PhiPanel {
            Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                Text("SUMMONABLE ROSTER (TAP A CARD TO CHANGE ITS STATUS)", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                PhiSeats.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                        pair.forEach { s ->
                            val cur2 = seats[s.key] ?: "ready"
                            Column(
                                Modifier.weight(1f).heightIn(min = PhiSize.cardMin).background(if (s.local) Color(0xFF0E2326) else WellBg, RoundedCornerShape(PhiSize.cornerCard))
                                    .border(PhiSize.edgeThin, if (s.local) Cyan else Color(0xFF3A3C55), RoundedCornerShape(PhiSize.cornerCard))
                                    .clickable { val n = SeatStates[(SeatStates.indexOf(cur2) + 1) % SeatStates.size]; seats[s.key] = n; store.setSeat(s.key, n) }
                                    .semantics { contentDescription = "${s.name} card, ${cur2}, tap to change" }
                                    .padding(PhiSpacing.xl),
                                verticalArrangement = Arrangement.spacedBy(PhiSpacing.xs),
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(s.name, color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, maxLines = 1)
                                    Text(s.tag, color = Void, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false, modifier = Modifier.background(Gold, RoundedCornerShape(PhiSize.cornerChip)).padding(horizontal = PhiSpacing.sm, vertical = InstrumentSize.hairline))
                                }
                                Text(s.role, color = Cream, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(s.line, color = Muted, fontSize = 11.sp)
                                Text(cur2, color = if (cur2 == "ready") Cyan else if (cur2 == "offline") Crimson else Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(s.no, color = Gold, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                    Text(s.foot, color = Muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }
        }
        Text("A6: builder warrior locked out of audit slot · I7: cloud warriors blocked on private tiles", color = Cyan, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        Text("Tile figures are the project notes of 19 Dec 2026, typed in by hand. Your taps and notes stay on this phone.", color = Muted, fontSize = 11.sp)
    }
}

/** Collapsed by default. It only shows [preview]: no button in here edits, stores, logs or sends anything. */
@Composable
private fun PhiHandoffInspector(preview: PhiHandoffPreview) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = PhiSize.rowMin)
                .clickable(onClickLabel = if (open) "Collapse" else "Expand", role = Role.Button) { open = !open },
            contentAlignment = Alignment.CenterStart,
        ) { Text("${if (open) "▾" else "▸"} Handoff payload", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        if (open) {
            Column(
                Modifier.fillMaxWidth().background(WellBg, RoundedCornerShape(PhiSize.cornerCard)).padding(InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
            ) {
                Text(preview.payload, color = Cream, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Text(preview.shadow, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun PhiPanel(border: Color = Hair, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().background(PanelBg, RoundedCornerShape(PhiSize.cornerPanel)).border(InstrumentSize.hairline, border, RoundedCornerShape(PhiSize.cornerPanel)).padding(InstrumentSpacing.md)) { content() }
}
