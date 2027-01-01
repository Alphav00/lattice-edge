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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import dev.lattice.edge.egress.LoopbackConnectionState
import dev.lattice.edge.egress.TelemetryBindingState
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
    useLiveHttps: Boolean = false,
    liveEndpointUrl: String = "",
    onToggleLiveHttps: ((Boolean) -> Unit)? = null,
    onLiveEndpointUrlChange: ((String) -> Unit)? = null,
) {
    val seats = StructuredDispatchEnforcer.CANONICAL_SEATS
    var selectedSeat by rememberSaveable { mutableStateOf("S1_BUILDER") }
    var messageText by rememberSaveable { mutableStateOf("") }
    var boldMoveText by rememberSaveable { mutableStateOf("") }
    var validationErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var lastTransportNotice by remember { mutableStateOf<String?>(null) }
    var lastTransportError by remember { mutableStateOf<String?>(null) }
    var expandedEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    val feedItems = remember {
        mutableStateListOf<BoardEgressEntry>().apply { addAll(controller.feed()) }
    }
    val loopback = controller.transport as? LocalLoopbackTransport
    var telemetry by remember { mutableStateOf(controller.transport.telemetrySnapshot()) }

    fun syncTelemetrySnapshot() {
        telemetry = controller.transport.telemetrySnapshot()
    }

    LaunchedEffect(controller) {
        validationErrors = emptyList()
        lastTransportNotice = null
        lastTransportError = null
        expandedEntryId = null
        syncTelemetrySnapshot()
        feedItems.clear()
        feedItems.addAll(controller.feed())
    }

    val bindingColor = when (telemetry.bindingState) {
        TelemetryBindingState.LIVE -> BoardV025Palette.Emerald
        TelemetryBindingState.LOOPBACK -> BoardV025Palette.Amber
        TelemetryBindingState.DISCONNECTED -> BoardV025Palette.TextDim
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
                Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
                    Text(
                        text = "Runner Board Egress",
                        color = BoardV025Palette.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Contract v2.2 · ${controller.transport.label}",
                        color = BoardV025Palette.Muted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BoardV025Palette.Surface1, InstrumentShapes.large)
                        .border(InstrumentSize.hairline, BoardV025Palette.Border, InstrumentShapes.large)
                        .padding(InstrumentSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                ) {
                    if (onToggleLiveHttps != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                        ) {
                            val loopbackSelected = !useLiveHttps
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minHeight = InstrumentSpacing.minTouchTarget)
                                    .background(
                                        if (loopbackSelected) BoardV025Palette.Amber.copy(alpha = 0.16f) else BoardV025Palette.Surface2,
                                        InstrumentShapes.small,
                                    )
                                    .border(
                                        BorderStroke(
                                            InstrumentSize.hairline,
                                            if (loopbackSelected) BoardV025Palette.Amber else BoardV025Palette.Muted,
                                        ),
                                        InstrumentShapes.small,
                                    )
                                    .clickable(role = Role.RadioButton) { onToggleLiveHttps(false) }
                                    .semantics {
                                        contentDescription = "Transport mode Local Loopback, ${if (loopbackSelected) "selected" else "not selected"}"
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Local Loopback",
                                    color = if (loopbackSelected) BoardV025Palette.Amber else BoardV025Palette.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minHeight = InstrumentSpacing.minTouchTarget)
                                    .background(
                                        if (useLiveHttps) BoardV025Palette.Emerald.copy(alpha = 0.16f) else BoardV025Palette.Surface2,
                                        InstrumentShapes.small,
                                    )
                                    .border(
                                        BorderStroke(
                                            InstrumentSize.hairline,
                                            if (useLiveHttps) BoardV025Palette.Emerald else BoardV025Palette.Muted,
                                        ),
                                        InstrumentShapes.small,
                                    )
                                    .clickable(role = Role.RadioButton) { onToggleLiveHttps(true) }
                                    .semantics {
                                        contentDescription = "Transport mode Live HTTPS, ${if (useLiveHttps) "selected" else "not selected"}"
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Live HTTPS",
                                    color = if (useLiveHttps) BoardV025Palette.Emerald else BoardV025Palette.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        if (useLiveHttps && onLiveEndpointUrlChange != null) {
                            OutlinedTextField(
                                value = liveEndpointUrl,
                                onValueChange = onLiveEndpointUrlChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = "Live HTTPS agency endpoint URL" },
                                singleLine = true,
                                label = {
                                    Text("Agency HTTPS endpoint URL", color = BoardV025Palette.TextDim, fontSize = 12.sp)
                                },
                                placeholder = {
                                    Text("https://agency.example", color = BoardV025Palette.Muted, fontSize = 12.sp)
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = BoardV025Palette.TextPrimary,
                                    unfocusedTextColor = BoardV025Palette.TextPrimary,
                                    focusedBorderColor = BoardV025Palette.Emerald,
                                    unfocusedBorderColor = BoardV025Palette.Muted,
                                    focusedContainerColor = BoardV025Palette.Surface2,
                                    unfocusedContainerColor = BoardV025Palette.Surface2,
                                ),
                            )
                        }
                    }
                    Text(
                        text = "Binding: ${telemetry.bindingState.name} · ${telemetry.connectionState.name} | seq=${telemetry.lastSeq} | frames=${telemetry.frameCount} | keyframes=${telemetry.keyframeCount} | history=${telemetry.stateHistory.size}",
                        color = bindingColor,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    )
                    if (loopback != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (telemetry.connectionState == LoopbackConnectionState.CONNECTED) {
                                        loopback.reconnect()
                                    } else {
                                        loopback.connect()
                                    }
                                    syncTelemetrySnapshot()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minHeight = InstrumentSpacing.minTouchTarget),
                                shape = InstrumentShapes.small,
                            ) {
                                Text(
                                    text = if (telemetry.connectionState == LoopbackConnectionState.CONNECTED) "Reconnect" else "Connect",
                                    fontSize = 12.sp,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    loopback.disconnect()
                                    syncTelemetrySnapshot()
                                },
                                enabled = telemetry.connectionState != LoopbackConnectionState.DISCONNECTED,
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minHeight = InstrumentSpacing.minTouchTarget),
                                shape = InstrumentShapes.small,
                            ) {
                                Text(text = "Disconnect", fontSize = 12.sp)
                            }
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

                    lastTransportError?.let { err ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(BoardV025Palette.Red.copy(alpha = 0.14f), InstrumentShapes.small)
                                .border(InstrumentSize.hairline, BoardV025Palette.Red, InstrumentShapes.small)
                                .padding(InstrumentSpacing.md)
                                .semantics {
                                    contentDescription = "Transport failed closed: $err"
                                },
                            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                        ) {
                            Text(
                                text = "FAIL_CLOSED: transport rejected or failed",
                                color = BoardV025Palette.Red,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = err,
                                color = BoardV025Palette.TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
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
                                )
                            ) {
                                is EgressSendResult.Accepted -> {
                                    validationErrors = emptyList()
                                    lastTransportError = null
                                    lastTransportNotice = "Sent to $selectedSeat · ${result.entry.receiptId ?: result.entry.id}"
                                    messageText = ""
                                    boldMoveText = ""
                                }
                                is EgressSendResult.RejectedValidation -> {
                                    validationErrors = result.reasons
                                    lastTransportError = null
                                    lastTransportNotice = null
                                }
                                is EgressSendResult.TransportError -> {
                                    validationErrors = emptyList()
                                    lastTransportError = result.message
                                    lastTransportNotice = null
                                }
                            }
                            syncTelemetrySnapshot()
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
