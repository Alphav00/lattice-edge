package dev.lattice.edge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.lattice.edge.board.AuditTone
import dev.lattice.edge.board.ContractGateResult
import dev.lattice.edge.board.NativeBoardCanvasSpec
import dev.lattice.edge.board.TelemetryRingBuffer
import dev.lattice.edge.board.auditBadgeTone
import dev.lattice.edge.board.runNativeBoardNegativeControls
import dev.lattice.edge.board.runProbeSafely
import dev.lattice.edge.ui.theme.InstrumentShapes
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private object BoardCommandPalette {
    val Bg = Color(0xFF0B0F17)
    val Surface = Color(0xFF111827)
    val SurfaceElevated = Color(0xFF172033)
    val Border = Color(0xFF243044)
    val DotGrid = Color(0xFF1E293B)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextDim = Color(0xFF94A3B8)
    val PawnGold = Color(0xFFFDE047)
    val PawnGlow = Color(0x33FDE047)
    val EdgeCyan = Color(0xFF38BDF8)
    val EdgeAmber = Color(0xFFF59E0B)
    val EdgeCoral = Color(0xFFFB7185)
    val PassGreen = Color(0xFF34D399)
    val HoldRed = Color(0xFFEF4444)
    val SpotA = Color(0xFF38BDF8)
    val SpotB = Color(0xFF818CF8)
    val SpotC = Color(0xFF2DD4BF)
    val SpotD = Color(0xFFF59E0B)
    val SpotE = Color(0xFF34D399)
}

private enum class BoardViewMode { SPOTS_5, GRID_72 }

data class BoardNodeOverride(
    val title: String,
    val seat: String,
    val instructions: String,
    val done: Boolean = false,
)

data class BoardRunnerSnapshot(
    val activeRun: Boolean = false,
    val runLabel: String = "No active run",
    val logHeadShort: String = "UNSUPPLIED",
    val settledSteps: Int = 0,
    val totalSteps: Int = 0,
    val activeStepTitle: String? = null,
    val overrides: Map<String, BoardNodeOverride> = emptyMap(),
)

private fun mapSpotToGridNode(id: String): String = when (id) {
    "A" -> "S1-1"
    "B" -> "S2-1"
    "C" -> "S3-1"
    "D" -> "S4-1"
    "E" -> "S5-1"
    else -> if (id.startsWith("S")) id else "S1-1"
}

private fun mapGridNodeToSpot(id: String): String = when {
    id in setOf("A", "B", "C", "D", "E") -> id
    id.startsWith("S1-") -> "A"
    id.startsWith("S2-") -> "B"
    id.startsWith("S3-") -> "C"
    id.startsWith("S4-") -> "D"
    id.startsWith("S5-") || id.startsWith("S6-") -> "E"
    else -> "A"
}

private data class SpotSpec(
    val id: String,
    val title: String,
    val seat: String,
    val accent: Color,
    val facetsDone: Int,
    val facetsTotal: Int,
    val contract: String,
)

private val CORE_SPOTS = listOf(
    SpotSpec("A", "INTAKE", "S1_BUILDER", BoardCommandPalette.SpotA, 0, 0, "Parse task envelope, bind inputs, lock scope fences"),
    SpotSpec("B", "DRAFT", "S2_DEBUGGER", BoardCommandPalette.SpotB, 0, 0, "Generate artifact draft & DAG edge plan"),
    SpotSpec("C", "VERIFY", "S3_RESEARCHER", BoardCommandPalette.SpotC, 0, 0, "Run static gates, ZP check & ring-buffer probes"),
    SpotSpec("D", "AUDIT", "S4_AUDITOR", BoardCommandPalette.SpotD, 0, 0, "Independent audit seat review · HOLD until green"),
    SpotSpec("E", "RELEASE", "S5_WEAVER", BoardCommandPalette.SpotE, 0, 0, "Merge receipt, handoff packet & S6_ORCHESTRATOR sign-off"),
)

private val OPTION_A_SEATS = listOf(
    "S1_BUILDER",
    "S2_DEBUGGER",
    "S3_RESEARCHER",
    "S4_AUDITOR",
    "S5_WEAVER",
    "S6_ORCHESTRATOR",
)

private val SEAT_ACCENTS = listOf(
    BoardCommandPalette.SpotA,
    BoardCommandPalette.SpotB,
    BoardCommandPalette.SpotC,
    BoardCommandPalette.SpotD,
    BoardCommandPalette.SpotE,
    BoardCommandPalette.PawnGold,
)

private data class InspectedNode(
    val id: String,
    val title: String,
    val seat: String,
    val accent: Color,
    val contract: String,
    val facetsDone: Int,
    val facetsTotal: Int,
)

/**
 * 100% native Jetpack Compose OLED command-board canvas (zero WebViews, zero raw .dp literals).
 *
 * Enforces the 12.sp typography floor, 48.dp touch targets via [InstrumentSpacing.minTouchTarget],
 * bounded 1 MiB TelemetryRingBuffer metrics display with `remember(ringBuffer.version)`,
 * TAMPER_EVIDENT_LOCAL_ONLY chain label, and full-bleed EXPAND/FULLSCREEN Dialog mode so
 * pinch-zoom/pan gestures never fight an outer scrolling container.
 */
@Composable
fun NativeBoardCanvasScreen(
    gates: List<ContractGateResult>,
    ringBuffer: TelemetryRingBuffer,
    auditStatus: String = "FPS_OK_THERMAL_PENDING_ADB",
    runnerSnapshot: BoardRunnerSnapshot = BoardRunnerSnapshot(),
    onSaveNodeEdit: ((nodeId: String, override: BoardNodeOverride) -> Unit)? = null,
    onRunNode: ((nodeId: String, seat: String, instructions: String) -> Unit)? = null,
    onMarkNodeDone: ((nodeId: String, done: Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var fullscreen by remember { mutableStateOf(false) }
    var activeSpotId by remember { mutableStateOf("A") }
    var viewMode by remember { mutableStateOf(BoardViewMode.SPOTS_5) }
    var selectedSeatIndex by remember { mutableIntStateOf(0) }
    var negSummary by remember { mutableStateOf<String?>(null) }

    val content: @Composable (Boolean, () -> Unit, Modifier) -> Unit = { isFull, onToggleFull, m ->
        BoardCommandSurface(
            gates = gates,
            ringBuffer = ringBuffer,
            auditStatus = auditStatus,
            runnerSnapshot = runnerSnapshot,
            onSaveNodeEdit = onSaveNodeEdit,
            onRunNode = onRunNode,
            onMarkNodeDone = onMarkNodeDone,
            isFullscreen = isFull,
            onToggleFullscreen = onToggleFull,
            activeSpotId = activeSpotId,
            onMovePawn = { activeSpotId = it },
            viewMode = viewMode,
            onToggleMode = {
                if (viewMode == BoardViewMode.SPOTS_5) {
                    activeSpotId = mapSpotToGridNode(activeSpotId)
                    viewMode = BoardViewMode.GRID_72
                } else {
                    activeSpotId = mapGridNodeToSpot(activeSpotId)
                    viewMode = BoardViewMode.SPOTS_5
                }
            },
            selectedSeatIndex = selectedSeatIndex,
            onSelectSeat = { selectedSeatIndex = it },
            negSummary = negSummary,
            onRunNegControls = {
                val (passed, total) = runNativeBoardNegativeControls()
                val probeRecovery = runProbeSafely("canvas") { error("probe_fault") }
                val recoveryOk = !probeRecovery.ok && probeRecovery.view == "canvas"
                negSummary = if (recoveryOk && passed == total) "NEG $passed/$total" else "NEG $passed/$total!"
            },
            modifier = m,
        )
    }

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            content(
                true,
                { fullscreen = false },
                Modifier
                    .fillMaxSize()
                    .background(BoardCommandPalette.Bg)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            )
        }
    } else {
        content(false, { fullscreen = true }, modifier)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BoardCommandSurface(
    gates: List<ContractGateResult>,
    ringBuffer: TelemetryRingBuffer,
    auditStatus: String,
    runnerSnapshot: BoardRunnerSnapshot,
    onSaveNodeEdit: ((String, BoardNodeOverride) -> Unit)?,
    onRunNode: ((String, String, String) -> Unit)?,
    onMarkNodeDone: ((String, Boolean) -> Unit)?,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    activeSpotId: String,
    onMovePawn: (String) -> Unit,
    viewMode: BoardViewMode,
    onToggleMode: () -> Unit,
    selectedSeatIndex: Int,
    onSelectSeat: (Int) -> Unit,
    negSummary: String?,
    onRunNegControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ringVersion by ringBuffer.versionFlow.collectAsState()
    val metrics = remember(ringVersion) { ringBuffer.metrics() }
    val tone = auditBadgeTone(auditStatus)
    val badgeColor = when (tone) {
        AuditTone.TEAL -> BoardCommandPalette.SpotC
        AuditTone.AMBER -> BoardCommandPalette.EdgeAmber
        AuditTone.RED -> BoardCommandPalette.HoldRed
        AuditTone.MUTED -> BoardCommandPalette.TextDim
    }
    val allGatesPass = gates.isNotEmpty() && gates.all { it.passed }
    val gateLabel = if (allGatesPass && tone == AuditTone.TEAL) "PASS" else "HOLD"
    val gateColor = if (gateLabel == "PASS") BoardCommandPalette.PassGreen else BoardCommandPalette.EdgeAmber

    val doneOverrideCount = runnerSnapshot.overrides.values.count { it.done }
    val liveSettled = runnerSnapshot.settledSteps + doneOverrideCount
    val liveTotal = runnerSnapshot.totalSteps.coerceAtLeast(if (liveSettled > 0) liveSettled else 0)
    val budgetRatio = if (liveTotal > 0) {
        (liveSettled.toFloat() / liveTotal.toFloat()).coerceIn(0f, 1f)
    } else {
        (1f - (ringBuffer.usedBytes.toFloat() / ringBuffer.maxBytes.toFloat())).coerceIn(0f, 1f)
    }
    val doubtRatio = if (gates.isEmpty()) 0.5f else (gates.count { !it.passed }.toFloat() / gates.size.toFloat()).coerceIn(0f, 1f)

    var scale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var inspected by remember { mutableStateOf<InspectedNode?>(null) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(InstrumentSize.hairline, BoardCommandPalette.Border, if (isFullscreen) InstrumentShapes.extraSmall else InstrumentShapes.medium),
        color = BoardCommandPalette.Bg,
        shape = if (isFullscreen) InstrumentShapes.extraSmall else InstrumentShapes.medium,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact Top HUD bar: C & D arc gauges, Pawn chip, Gate pill, Expand/Exit toggle
            CommandHudBar(
                budgetRatio = budgetRatio,
                doubtRatio = doubtRatio,
                activeSpotId = activeSpotId,
                gateLabel = gateLabel,
                gateColor = gateColor,
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
            )

            // Interactive viewport with dot-grid background & pinch-zoom/pan
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .background(BoardCommandPalette.Bg)
                    .pointerInput(viewMode, isFullscreen) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(0.65f, 2.4f)
                            scale = nextScale
                            panX += pan.x
                            panY += pan.y
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawDotGrid(color = BoardCommandPalette.DotGrid)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = panX
                            translationY = panY
                        },
                ) {
                    if (viewMode == BoardViewMode.SPOTS_5) {
                        FiveSpotsBoardView(
                            activeSpotId = activeSpotId,
                            onInspect = { spot ->
                                inspected = InspectedNode(
                                    id = spot.id,
                                    title = spot.title,
                                    seat = spot.seat,
                                    accent = spot.accent,
                                    contract = spot.contract,
                                    facetsDone = spot.facetsDone,
                                    facetsTotal = spot.facetsTotal,
                                )
                            },
                        )
                    } else {
                        Lattice72GridView(
                            activeSpotId = activeSpotId,
                            selectedSeatIndex = selectedSeatIndex,
                            onSelectSeat = onSelectSeat,
                            onInspectNode = { node -> inspected = node },
                        )
                    }
                }
            }

            // Bottom telemetry strip: two non-overlapping pills/lines on 411dp width
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BoardCommandPalette.Surface)
                    .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs),
            ) {
                Text(
                    text = "LOCAL_ONLY · NO_ED25519",
                    color = badgeColor,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = if (metrics.count == 0) {
                        "p99: UNOBSERVED"
                    } else {
                        "p99: ${"%.1f".format(Locale.US, metrics.p99Ms)}ms"
                    },
                    color = BoardCommandPalette.TextDim,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = "run: ${runnerSnapshot.settledSteps}/${runnerSnapshot.totalSteps} · sha:${runnerSnapshot.logHeadShort}",
                    color = BoardCommandPalette.TextDim,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            // Bottom control dock
            CommandControlDock(
                viewMode = viewMode,
                onToggleMode = onToggleMode,
                scale = scale,
                onZoomIn = { scale = (scale + 0.2f).coerceAtMost(2.4f) },
                onZoomOut = { scale = (scale - 0.2f).coerceAtLeast(0.65f) },
                onFit = {
                    scale = 1f
                    panX = 0f
                    panY = 0f
                },
                negSummary = negSummary ?: "NEG ${gates.count { it.passed }}/${gates.size}",
                onRunNegControls = onRunNegControls,
            )
        }
    }

    inspected?.let { node ->
        ModalBottomSheet(
            onDismissRequest = { inspected = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = BoardCommandPalette.Surface,
            contentColor = BoardCommandPalette.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(InstrumentSpacing.xl)
                                .clip(InstrumentShapes.extraSmall)
                                .background(node.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = node.id,
                                color = BoardCommandPalette.Bg,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Column {
                            Text(
                                text = node.title,
                                color = BoardCommandPalette.TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = node.seat,
                                color = node.accent,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    if (activeSpotId == node.id) {
                        Text(
                            text = "PAWN HERE",
                            color = BoardCommandPalette.PawnGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Text(
                    text = node.contract,
                    color = BoardCommandPalette.TextDim,
                    fontSize = 13.sp,
                )
                val existingOverride = runnerSnapshot.overrides[node.id]
                var editTitle by remember(node.id) { mutableStateOf(existingOverride?.title ?: node.title) }
                var editSeat by remember(node.id) { mutableStateOf(existingOverride?.seat ?: node.seat) }
                var editInstructions by remember(node.id) { mutableStateOf(existingOverride?.instructions ?: node.contract) }
                var isDone by remember(node.id) { mutableStateOf(existingOverride?.done ?: false) }

                Text(
                    text = "Run: ${runnerSnapshot.settledSteps}/${runnerSnapshot.totalSteps} · Head: ${runnerSnapshot.logHeadShort} · LOCAL_ONLY",
                    color = BoardCommandPalette.TextPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
                OutlinedTextField(
                    value = editTitle,
                    onValueChange = { editTitle = it },
                    label = { Text("Node title", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        val idx = OPTION_A_SEATS.indexOf(editSeat)
                        editSeat = OPTION_A_SEATS[(idx + 1) % OPTION_A_SEATS.size]
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = InstrumentSpacing.minTouchTarget),
                    shape = InstrumentShapes.small,
                    border = BorderStroke(InstrumentSize.hairline, node.accent),
                ) {
                    Text("Seat: $editSeat (tap to cycle)", color = node.accent, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                OutlinedTextField(
                    value = editInstructions,
                    onValueChange = { editInstructions = it },
                    label = { Text("Step instructions / plan", fontSize = 12.sp) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(InstrumentSpacing.xs))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                ) {
                    Button(
                        onClick = {
                            onSaveNodeEdit?.invoke(
                                node.id,
                                BoardNodeOverride(editTitle.trim().ifEmpty { node.title }, editSeat, editInstructions.trim(), isDone),
                            )
                            inspected = null
                        },
                        modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                        shape = InstrumentShapes.small,
                    ) {
                        Text("Save", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = {
                            onRunNode?.invoke(node.id, editSeat, editInstructions.trim())
                            inspected = null
                        },
                        modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BoardCommandPalette.SpotC,
                            contentColor = BoardCommandPalette.Bg,
                        ),
                        shape = InstrumentShapes.small,
                    ) {
                        Text("Run Node", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            isDone = !isDone
                            onMarkNodeDone?.invoke(node.id, isDone)
                        },
                        modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                        shape = InstrumentShapes.small,
                        border = BorderStroke(InstrumentSize.hairline, BoardCommandPalette.PassGreen),
                    ) {
                        Text(if (isDone) "Done" else "Mark Done", color = BoardCommandPalette.PassGreen, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            onMovePawn(node.id)
                            inspected = null
                        },
                        modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                        shape = InstrumentShapes.small,
                        border = BorderStroke(InstrumentSize.hairline, BoardCommandPalette.PawnGold),
                    ) {
                        Text("Move Pawn", color = BoardCommandPalette.PawnGold, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandHudBar(
    budgetRatio: Float,
    doubtRatio: Float,
    activeSpotId: String,
    gateLabel: String,
    gateColor: Color,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BoardCommandPalette.Surface)
            .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArcGauge(label = "C", ratio = budgetRatio, color = BoardCommandPalette.SpotC)
        ArcGauge(label = "D", ratio = doubtRatio, color = BoardCommandPalette.EdgeAmber)

        Surface(
            color = BoardCommandPalette.PawnGlow,
            shape = InstrumentShapes.small,
            border = BorderStroke(InstrumentSize.hairline, BoardCommandPalette.PawnGold),
            modifier = Modifier.semantics { contentDescription = "Active Pawn at spot $activeSpotId" },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(InstrumentSpacing.sm)
                        .clip(CircleShape)
                        .background(BoardCommandPalette.PawnGold),
                )
                Text(
                    text = "PAWN $activeSpotId",
                    color = BoardCommandPalette.PawnGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        Surface(
            color = BoardCommandPalette.SurfaceElevated,
            shape = InstrumentShapes.small,
            border = BorderStroke(InstrumentSize.hairline, gateColor),
            modifier = Modifier.semantics { contentDescription = "Gate status $gateLabel" },
        ) {
            Text(
                text = gateLabel,
                color = gateColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        OutlinedButton(
            onClick = onToggleFullscreen,
            modifier = Modifier
                .heightIn(min = InstrumentSpacing.minTouchTarget)
                .semantics { contentDescription = if (isFullscreen) "Exit fullscreen board" else "Expand board fullscreen" },
            shape = InstrumentShapes.small,
            border = BorderStroke(InstrumentSize.hairline, BoardCommandPalette.SpotA),
        ) {
            Text(
                text = if (isFullscreen) "EXIT" else "EXPAND",
                color = BoardCommandPalette.SpotA,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun ArcGauge(label: String, ratio: Float, color: Color) {
    Box(
        modifier = Modifier
            .size(InstrumentSize.control)
            .semantics { contentDescription = "$label gauge ${(ratio * 100).toInt()} percent" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(InstrumentSpacing.xxs)) {
            val stroke = Stroke(width = InstrumentSize.stroke.toPx() * 1.6f, cap = StrokeCap.Round)
            drawArc(
                color = BoardCommandPalette.Border,
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                style = stroke,
            )
            drawArc(
                color = color,
                startAngle = 135f,
                sweepAngle = 270f * ratio.coerceIn(0f, 1f),
                useCenter = false,
                style = stroke,
            )
        }
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun FiveSpotsBoardView(
    activeSpotId: String,
    onInspect: (SpotSpec) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = InstrumentSpacing.xs, vertical = InstrumentSpacing.md),
    ) {
        // Curved cubic-bezier edges overlay: cyan DAG (->), amber left self-loops (REFINE/FIX), coral right loopbacks (FETCH/REMOVE)
        Canvas(
            modifier = Modifier
                .matchParentSize(),
        ) {
            val count = CORE_SPOTS.size
            val rowStep = size.height / count.toFloat()
            val centerX = size.width / 2f
            val cardLeft = size.width * 0.08f
            val cardRight = size.width * 0.92f
            val strokeW = InstrumentSize.stroke.toPx()

            // Cyan DAG forward arrows between adjacent spots
            for (i in 0 until count - 1) {
                val y1 = rowStep * (i + 0.82f)
                val y2 = rowStep * (i + 1.18f)
                drawCubicEdgeWithArrow(
                    start = Offset(centerX, y1),
                    c1 = Offset(centerX, (y1 + y2) / 2f),
                    c2 = Offset(centerX, (y1 + y2) / 2f),
                    end = Offset(centerX, y2),
                    color = BoardCommandPalette.EdgeCyan,
                    strokeWidth = strokeW,
                )
            }

            // Amber left self-loops (REFINE / FIX) routed strictly outside cardLeft
            for (i in listOf(1, 2)) {
                val cy = rowStep * (i + 0.5f)
                drawCubicEdgeWithArrow(
                    start = Offset(cardLeft, cy - rowStep * 0.14f),
                    c1 = Offset(size.width * 0.01f, cy - rowStep * 0.26f),
                    c2 = Offset(size.width * 0.01f, cy + rowStep * 0.26f),
                    end = Offset(cardLeft, cy + rowStep * 0.14f),
                    color = BoardCommandPalette.EdgeAmber,
                    strokeWidth = strokeW,
                )
            }

            // Coral right loopbacks (FETCH / REMOVE) routed strictly outside cardRight
            drawCubicEdgeWithArrow(
                start = Offset(cardRight, rowStep * 3.5f),
                c1 = Offset(size.width * 0.99f, rowStep * 2.8f),
                c2 = Offset(size.width * 0.99f, rowStep * 2.2f),
                end = Offset(cardRight, rowStep * 1.5f),
                color = BoardCommandPalette.EdgeCoral,
                strokeWidth = strokeW,
            )
            drawCubicEdgeWithArrow(
                start = Offset(cardRight, rowStep * 4.5f),
                c1 = Offset(size.width * 0.98f, rowStep * 3.8f),
                c2 = Offset(size.width * 0.98f, rowStep * 3.2f),
                end = Offset(cardRight, rowStep * 2.5f),
                color = BoardCommandPalette.EdgeCoral,
                strokeWidth = strokeW,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = InstrumentSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
        ) {
            // Pill legend for edge colors
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EdgeLegendPill("->", BoardCommandPalette.EdgeCyan)
                Spacer(modifier = Modifier.width(InstrumentSpacing.xs))
                EdgeLegendPill("REFINE/FIX", BoardCommandPalette.EdgeAmber)
                Spacer(modifier = Modifier.width(InstrumentSpacing.xs))
                EdgeLegendPill("FETCH/REMOVE", BoardCommandPalette.EdgeCoral)
            }

            CORE_SPOTS.forEach { spot ->
                val isPawnHere = activeSpotId == spot.id
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = InstrumentSize.listItemMin)
                        .clickable(role = Role.Button) { onInspect(spot) }
                        .semantics {
                            contentDescription = "Spot ${spot.id} ${spot.title}, seat ${spot.seat}, facets ${spot.facetsDone} of ${spot.facetsTotal}${if (isPawnHere) ", pawn here" else ""}"
                        },
                    color = BoardCommandPalette.Surface,
                    shape = InstrumentShapes.small,
                    border = BorderStroke(
                        if (isPawnHere) InstrumentSize.stroke else InstrumentSize.hairline,
                        if (isPawnHere) BoardCommandPalette.PawnGold else BoardCommandPalette.Border,
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Colored vertical accent bar
                        Box(
                            modifier = Modifier
                                .width(InstrumentSpacing.xs)
                                .height(InstrumentSize.listItemMin)
                                .background(spot.accent),
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(InstrumentSpacing.xxl)
                                        .clip(InstrumentShapes.extraSmall)
                                        .background(spot.accent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = spot.id,
                                        color = BoardCommandPalette.Bg,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs)) {
                                    Text(
                                        text = spot.title,
                                        color = BoardCommandPalette.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        text = spot.seat,
                                        color = spot.accent,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    // Facet progress pips
                                    Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
                                        for (idx in 0 until spot.facetsTotal) {
                                            Box(
                                                modifier = Modifier
                                                    .size(InstrumentSpacing.sm)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (idx < spot.facetsDone) spot.accent else BoardCommandPalette.Border,
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                            if (isPawnHere) {
                                Surface(
                                    color = BoardCommandPalette.PawnGlow,
                                    shape = InstrumentShapes.extraSmall,
                                    border = BorderStroke(InstrumentSize.hairline, BoardCommandPalette.PawnGold),
                                ) {
                                    Text(
                                        text = "PAWN",
                                        color = BoardCommandPalette.PawnGold,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.padding(horizontal = InstrumentSpacing.xs, vertical = InstrumentSpacing.xxs),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EdgeLegendPill(label: String, color: Color) {
    Surface(
        color = BoardCommandPalette.SurfaceElevated,
        shape = InstrumentShapes.extraSmall,
        border = BorderStroke(InstrumentSize.hairline, color),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = InstrumentSpacing.xs, vertical = InstrumentSpacing.xxs),
        )
    }
}

@Composable
private fun Lattice72GridView(
    activeSpotId: String,
    selectedSeatIndex: Int,
    onSelectSeat: (Int) -> Unit,
    onInspectNode: (InspectedNode) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(InstrumentSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
    ) {
        // S1..S6 seat jump rail
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
        ) {
            OPTION_A_SEATS.forEachIndexed { idx, seat ->
                val active = idx == selectedSeatIndex
                val accent = SEAT_ACCENTS[idx]
                Surface(
                    modifier = Modifier
                        .heightIn(min = InstrumentSpacing.minTouchTarget)
                        .clickable(role = Role.Tab) { onSelectSeat(idx) }
                        .semantics { contentDescription = "Jump to seat $seat" },
                    color = if (active) accent else BoardCommandPalette.Surface,
                    shape = InstrumentShapes.small,
                    border = BorderStroke(InstrumentSize.hairline, accent),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "S${idx + 1}",
                            color = if (active) BoardCommandPalette.Bg else accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        // 6x12 (72-node) grid
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
        ) {
            OPTION_A_SEATS.forEachIndexed { rowIdx, seat ->
                val accent = SEAT_ACCENTS[rowIdx]
                val highlighted = rowIdx == selectedSeatIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "S${rowIdx + 1}",
                        color = accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.width(InstrumentSpacing.xl),
                    )
                    for (colIdx in 1..12) {
                        val nodeId = "S${rowIdx + 1}-$colIdx"
                        val isPawn = activeSpotId == nodeId
                        Surface(
                            modifier = Modifier
                                .size(InstrumentSpacing.minTouchTarget)
                                .clickable(role = Role.Button) {
                                    onInspectNode(
                                        InspectedNode(
                                            id = nodeId,
                                            title = "Node $nodeId",
                                            seat = seat,
                                            accent = accent,
                                            contract = "72-node lattice slot ($seat, lane $colIdx/12)",
                                            facetsDone = 0,
                                            facetsTotal = 0,
                                        ),
                                    )
                                }
                                .semantics { contentDescription = "Lattice node $nodeId in $seat" },
                            color = if (highlighted) BoardCommandPalette.SurfaceElevated else BoardCommandPalette.Surface,
                            shape = InstrumentShapes.extraSmall,
                            border = BorderStroke(
                                if (isPawn) InstrumentSize.stroke else InstrumentSize.hairline,
                                if (isPawn) BoardCommandPalette.PawnGold else accent,
                            ),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "$colIdx",
                                    color = if (isPawn) BoardCommandPalette.PawnGold else BoardCommandPalette.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommandControlDock(
    viewMode: BoardViewMode,
    onToggleMode: () -> Unit,
    scale: Float,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onFit: () -> Unit,
    negSummary: String,
    onRunNegControls: () -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(BoardCommandPalette.SurfaceElevated)
            .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
    ) {
        DockButton(
            label = if (viewMode == BoardViewMode.SPOTS_5) "6x12 (72)" else "5 SPOTS",
            accent = BoardCommandPalette.SpotB,
            onClick = onToggleMode,
        )
        DockButton(label = "FIT", accent = BoardCommandPalette.TextDim, onClick = onFit)
        DockButton(label = "-", accent = BoardCommandPalette.TextDim, onClick = onZoomOut)
        Text(
            text = "${(scale * 100).toInt()}%",
            color = BoardCommandPalette.TextPrimary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
        )
        DockButton(label = "+", accent = BoardCommandPalette.TextDim, onClick = onZoomIn)
        DockButton(
            label = negSummary,
            accent = BoardCommandPalette.PassGreen,
            onClick = onRunNegControls,
        )
    }
}

@Composable
private fun DockButton(
    label: String,
    accent: Color,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
        shape = InstrumentShapes.small,
        border = BorderStroke(InstrumentSize.hairline, accent),
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private fun DrawScope.drawDotGrid(color: Color) {
    val step = InstrumentSpacing.xl.toPx()
    val radius = InstrumentSize.hairline.toPx()
    var y = step / 2f
    while (y < size.height) {
        var x = step / 2f
        while (x < size.width) {
            drawCircle(color = color, radius = radius, center = Offset(x, y))
            x += step
        }
        y += step
    }
}

private fun DrawScope.drawCubicEdgeWithArrow(
    start: Offset,
    c1: Offset,
    c2: Offset,
    end: Offset,
    color: Color,
    strokeWidth: Float,
) {
    val path = Path().apply {
        moveTo(start.x, start.y)
        cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
    }
    drawPath(path = path, color = color, style = Stroke(width = strokeWidth, cap = StrokeCap.Round))

    val angle = atan2((end.y - c2.y).toDouble(), (end.x - c2.x).toDouble())
    val headLen = InstrumentSpacing.sm.toPx()
    val wing = 0.52
    val p1 = Offset(
        end.x - (headLen * cos(angle - wing)).toFloat(),
        end.y - (headLen * sin(angle - wing)).toFloat(),
    )
    val p2 = Offset(
        end.x - (headLen * cos(angle + wing)).toFloat(),
        end.y - (headLen * sin(angle + wing)).toFloat(),
    )
    val arrow = Path().apply {
        moveTo(end.x, end.y)
        lineTo(p1.x, p1.y)
        moveTo(end.x, end.y)
        lineTo(p2.x, p2.y)
    }
    drawPath(path = arrow, color = color, style = Stroke(width = strokeWidth, cap = StrokeCap.Round))
}
