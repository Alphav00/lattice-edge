package dev.lattice.edge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.lattice.edge.board.AuditTone
import dev.lattice.edge.board.ContractGateResult
import dev.lattice.edge.board.NativeBoardCanvasSpec
import dev.lattice.edge.board.TelemetryRingBuffer
import dev.lattice.edge.board.auditBadgeTone
import dev.lattice.edge.board.runProbeSafely
import dev.lattice.edge.ui.theme.InstrumentShapes
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing

/**
 * 100% native Jetpack Compose Board Canvas screen (zero WebViews, zero raw .dp literals).
 *
 * Enforces the 12.sp typography floor, 48.dp touch targets, bounded 1 MiB TelemetryRingBuffer
 * metrics display, TAMPER_EVIDENT_LOCAL_ONLY chain label, and non-teal pending thermal badge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NativeBoardCanvasScreen(
    gates: List<ContractGateResult>,
    ringBuffer: TelemetryRingBuffer,
    auditStatus: String = "FPS_OK_THERMAL_PENDING_ADB",
    modifier: Modifier = Modifier,
) {
    var activeView by remember { mutableStateOf("canvas") }
    var probeMessage by remember { mutableStateOf("Ready (1 MiB cap)") }
    val metrics = remember(ringBuffer.version) { ringBuffer.metrics() }
    val tone = auditBadgeTone(auditStatus)
    val badgeColor = when (tone) {
        AuditTone.TEAL -> BoardV025Palette.Teal
        AuditTone.AMBER -> BoardV025Palette.Amber
        AuditTone.RED -> BoardV025Palette.Red
        AuditTone.MUTED -> BoardV025Palette.Muted
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(BoardV025Palette.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(InstrumentSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
                Text(
                    text = "Native Board Canvas",
                    color = BoardV025Palette.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${NativeBoardCanvasSpec.HASH_CHAIN_LABEL} · ${NativeBoardCanvasSpec.SIGNATURE_STATUS}",
                    color = BoardV025Palette.TextDim,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        item {
            StatusBadgeRow(
                auditStatus = auditStatus,
                badgeColor = badgeColor,
                usedBytes = ringBuffer.usedBytes,
                maxBytes = ringBuffer.maxBytes,
                p99Ms = metrics.p99Ms,
                budgetMs = metrics.budgetMs,
            )
        }

        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
            ) {
                Button(
                    onClick = {
                        val outcome = runProbeSafely(activeView) { "probe_ok" }
                        activeView = outcome.view
                        probeMessage = if (outcome.ok) "Probe OK · view=$activeView" else "Restored $activeView: ${outcome.error}"
                    },
                    modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BoardV025Palette.Surface2,
                        contentColor = BoardV025Palette.TextPrimary,
                    ),
                    shape = InstrumentShapes.small,
                ) {
                    Text(text = "Run Probe", fontSize = 13.sp)
                }
                Text(
                    text = probeMessage,
                    color = BoardV025Palette.TextDim,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }

        items(gates, key = { it.id }) { gate ->
            val accent = if (gate.passed) BoardV025Palette.Emerald else BoardV025Palette.Red
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = InstrumentSpacing.minTouchTarget)
                    .border(InstrumentSize.hairline, BoardV025Palette.Border, InstrumentShapes.small),
                color = BoardV025Palette.Surface1,
                shape = InstrumentShapes.small,
                border = BorderStroke(InstrumentSize.hairline, BoardV025Palette.Border),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xxs)) {
                        Text(
                            text = gate.id,
                            color = BoardV025Palette.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = gate.detail,
                            color = BoardV025Palette.TextDim,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Text(
                        text = if (gate.passed) "PASS" else "HOLD",
                        color = accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBadgeRow(
    auditStatus: String,
    badgeColor: Color,
    usedBytes: Int,
    maxBytes: Int,
    p99Ms: Double,
    budgetMs: Double,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BoardV025Palette.Surface1,
        shape = InstrumentShapes.small,
        border = BorderStroke(InstrumentSize.hairline, badgeColor),
    ) {
        Column(
            modifier = Modifier.padding(InstrumentSpacing.md),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
        ) {
            Text(
                text = auditStatus,
                color = badgeColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = "ring=${usedBytes}/${maxBytes} B · p99=${"%.1f".format(p99Ms)}ms / ${"%.1f".format(budgetMs)}ms",
                color = BoardV025Palette.TextPrimary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
