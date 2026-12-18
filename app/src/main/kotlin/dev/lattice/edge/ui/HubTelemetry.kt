package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.coldOccultChrome
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.rememberPowerSaveMode
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.HellscapeTileShape
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.aeroChrome
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.hellscapeChrome
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isHellscape
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/*
 * The Hub's Telemetry panel, after the "Telemetry Signals" panel of the Dark Aero hub mock-up: a scope whose
 * trace runs while the screen is open, two metric wells and three channel buttons (Route, Voice, Memory).
 * The trace is a carrier, not a measurement: its speed and height follow the chosen channel and whether a
 * reply is streaming right now. Every number in the wells comes from the debug log, the Memory Store or
 * Settings; the mock-up's sample figures (42 ms, 142 entries, fps) are not reproduced.
 */

/** What the debug log says about the latest chat turn and the latest remote voice chunk. Nulls: not seen. */
data class HubTelemetry(
    /** Time to the first token of the latest turn, from the turn's start (its `route` event), fall-backs included. */
    val firstTokenMs: Long? = null,
    /** Time to the end of the latest turn, from the same start. */
    val replyMs: Long? = null,
    /** True while Chat is streaming a reply (ChatRepository.streaming, cleared on done, error and Stop alike). */
    val streaming: Boolean = false,
    /** Messages the context fitting (#143) left out or cut for the engine that answered the latest turn. */
    val trimmed: Int? = null,
    /** First-audio latency of the latest remote voice chunk, and when it was logged. */
    val firstAudioMs: Long? = null,
    val firstAudioAt: Long? = null,
    /** True when the latest remote voice event was a fall-back to the on-device voice. */
    val voiceFellBack: Boolean = false,
    /** The latest turn's stats (#144) from its `turn_stats` event, for the engine that answered. */
    val stats: TurnStats? = null,
)

/**
 * Reads [HubTelemetry] from the shared debug log. The turn window is the one [hubOutcome] uses (from the
 * decision until the next turn's `route`, own engines only), so a keyboard refine never counts as chat.
 * Times are worked out from the events' timestamps, not their `durationMs`: TurnRecorder restarts that clock
 * at each fall-back, so it would leave out the time spent on the engine that failed.
 */
internal fun hubTelemetry(decision: RouteDecision?, events: List<DebugEvent>, streaming: Boolean): HubTelemetry {
    val voice = events.filter { it.kind == "tts_first_audio" || it.kind == "tts_fallback" }.maxByOrNull { it.atMillis }
    val firstAudio = events.filter { it.kind == "tts_first_audio" }.maxByOrNull { it.atMillis }
    val voicePart = HubTelemetry(
        streaming = streaming,
        firstAudioMs = firstAudio?.durationMs,
        firstAudioAt = firstAudio?.atMillis,
        voiceFellBack = voice?.kind == "tts_fallback",
    )
    if (decision == null) return voicePart
    val after = events.filter { it.atMillis >= decision.atMillis }.sortedBy { it.atMillis }
    val end = after.filter { it.kind == "route" }.getOrNull(1)?.atMillis ?: Long.MAX_VALUE
    val names = decision.order.map { it.name }.toSet()
    val turn = after.filter { it.atMillis < end && (it.engine == null || it.engine in names) }
    val start = turn.firstOrNull { it.kind == "route" }?.atMillis ?: decision.atMillis
    // Only what the answering engine saw: a trim before a fall-back belonged to the engine that failed.
    val lastFallback = turn.indexOfLast { it.kind == "fallback" }
    return voicePart.copy(
        firstTokenMs = turn.lastOrNull { it.kind == "first_token" }?.let { it.atMillis - start },
        replyMs = turn.lastOrNull { it.kind == "done" }?.let { it.atMillis - start },
        trimmed = turn.drop(lastFallback + 1).lastOrNull { it.kind == "trimmed" }?.detail?.substringBefore(' ')?.toIntOrNull(),
        stats = turn.drop(lastFallback + 1).lastOrNull { it.kind == TurnStats.KIND }?.let { TurnStats.decode(it.detail) },
    )
}

/** The three channels of the mock-up's toggle row, each with its carrier speed (cycles across the scope). */
enum class TelemetryChannel(val label: String, val rate: Float) {
    ROUTE("Route", 10.5f),
    VOICE("Voice", 6.4f),
    MEMORY("Memory", 4.2f),
}

/** One metric well: key, value and the caption under it. */
data class TelemetryMetric(val key: String, val value: String, val sub: String)

/**
 * What a channel shows: the status heading (and how it is spoken), the route shape and state mark before it,
 * two wells and the band line.
 */
data class TelemetryReadout(
    val heading: String,
    val spokenHeading: String,
    val route: SignalRoute?,
    val signal: SignalKind?,
    val first: TelemetryMetric,
    val second: TelemetryMetric,
    val band: String,
    /** An extra numbers line above the band, or null: the Route channel's prompt size and rate (#144). */
    val detail: String? = null,
)

internal fun hubMillis(ms: Long?): String = when {
    ms == null -> "—"
    ms < 1_000 -> "$ms ms"
    else -> String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
}

/** The readout for [channel] from what the Hub knows. Pure, for tests. */
internal fun telemetryReadout(channel: TelemetryChannel, ui: HubUi, timeOf: (Long) -> String = { "" }): TelemetryReadout {
    val t = ui.telemetry
    return when (channel) {
        TelemetryChannel.ROUTE -> {
            val engine = hubAnsweringEngine(ui.decision, ui.fellBack)
            val route = if (ui.decision == null) SignalRoute.IDLE else routeOf(engine)
            val routeTag = when (route) {
                SignalRoute.LOCAL -> "LOCAL"
                SignalRoute.REMOTE -> "REMOTE"
                SignalRoute.IDLE -> "IDLE"
            }
            TelemetryReadout(
                // UI-38: before any reply the heading says so in words; the IDLE badge beside it gives the state once.
                heading = if (route == SignalRoute.IDLE) "NO REPLY YET" else "ROUTE_$routeTag // ${engine?.short ?: "none"}",
                spokenHeading = "Route channel: " + when (route) {
                    SignalRoute.IDLE -> "no reply yet"
                    SignalRoute.LOCAL -> "on-device, ${engine?.short}"
                    SignalRoute.REMOTE -> "cloud, ${engine?.short}"
                },
                route = route,
                signal = when {
                    ui.decision == null -> null
                    ui.failed -> SignalKind.FAULT
                    ui.fellBack -> SignalKind.CAUTION
                    else -> null
                },
                first = TelemetryMetric("FIRST TOKEN", hubMillis(t.firstTokenMs), engine?.let { engineWord(it) } ?: ""),
                second = TelemetryMetric(
                    "REPLY TIME",
                    // While streaming the header badge already says LIVE; the time comes when the reply ends (MM2-23).
                    if (t.streaming) hubMillis(null) else hubMillis(t.replyMs),
                    when {
                        t.trimmed != null -> "${hubNumber(t.trimmed)} OLDER TURNS LEFT OUT"
                        t.replyMs != null -> "WHOLE CHAT SENT"
                        else -> ""
                    },
                ),
                // The route word is the header chip's job; the band says only what happened (MM2-20).
                band = when {
                    ui.decision == null -> "WAITING"
                    t.streaming -> "STREAMING"
                    ui.failed -> "FAILED"
                    ui.fellBack -> "FELL BACK"
                    else -> "DIRECT"
                },
                detail = if (t.streaming) null else t.stats?.hubLine()?.uppercase(Locale.ROOT),
            )
        }
        TelemetryChannel.VOICE -> {
            val remote = ui.ttsProvider.remote && !ui.privateMode
            TelemetryReadout(
                heading = "VOICE_BACKEND // ${if (remote) "chatterbox" else "on-device"}",
                spokenHeading = "Voice channel: " + if (remote) "Chatterbox, cloud" else "on-device voice",
                route = if (remote) SignalRoute.REMOTE else SignalRoute.LOCAL,
                signal = if (remote && t.voiceFellBack) SignalKind.CAUTION else null,
                first = TelemetryMetric(
                    "FIRST AUDIO",
                    if (remote) hubMillis(t.firstAudioMs) else "—",
                    when {
                        !remote -> "SYSTEM VOICE, NOT TIMED"
                        t.firstAudioAt != null -> "CHATTERBOX AT ${timeOf(t.firstAudioAt)}".trim()
                        else -> "CHATTERBOX, NOT HEARD YET"
                    },
                ),
                second = TelemetryMetric(
                    "VOICE MODE",
                    if (remote) "CLOUD" else "ON-DEVICE",
                    (if (remote) ui.ttsProvider.label else ui.ttsEngine ?: ui.ttsProvider.label).uppercase(Locale.ROOT),
                ),
                band = when {
                    ui.privateMode && ui.ttsProvider.remote -> "PRIVATE MODE · ON-DEVICE VOICE"
                    remote && t.voiceFellBack -> "LAST CHUNK FELL BACK TO SYSTEM VOICE"
                    remote -> "AUDIO PIPE · CLOUD"
                    else -> "AUDIO PIPE · ON-DEVICE"
                },
            )
        }
        TelemetryChannel.MEMORY -> TelemetryReadout(
            heading = "MEMORY_STORE // ${if (ui.privateMode) "private" else "open"}",
            spokenHeading = "Memory channel: " + if (ui.privateMode) "private" else "open",
            // A count carries no shape.
            route = null,
            signal = null,
            first = TelemetryMetric("STORED ENTRIES", ui.memories?.let { hubNumber(it) } ?: "—", "ON THIS PHONE"),
            second = TelemetryMetric(
                "IN CHAT",
                if (ui.memoryInChat) "ON" else "OFF",
                if (ui.privateMode) "PRIVATE MODE" else "LOCAL-ONLY ENTRIES STAY ON PHONE",
            ),
            band = when {
                ui.privateMode -> "STORE · ISOLATED"
                !ui.memoryInChat -> "STORE · NOT IN CHAT"
                ui.routeMode == RouteMode.LOCAL -> "STORE · ON-DEVICE ONLY"
                !ui.online -> "STORE · OFFLINE"
                else -> "STORE · CLOUD BY APP RULE"
            },
        )
    }
}

/** One line even in the narrow Hub: "LITERT-LM · LOCAL" (the old ", ON-DEVICE" wrapped, coordinator 06:16Z). */
private fun engineWord(e: EngineId): String = when (e) {
    EngineId.OWUI -> "OPEN WEBUI"
    else -> "${e.short.uppercase(Locale.ROOT)} · LOCAL"
}

/** The Telemetry panel's body (the panel frame and title come from the caller). */
@Composable
fun TelemetryBody(ui: HubUi, timeOf: (Long) -> String = { "" }) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalInstrumentColors.current
    var channel by rememberSaveable { mutableStateOf(TelemetryChannel.ROUTE) }
    val r = telemetryReadout(channel, ui, timeOf)
    val reduced = rememberReducedMotion()
    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        Row(
            Modifier.clearAndSetSemantics {
                contentDescription = r.spokenHeading + when (r.signal) {
                    SignalKind.FAULT -> ", failed"
                    SignalKind.CAUTION -> ", fell back"
                    else -> ""
                } + if (ui.telemetry.streaming) ", streaming" else ""
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (r.route != null || r.signal != null) {
                Led(signal = r.signal, route = r.route, busy = ui.telemetry.streaming, size = 9.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                r.heading,
                style = CodeStyle.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp),
                color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (ui.telemetry.streaming) "LIVE" else "IDLE",
                style = CodeStyle.copy(fontSize = 11.sp), color = cs.onSurfaceVariant,
            )
        }
        // AUD-004 / UI-41: under an IDLE badge the trace is a flat line; it only moves while a reply streams.
        TelemetryScope(
            rate = channel.rate + if (ui.telemetry.streaming) 4f else 0f,
            amplitude = if (ui.telemetry.streaming) 0.42f else 0f,
            animate = !reduced && ui.telemetry.streaming,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.lg)) {
            // The first well takes the route's hue (on-device, cloud, or none); the second keeps the neutral metal edge.
            val firstInk = when (r.route) {
                SignalRoute.LOCAL -> ext.signalLocal
                SignalRoute.REMOTE -> ext.signalRemote
                else -> null
            }
            MetricWell(r.first, edge = firstInk ?: neutralEdge(), ink = firstInk ?: cs.onSurface, modifier = Modifier.weight(1f))
            MetricWell(r.second, edge = neutralEdge(), ink = cs.onSurface, modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            TelemetryChannel.entries.forEach { c ->
                ChannelButton(c, selected = c == channel, onClick = { channel = c }, modifier = Modifier.weight(1f))
            }
        }
        r.detail?.let {
            Text(
                "STATS  $it",
                style = CodeStyle.copy(fontSize = 11.sp, letterSpacing = 0.6.sp), color = cs.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            "SIGNAL  ${r.band}",
            style = CodeStyle.copy(fontSize = 11.sp, letterSpacing = 0.6.sp), color = cs.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun neutralEdge(): Color = when {
    isColdOccult() -> ColdOccultPalette.outline
    isAero() -> AeroPalette.borderPanel
    isHellscape() -> HellscapePalette.borderPanel
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun MetricWell(m: TelemetryMetric, edge: Color, ink: Color, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val spokenValue = if (m.value == "—") "none yet" else m.value
    Column(
        modifier
            .drawBehind { drawRect(edge, size = Size(3.dp.toPx(), size.height)) }
            .padding(start = 11.dp)
            .clearAndSetSemantics { contentDescription = listOf("${m.key.lowercase(Locale.ROOT)}: $spokenValue", m.sub.lowercase(Locale.ROOT)).filter { it.isNotBlank() }.joinToString(". ") },
    ) {
        Text(m.key, style = CodeStyle.copy(fontSize = 11.sp, letterSpacing = 1.sp), color = cs.onSurfaceVariant, maxLines = 1)
        Text(m.value, style = CodeStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold), color = ink, maxLines = 1)
        Text(m.sub, style = CodeStyle.copy(fontSize = 11.sp), color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChannelButton(c: TelemetryChannel, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val shape = when {
        cold -> ColdOccultChipShape
        aero -> AeroTileShape
        hellscape -> HellscapeTileShape
        else -> MaterialTheme.shapes.small
    }
    Box(
        modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .then(
                when {
                    cold -> Modifier.coldOccultChrome(shape, selected = selected)
                    aero -> Modifier.aeroChrome(shape, selected = selected)
                    hellscape -> Modifier.hellscapeChrome(shape, selected = selected)
                    else ->
                        // Selected is a fill and a heavier border, not a colour change alone.
                        Modifier.clip(shape)
                            .background(if (selected) cs.secondaryContainer else Color.Transparent)
                            .border(if (selected) 2.dp else 1.dp, if (selected) cs.primary else cs.outlineVariant, shape)
                },
            )
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = "${c.label} channel" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            // Plain label, no brackets: these switch the view like the tabs above, they are not actions.
            c.label.uppercase(Locale.ROOT),
            style = CodeStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
            color = when {
                cold -> if (selected) ColdOccultPalette.goldPale else cs.onSurfaceVariant
                aero && selected -> Color.White
                hellscape && selected -> HellscapePalette.bone
                selected -> cs.onSecondaryContainer
                else -> cs.onSurfaceVariant
            },
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1, textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/**
 * The scope: a sunken well with a centre line and a sine carrier under a half-sine envelope, stroked in the
 * prismatic spectrum (aqua, violet, emerald) over a soft glow. [rate] eases over 600 ms when it changes. The
 * phase advances on the frame clock and is read only while drawing, in the scope's own layer: a frame redraws
 * the trace and nothing else. Still under reduced motion.
 */
@Composable
private fun TelemetryScope(rate: Float, amplitude: Float, animate: Boolean) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val ext = LocalInstrumentColors.current
    val ease: AnimationSpec<Float> = if (animate) tween(600) else snap()
    val freqState = animateFloatAsState(rate, ease, label = "scopeRate")
    val freq by freqState
    val amp by animateFloatAsState(amplitude, ease, label = "scopeAmp")
    // The frame loop runs only while some of the scope is on screen (the Hub scrolls), as the mock-up's
    // IntersectionObserver does; the app going to the background stops the frame clock anyway.
    var onScreen by remember { mutableStateOf(true) }
    val phase = remember { mutableFloatStateOf(0.9f) }
    // H4: Battery Saver holds the trace still.
    val powerSave = rememberPowerSaveMode()
    if (animate && onScreen && !powerSave) {
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                withFrameNanos { now ->
                    if (last != 0L) {
                        val dt = ((now - last) / 1_000_000f).coerceAtMost(50f)
                        // The mock-up's speed: 2.2 rad/s plus a share of the rate.
                        phase.floatValue = (phase.floatValue + dt * (0.0022f + freqState.value * 0.00022f)) % (2f * PI.toFloat())
                    }
                    last = now
                }
            }
        }
    }
    val wellTop = when {
        cold -> ColdOccultPalette.void
        aero -> Color(0xFF090F17)
        hellscape -> HellscapePalette.deepCinder
        else -> cs.surfaceContainerLowest
    }
    val wellBottom = when {
        cold -> ColdOccultPalette.panelBottom
        aero -> Color(0xFF0F1824)
        hellscape -> Color(0xFF1A0E0F)
        else -> cs.surfaceContainerLow
    }
    val spectrum = when {
        cold -> listOf(ColdOccultPalette.remote, ColdOccultPalette.outline, ColdOccultPalette.local)
        aero -> listOf(AeroPalette.aqua, AeroPalette.violet, AeroPalette.emerald)
        hellscape -> listOf(HellscapePalette.ember, HellscapePalette.sulfur, HellscapePalette.bile)
        else -> listOf(ext.signalRemote, cs.tertiary, ext.signalLocal)
    }
    val grid = cs.onSurfaceVariant.copy(alpha = 0.16f)
    // UI-47 / PH-11: idle is a quiet neutral hairline, not a full-width gradient bar with a glow.
    val idleLine = cs.onSurfaceVariant.copy(alpha = 0.55f)
    val edge = when {
        cold -> ColdOccultPalette.hairline
        aero -> AeroPalette.borderMetal
        hellscape -> HellscapePalette.borderMetal
        else -> cs.outlineVariant
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(110.dp)
            .clip(MaterialTheme.shapes.medium)
            .border(1.dp, edge, MaterialTheme.shapes.medium)
            .graphicsLayer()
            .drawWithCache {
                val well = Brush.verticalGradient(listOf(wellTop, wellBottom))
                val trace = Brush.horizontalGradient(spectrum)
                val glow = Brush.horizontalGradient(spectrum.map { it.copy(alpha = 0.28f) })
                val line = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val halo = Stroke(7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val hair = 1.dp.toPx()
                val step = 2.dp.toPx()
                val path = Path()
                val shade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), endY = 8.dp.toPx())
                val shadeH = 8.dp.toPx()
                onDrawBehind {
                    val w = size.width
                    val h = size.height
                    val mid = h / 2f
                    drawRect(well)
                    // Inner shadow along the top, aqua lip along the bottom: the mock-up's sunken well.
                    drawRect(shade, size = Size(w, shadeH))
                    if (cold) drawRect(ColdOccultPalette.remote.copy(alpha = 0.35f), topLeft = Offset(0f, h - hair), size = Size(w, hair))
                    if (aero) drawRect(AeroPalette.aqua.copy(alpha = 0.32f), topLeft = Offset(0f, h - hair), size = Size(w, hair))
                    if (hellscape) drawRect(HellscapePalette.ember.copy(alpha = 0.38f), topLeft = Offset(0f, h - hair), size = Size(w, hair))
                    drawRect(grid, topLeft = Offset(0f, mid), size = Size(w, hair))
                    drawRect(grid.copy(alpha = 0.06f), topLeft = Offset(0f, h * 0.25f), size = Size(w, hair))
                    drawRect(grid.copy(alpha = 0.06f), topLeft = Offset(0f, h * 0.75f), size = Size(w, hair))
                    val cycles = maxOf(2f, freq * 0.5f)
                    val a = h * amp
                    if (a < hair) {
                        drawRect(idleLine, topLeft = Offset(0f, mid - hair / 2f), size = Size(w, hair))
                        return@onDrawBehind
                    }
                    val p = phase.floatValue
                    path.rewind()
                    var x = 0f
                    while (x <= w) {
                        val nx = x / w
                        val env = sin(nx * PI.toFloat())
                        val y = mid + sin(nx * PI.toFloat() * cycles + p) * a * env
                        if (x == 0f) path.moveTo(x, y) else path.lineTo(x, y)
                        x += step
                    }
                    drawPath(path, glow, style = halo)
                    drawPath(path, trace, style = line)
                }
            }
            // U17: visibility callback, not a bounds read on every scrolled frame.
            .onVisibilityChanged { visible -> onScreen = visible }
            // Decorative: no semantics, so TalkBack does not stop on it.
            .clearAndSetSemantics { },
    )
}

