package dev.lattice.edge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.aeroChrome
import dev.lattice.edge.ui.theme.isAero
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
    /** Time to the first token of the latest turn, from the router's start. */
    val firstTokenMs: Long? = null,
    /** Time to the end of the latest turn. */
    val replyMs: Long? = null,
    /** True while the latest turn has started and has neither finished nor failed. */
    val streaming: Boolean = false,
    /** Messages the context fitting (#143) left out or cut on the latest turn. */
    val trimmed: Int? = null,
    /** First-audio latency of the latest remote voice chunk. */
    val firstAudioMs: Long? = null,
    /** True when the latest remote voice event was a fall-back to the on-device voice. */
    val voiceFellBack: Boolean = false,
)

/** A turn left open for longer than this is treated as dead (an app kill mid-reply), not streaming. */
internal const val STREAM_STALE_MS = 120_000L

/**
 * Reads [HubTelemetry] from the shared debug log. The turn window is the one [hubOutcome] uses (from the
 * decision until the next turn's `route`, own engines only), so a keyboard refine never counts as chat.
 */
internal fun hubTelemetry(decision: RouteDecision?, events: List<DebugEvent>, nowMillis: Long): HubTelemetry {
    val voice = events.filter { it.kind == "tts_first_audio" || it.kind == "tts_fallback" }.maxByOrNull { it.atMillis }
    val voicePart = HubTelemetry(
        firstAudioMs = events.filter { it.kind == "tts_first_audio" }.maxByOrNull { it.atMillis }?.durationMs,
        voiceFellBack = voice?.kind == "tts_fallback",
    )
    if (decision == null) return voicePart
    val after = events.filter { it.atMillis >= decision.atMillis }.sortedBy { it.atMillis }
    val end = after.filter { it.kind == "route" }.getOrNull(1)?.atMillis ?: Long.MAX_VALUE
    val names = decision.order.map { it.name }.toSet()
    val turn = after.filter { it.atMillis < end && (it.engine == null || it.engine in names) }
    val started = turn.any { it.kind == "route" }
    val closed = turn.any { it.kind == "done" || it.kind == "error" }
    return voicePart.copy(
        firstTokenMs = turn.lastOrNull { it.kind == "first_token" }?.durationMs,
        replyMs = turn.lastOrNull { it.kind == "done" }?.durationMs,
        streaming = started && !closed && nowMillis - decision.atMillis < STREAM_STALE_MS,
        trimmed = turn.lastOrNull { it.kind == "trimmed" }?.detail?.substringBefore(' ')?.toIntOrNull(),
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

/** What a channel shows: the status heading, two wells and the band line. */
data class TelemetryReadout(val heading: String, val first: TelemetryMetric, val second: TelemetryMetric, val band: String)

internal fun hubMillis(ms: Long?): String = when {
    ms == null -> "—"
    ms < 1_000 -> "$ms ms"
    else -> String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
}

/** The readout for [channel] from what the Hub knows. Pure, for tests. */
internal fun telemetryReadout(channel: TelemetryChannel, ui: HubUi): TelemetryReadout {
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
                heading = "ROUTE_$routeTag // ${engine?.short?.lowercase(Locale.ROOT) ?: "none"}",
                first = TelemetryMetric("FIRST TOKEN", hubMillis(t.firstTokenMs), engine?.let { engineWord(it) } ?: "NO REPLY YET"),
                second = TelemetryMetric(
                    "REPLY TIME",
                    if (t.streaming) "LIVE" else hubMillis(t.replyMs),
                    t.trimmed?.let { "${hubNumber(it)} TRIMMED TO FIT" } ?: "OF ${hubNumber(HUB_WINDOW_CHARS)} CHAR WINDOW",
                ),
                band = hubRouteWord(ui.routeMode, ui.privateMode).uppercase(Locale.ROOT) + " · " + when {
                    ui.decision == null -> "WAITING"
                    t.streaming -> "STREAMING"
                    ui.failed -> "FAILED"
                    ui.fellBack -> "FELL BACK"
                    else -> "DIRECT"
                },
            )
        }
        TelemetryChannel.VOICE -> {
            val remote = ui.ttsProvider.remote && !ui.privateMode
            TelemetryReadout(
                heading = "VOICE_BACKEND // ${if (remote) "chatterbox" else "on-device"}",
                first = TelemetryMetric(
                    "FIRST AUDIO",
                    if (remote) hubMillis(t.firstAudioMs) else "—",
                    if (remote) "CHATTERBOX" else "SYSTEM VOICE, NOT TIMED",
                ),
                second = TelemetryMetric(
                    "VOICE MODE",
                    if (remote) "CLOUD" else "ON-DEVICE",
                    (ui.ttsEngine ?: ui.ttsProvider.label).uppercase(Locale.ROOT),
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
            first = TelemetryMetric("STORED ENTRIES", ui.memories?.let { hubNumber(it) } ?: "—", "ON THIS PHONE"),
            second = TelemetryMetric(
                "IN CHAT",
                if (ui.memoryInChat) "ON" else "OFF",
                if (ui.privateMode) "PRIVATE MODE" else "LOCAL-ONLY STAY ON PHONE",
            ),
            band = when {
                ui.privateMode -> "STORE · ISOLATED"
                !ui.online -> "STORE · OFFLINE"
                else -> "STORE · CLOUD BY APP RULE"
            },
        )
    }
}

private fun engineWord(e: EngineId): String = when (e) {
    EngineId.OWUI -> "OPEN WEBUI"
    else -> "${e.short.uppercase(Locale.ROOT)}, ON-DEVICE"
}

/** The Telemetry panel's body (the panel frame and title come from the caller). */
@Composable
fun TelemetryBody(ui: HubUi) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    var channel by rememberSaveable { mutableStateOf(TelemetryChannel.ROUTE) }
    val r = telemetryReadout(channel, ui)
    val reduced = rememberReducedMotion()
    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                r.heading,
                style = CodeStyle.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp),
                color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                if (reduced) "STILL" else if (ui.telemetry.streaming) "LIVE" else "IDLE",
                style = CodeStyle.copy(fontSize = 11.sp), color = cs.onSurfaceVariant,
            )
        }
        TelemetryScope(
            rate = channel.rate + if (ui.telemetry.streaming) 4f else 0f,
            amplitude = if (ui.telemetry.streaming) 0.42f else 0.30f,
            animate = !reduced,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.lg)) {
            MetricWell(r.first, if (aero) AeroPalette.aqua else LocalInstrumentColors.current.signalRemote, Modifier.weight(1f))
            MetricWell(r.second, if (aero) AeroPalette.emerald else LocalInstrumentColors.current.signalLocal, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            TelemetryChannel.entries.forEach { c ->
                ChannelButton(c, selected = c == channel, onClick = { channel = c }, modifier = Modifier.weight(1f))
            }
        }
        Text(
            "SIGNAL  ${r.band}",
            style = CodeStyle.copy(fontSize = 11.sp, letterSpacing = 0.6.sp), color = cs.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MetricWell(m: TelemetryMetric, accent: Color, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .drawBehind { drawRect(accent, size = Size(3.dp.toPx(), size.height)) }
            .padding(start = 11.dp)
            .clearAndSetSemantics { contentDescription = "${m.key}: ${m.value}. ${m.sub}" },
    ) {
        Text(m.key, style = CodeStyle.copy(fontSize = 10.sp, letterSpacing = 1.sp), color = cs.onSurfaceVariant, maxLines = 1)
        Text(m.value, style = CodeStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold), color = accent, maxLines = 1)
        Text(m.sub, style = CodeStyle.copy(fontSize = 10.sp), color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChannelButton(c: TelemetryChannel, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val shape = if (aero) AeroTileShape else MaterialTheme.shapes.small
    Box(
        modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .then(
                if (aero) {
                    Modifier.aeroChrome(shape, selected = selected)
                } else {
                    Modifier.clip(shape).border(1.dp, if (selected) cs.primary else cs.outlineVariant, shape)
                },
            )
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "[ ${c.label.uppercase(Locale.ROOT)} ]",
            style = CodeStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
            color = when {
                aero && selected -> Color.White
                selected -> cs.primary
                else -> cs.onSurfaceVariant
            },
            maxLines = 1, textAlign = TextAlign.Center,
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
    val ext = LocalInstrumentColors.current
    val freqState = animateFloatAsState(rate, tween(600), label = "scopeRate")
    val freq by freqState
    val amp by animateFloatAsState(amplitude, tween(600), label = "scopeAmp")
    val phase = remember { mutableFloatStateOf(0.9f) }
    if (animate) {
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
    val wellTop = if (aero) Color(0xFF090F17) else cs.surfaceContainerLowest
    val wellBottom = if (aero) Color(0xFF0F1824) else cs.surfaceContainerLow
    val spectrum = if (aero) listOf(AeroPalette.aqua, AeroPalette.violet, AeroPalette.emerald) else listOf(ext.signalRemote, cs.tertiary, ext.signalLocal)
    val grid = cs.onSurfaceVariant.copy(alpha = 0.16f)
    val edge = if (aero) AeroPalette.borderMetal else cs.outlineVariant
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
                    if (aero) drawRect(AeroPalette.aqua.copy(alpha = 0.32f), topLeft = Offset(0f, h - hair), size = Size(w, hair))
                    drawRect(grid, topLeft = Offset(0f, mid), size = Size(w, hair))
                    drawRect(grid.copy(alpha = 0.06f), topLeft = Offset(0f, h * 0.25f), size = Size(w, hair))
                    drawRect(grid.copy(alpha = 0.06f), topLeft = Offset(0f, h * 0.75f), size = Size(w, hair))
                    val cycles = maxOf(2f, freq * 0.5f)
                    val a = h * amp
                    val p = phase.floatValue
                    path.reset()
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
            .clearAndSetSemantics { contentDescription = "Signal trace, decorative" },
    )
}

/** Spoken summary of the wells, for tests and TalkBack. */
internal fun TelemetryReadout.spoken(): String = "$heading. ${first.key} ${first.value}. ${second.key} ${second.value}. $band"
