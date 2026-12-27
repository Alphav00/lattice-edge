package dev.lattice.edge.ui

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import dev.lattice.edge.context.StructuredDispatchEnforcer
import dev.lattice.edge.egress.BoardEgressController
import dev.lattice.edge.egress.BoardEgressEntry
import dev.lattice.edge.egress.EgressSendResult
import dev.lattice.edge.egress.EgressStatus
import dev.lattice.edge.egress.LocalLoopbackTransport
import dev.lattice.edge.ui.theme.InstrumentShapes
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing

/**
 * Native Jetpack Compose Runner Board v0.2.5 egress screen (zero WebView bridge).
 *
 * Mirrors the verified v0.2.5 HTML dark tokens (`#0B0F17`..`#8394AA`), keeps a strict
 * `48.dp` touch target floor and `12.sp` font floor with OS font scaling unlocked,
 * handles edge-to-edge `WindowInsets` + IME padding, and validates every outbound payload
 * fail-closed via [StructuredDispatchEnforcer] before handing it to the transport seam.
 */
object BoardV025Palette {
    val Bg = Color(0xFF0B0F17)
    val Surface1 = Color(0xFF121824)
    val Surface2 = Color(0xFF1A2233)
    val Border = Color(0xFF28354D)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextDim = Color(0xFF94A3B8)
    val Muted = Color(0xFF8394AA)
    val Cyan = Color(0xFF38BDF8)
    val Teal = Color(0xFF2DD4BF)
    val Emerald = Color(0xFF34D399)
    val Amber = Color(0xFFF59E0B)
    val Red = Color(0xFFEF4444)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoardEgressScreen(
    controller: BoardEgressController = remember { BoardEgressController(LocalLoopbackTransport()) },
    modifier: Modifier = Modifier,
) {
    val seats = StructuredDispatchEnforcer.CANONICAL_SEATS
    var selectedSeat by rememberSaveable { mutableStateOf("S1_BUILDER") }
    var messageText by rememberSaveable { mutableStateOf("") }
    var boldMoveText by rememberSaveable { mutableStateOf("") }
    var agentRoleOverride by rememberSaveable { mutableStateOf("HUMAN_AUTHORITY") }
    var verdictOverride by rememberSaveable { mutableStateOf("HOLD") }
    var auditorOverride by rememberSaveable { mutableStateOf<String?>(null) }
    var commitShaOverride by rememberSaveable { mutableStateOf("b9010a28208513ec085891c946ed3d7af31f77d4") }
    var parentTraceOverride by rememberSaveable { mutableStateOf("22229491322b55bc61b04a28219fbdfb8950ff89376e5a9b37ab4600359660af") }
    var receiptIdOverride by rememberSaveable { mutableStateOf<String?>(null) }
    var activePresetLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var validationErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var lastTransportNotice by remember { mutableStateOf<String?>(null) }
    var expandedEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    val feedItems = remember {
        mutableStateListOf<BoardEgressEntry>().apply { addAll(controller.feed()) }
    }

    val kpiPills = remember {
        listOf("17 MERGED", "2,184 TESTS", "425/0 ZP", "\$0.00/MO")
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .background(BoardV025Palette.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        color = BoardV025Palette.Bg,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
                        Text(
                            text = "Runner Board Egress",
                            color = BoardV025Palette.TextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.semantics { heading() },
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Contract v2.2",
                                color = BoardV025Palette.Muted,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                            Box(
                                modifier = Modifier
                                    .background(BoardV025Palette.Amber.copy(alpha = 0.14f), InstrumentShapes.small)
                                    .border(InstrumentSize.hairline, BoardV025Palette.Amber, InstrumentShapes.small)
                                    .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs),
                            ) {
                                Text(
                                    text = "LOCAL_LOOPBACK (OFFLINE DEMO)",
                                    color = BoardV025Palette.Amber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                    ) {
                        kpiPills.forEach { kpi ->
                            Box(
                                modifier = Modifier
                                    .sizeIn(minHeight = InstrumentSpacing.minTouchTarget)
                                    .background(BoardV025Palette.Surface1, InstrumentShapes.medium)
                                    .border(InstrumentSize.hairline, BoardV025Palette.Border, InstrumentShapes.medium)
                                    .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.xs),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = kpi,
                                    color = BoardV025Palette.Teal,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                ) {
                    val presetDefs = listOf(
                        Triple("Demo: Self-Cert FAIL", BoardV025Palette.Red) {
                            selectedSeat = "S1_BUILDER"
                            agentRoleOverride = "S1_BUILDER"
                            verdictOverride = "PASS"
                            auditorOverride = "S1_BUILDER"
                            commitShaOverride = "b9010a28208513ec085891c946ed3d7af31f77d4"
                            parentTraceOverride = "22229491322b55bc61b04a28219fbdfb8950ff89376e5a9b37ab4600359660af"
                            receiptIdOverride = "rcpt-demo-self-cert"
                            messageText = "Demo self-certification attempt (S1_BUILDER auditing own PASS)."
                            activePresetLabel = "Demo: Self-Cert FAIL"
                            validationErrors = emptyList()
                            lastTransportNotice = "Preset armed: tap Validate & Send to trigger SELF_CERT fail-closed block."
                        },
                        Triple("Demo: 8-Hex SHA FAIL", BoardV025Palette.Amber) {
                            selectedSeat = "S1_BUILDER"
                            agentRoleOverride = "HUMAN_AUTHORITY"
                            verdictOverride = "HOLD"
                            auditorOverride = null
                            commitShaOverride = "b9010a28"
                            parentTraceOverride = "22229491322b55bc61b04a28219fbdfb8950ff89376e5a9b37ab4600359660af"
                            receiptIdOverride = null
                            messageText = "Demo truncated 8-hex commit_sha (b9010a28) validation test."
                            activePresetLabel = "Demo: 8-Hex SHA FAIL"
                            validationErrors = emptyList()
                            lastTransportNotice = "Preset armed: tap Validate & Send to trigger commit_sha 40-hex block."
                        },
                        Triple("Demo: Valid S4 PASS", BoardV025Palette.Emerald) {
                            selectedSeat = "S4_AUDITOR"
                            agentRoleOverride = "S1_BUILDER"
                            verdictOverride = "PASS"
                            auditorOverride = "S4_AUDITOR"
                            commitShaOverride = "b9010a28208513ec085891c946ed3d7af31f77d4"
                            parentTraceOverride = "22229491322b55bc61b04a28219fbdfb8950ff89376e5a9b37ab4600359660af"
                            receiptIdOverride = "rcpt-demo-s4-b9010a28"
                            messageText = "Independent S4_AUDITOR PASS verified against /traces/0005.json on b9010a28."
                            activePresetLabel = "Demo: Valid S4 PASS"
                            validationErrors = emptyList()
                            lastTransportNotice = "Preset armed: tap Validate & Send to land verified S4 PASS receipt."
                        },
                    )
                    presetDefs.forEach { (label, accent, onTap) ->
                        val active = activePresetLabel == label
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = InstrumentSpacing.minTouchTarget, minHeight = InstrumentSpacing.minTouchTarget)
                                .background(
                                    if (active) accent.copy(alpha = 0.22f) else accent.copy(alpha = 0.10f),
                                    InstrumentShapes.medium,
                                )
                                .border(
                                    BorderStroke(InstrumentSize.hairline, accent),
                                    InstrumentShapes.medium,
                                )
                                .clickable(role = Role.Button, onClick = onTap)
                                .semantics { contentDescription = "$label preset chip" }
                                .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.xs),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BoardV025Palette.Surface1, InstrumentShapes.large)
                        .border(InstrumentSize.hairline, BoardV025Palette.Border, InstrumentShapes.large)
                        .padding(InstrumentSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
                ) {
                    Text(
                        text = "Outbound Dispatch",
                        color = BoardV025Palette.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.semantics { heading() },
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                    ) {
                        seats.forEach { seat ->
                            val selected = seat == selectedSeat
                            Box(
                                modifier = Modifier
                                    .sizeIn(minWidth = InstrumentSpacing.minTouchTarget, minHeight = InstrumentSpacing.minTouchTarget)
                                    .background(
                                        if (selected) BoardV025Palette.Cyan.copy(alpha = 0.16f) else BoardV025Palette.Surface2,
                                        InstrumentShapes.medium,
                                    )
                                    .border(
                                        BorderStroke(
                                            InstrumentSize.hairline,
                                            if (selected) BoardV025Palette.Cyan else BoardV025Palette.Muted,
                                        ),
                                        InstrumentShapes.medium,
                                    )
                                    .clickable(role = Role.RadioButton) {
                                        selectedSeat = seat
                                        validationErrors = emptyList()
                                    }
                                    .semantics {
                                        contentDescription = "Target seat $seat, ${if (selected) "selected" else "not selected"}"
                                    }
                                    .padding(horizontal = InstrumentSpacing.md),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = seat,
                                    color = if (selected) BoardV025Palette.Cyan else BoardV025Palette.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = messageText,
                        onValueChange = {
                            messageText = it
                            validationErrors = emptyList()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = InstrumentSize.listItemMin)
                            .semantics { contentDescription = "Outbound message payload input" },
                        label = {
                            Text("Message / payload", color = BoardV025Palette.TextDim, fontSize = 12.sp)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = BoardV025Palette.TextPrimary,
                            unfocusedTextColor = BoardV025Palette.TextPrimary,
                            focusedBorderColor = BoardV025Palette.Cyan,
                            unfocusedBorderColor = BoardV025Palette.Muted,
                            focusedContainerColor = BoardV025Palette.Surface2,
                            unfocusedContainerColor = BoardV025Palette.Surface2,
                        ),
                    )

                    OutlinedTextField(
                        value = boldMoveText,
                        onValueChange = {
                            boldMoveText = it
                            validationErrors = emptyList()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Optional bold_move field, 1 to 1024 characters" },
                        label = {
                            Text("bold_move (optional, 1–1024 chars)", color = BoardV025Palette.TextDim, fontSize = 12.sp)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = BoardV025Palette.TextPrimary,
                            unfocusedTextColor = BoardV025Palette.TextPrimary,
                            focusedBorderColor = BoardV025Palette.Teal,
                            unfocusedBorderColor = BoardV025Palette.Muted,
                            focusedContainerColor = BoardV025Palette.Surface2,
                            unfocusedContainerColor = BoardV025Palette.Surface2,
                        ),
                    )

                    if (validationErrors.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(BoardV025Palette.Red.copy(alpha = 0.14f), InstrumentShapes.small)
                                .border(InstrumentSize.hairline, BoardV025Palette.Red, InstrumentShapes.small)
                                .padding(InstrumentSpacing.md)
                                .semantics {
                                    contentDescription = "Validation failed closed: ${validationErrors.joinToString("; ")}"
                                },
                            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                        ) {
                            Text(
                                text = "FAIL_CLOSED: pre-send validation rejected payload",
                                color = BoardV025Palette.Red,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            validationErrors.forEach { reason ->
                                Text(
                                    text = reason,
                                    color = BoardV025Palette.TextPrimary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }

                    lastTransportNotice?.let { notice ->
                        Text(
                            text = notice,
                            color = BoardV025Palette.TextDim,
                            fontSize = 12.sp,
                        )
                    }

                    Button(
                        onClick = {
                            when (
                                val result = controller.send(
                                    targetSeat = selectedSeat,
                                    message = messageText,
                                    boldMove = boldMoveText.ifEmpty { null },
                                    agentRole = agentRoleOverride,
                                    verdict = verdictOverride,
                                    commitSha = commitShaOverride,
                                    parentTraceSha256 = parentTraceOverride,
                                    auditorId = auditorOverride,
                                    receiptId = receiptIdOverride,
                                )
                            ) {
                                is EgressSendResult.Accepted -> {
                                    validationErrors = emptyList()
                                    lastTransportNotice = "Sent to $selectedSeat · ${result.entry.receiptId ?: result.entry.id} (${result.entry.status.name})"
                                    messageText = ""
                                    boldMoveText = ""
                                    agentRoleOverride = "HUMAN_AUTHORITY"
                                    verdictOverride = "HOLD"
                                    auditorOverride = null
                                    commitShaOverride = "b9010a28208513ec085891c946ed3d7af31f77d4"
                                    parentTraceOverride = "22229491322b55bc61b04a28219fbdfb8950ff89376e5a9b37ab4600359660af"
                                    receiptIdOverride = null
                                    activePresetLabel = null
                                }
                                is EgressSendResult.RejectedValidation -> {
                                    validationErrors = result.reasons
                                    lastTransportNotice = null
                                }
                                is EgressSendResult.TransportError -> {
                                    validationErrors = emptyList()
                                    lastTransportNotice = result.message
                                }
                            }
                            feedItems.clear()
                            feedItems.addAll(controller.feed())
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = InstrumentSpacing.minTouchTarget)
                            .semantics { contentDescription = "Validate and send dispatch to $selectedSeat" },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BoardV025Palette.Cyan,
                            contentColor = BoardV025Palette.Bg,
                        ),
                        shape = InstrumentShapes.medium,
                    ) {
                        Text(
                            text = "Validate & Send",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            item {
                Text(
                    text = "Inbound Feed (${feedItems.size})",
                    color = BoardV025Palette.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.semantics { heading() },
                )
            }

            if (feedItems.isEmpty()) {
                item {
                    Text(
                        text = "No receipts yet. Send a validated message above to test the loopback round-trip.",
                        color = BoardV025Palette.Muted,
                        fontSize = 13.sp,
                    )
                }
            } else {
                items(feedItems, key = { it.id }) { entry ->
                    val expanded = expandedEntryId == entry.id
                    val statusColor = when (entry.status) {
                        EgressStatus.PASS -> BoardV025Palette.Emerald
                        EgressStatus.SENT, EgressStatus.PROPOSED -> BoardV025Palette.Cyan
                        EgressStatus.NOT_VERIFIED, EgressStatus.QUEUED -> BoardV025Palette.Amber
                        EgressStatus.FAILED -> BoardV025Palette.Red
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = InstrumentSpacing.minTouchTarget)
                            .background(BoardV025Palette.Surface1, InstrumentShapes.medium)
                            .border(InstrumentSize.hairline, BoardV025Palette.Border, InstrumentShapes.medium)
                            .clickable(role = Role.Button) {
                                expandedEntryId = if (expanded) null else entry.id
                            }
                            .semantics {
                                contentDescription = "Receipt for ${entry.targetSeat}, status ${entry.status.name}, tap to ${if (expanded) "collapse" else "expand"} payload"
                            }
                            .padding(InstrumentSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = entry.targetSeat,
                                color = BoardV025Palette.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                text = entry.status.name,
                                color = statusColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Text(
                            text = entry.message,
                            color = BoardV025Palette.TextDim,
                            fontSize = 13.sp,
                            maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = entry.timestampUtc,
                            color = BoardV025Palette.Muted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        if (expanded) {
                            entry.detail?.let {
                                Text(text = it, color = BoardV025Palette.TextDim, fontSize = 12.sp)
                            }
                            Text(
                                text = entry.payloadJson,
                                color = BoardV025Palette.TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(BoardV025Palette.Surface2, InstrumentShapes.small)
                                    .padding(InstrumentSpacing.sm),
                            )
                        }
                    }
                }
            }
        }
    }
}
