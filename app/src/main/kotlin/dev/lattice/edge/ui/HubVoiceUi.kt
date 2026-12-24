package dev.lattice.edge.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.overlay.AvatarFace
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.rememberSpin
import dev.lattice.edge.voice.AudioLevels
import dev.lattice.edge.voice.HubListener
import dev.lattice.edge.voice.HubVoice
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Hub's voice (H1, Chi 2026-12-13): Val docked in the core, listening while the Hub is on screen, with
 * the waveform following the mic and Val's own voice. Null in [HubUi.voice] (screenshots, previews) keeps the
 * plain globe core.
 */
class HubVoiceUi(
    val name: String,
    val avatarMode: AvatarMode,
    val pose: AvatarPose,
    /** Why the Hub is not listening, or null while it listens. */
    val pause: HubVoice.Pause?,
    val hearing: HubListener.Hearing,
    val speaking: Boolean,
    /** The last thing heard, shown under the core until the next one (memory only). */
    val lastHeard: String?,
    /** Read in the draw phase only, so a level change redraws the ring without recomposing the Hub. */
    val mic: () -> Float,
    val speaker: () -> Float,
    val onAllow: () -> Unit,
    val onMute: (Boolean) -> Unit,
    val onStopSpeaking: () -> Unit,
)

/** The words under the core for the Hub's ear. */
internal fun hubVoiceStatus(name: String, pause: HubVoice.Pause?, hearing: HubListener.Hearing, speaking: Boolean): String = when (pause) {
    null -> if (hearing == HubListener.Hearing.HEARING) "Hearing you" else "Listening. Just talk."
    HubVoice.Pause.NO_PERMISSION -> "$name can listen while the Hub is open"
    HubVoice.Pause.MUTED -> "Muted"
    HubVoice.Pause.NOT_VISIBLE -> "Not listening"
    HubVoice.Pause.IN_CALL -> "Paused for the call"
    HubVoice.Pause.NO_RECOGNIZER -> "No on-device speech recognizer on this phone"
    HubVoice.Pause.RECOGNIZER_FAILED -> "Listening stopped after errors. Open the Hub again to retry."
    HubVoice.Pause.SPEAKING -> if (speaking) "$name is speaking. Tap $name to stop." else "Not listening"
    HubVoice.Pause.BUSY -> "Thinking"
}

/** Builds [HubVoiceUi] and runs the listener while the Hub is resumed. Call once from [HubScreen]. */
@Composable
internal fun rememberHubVoice(graph: AppGraph): HubVoiceUi {
    val ctx = LocalContext.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val playback by graph.speech.state.collectAsStateWithLifecycle()
    // Start and end of a reply only (U17): tokens do not recompose the Hub.
    val replyRunning by remember { graph.chat.streaming.isRunning() }.collectAsStateWithLifecycle(initialValue = graph.chat.streaming.value != null)
    val inCall by ScreenGuard.inCall.collectAsStateWithLifecycle()
    val mic = AudioLevels.mic.collectAsStateWithLifecycle()
    val speaker = AudioLevels.speaker.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(hasMic(ctx)) }
    var resumed by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var hearing by remember { mutableStateOf(HubListener.Hearing.OFF) }
    var lastHeard by remember { mutableStateOf<String?>(null) }
    // The last reply handed to the voice: a result that repeats it is Val's own echo (HubVoice.isEcho).
    var lastSpoken by remember { mutableStateOf<String?>(null) }
    // Half-duplex tail: stays true for HubVoice.ECHO_TAIL_MS after Val stops speaking, so the mic does not
    // open on the last words still leaving the speaker.
    var echoTail by remember { mutableStateOf(false) }
    // When Val last stopped speaking (elapsed realtime); the echo check only runs within ECHO_WINDOW_MS of it.
    var stoppedAt by remember { mutableLongStateOf(0L) }
    // Bumped after every voice turn so listening restarts even when the turn ended before a recomposition saw it.
    var turn by remember { mutableIntStateOf(0) }
    // The recognizer gave up after errors: set only by HubListener.onGaveUp, cleared only when the Hub resumes.
    var failed by remember { mutableStateOf(false) }
    // Android will show no permission dialog any more ("Don't ask again", or denied twice).
    var deniedForGood by remember { mutableStateOf(false) }
    val recognizer = remember { HubListener.available(ctx) }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        graph.debugLog.add("hub_listen", detail = if (ok) "mic granted" else "mic denied")
        // No rationale after a denial: Android will not ask again, so the next tap opens the app's settings page.
        val activity = ctx.findActivity()
        deniedForGood = !ok && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
    }

    // Resumed = the Hub tab on screen with the screen on. The grant is re-read here (it can be revoked in Settings).
    LifecycleResumeEffect(Unit) {
        granted = hasMic(ctx)
        resumed = true
        // Coming back to the Hub retries a recognizer that gave up.
        failed = false
        onPauseOrDispose { resumed = false }
    }

    val s = settings
    val speaking = playback.busy
    LaunchedEffect(speaking) {
        if (speaking) {
            echoTail = true
        } else if (echoTail) {
            stoppedAt = SystemClock.elapsedRealtime()
            delay(HubVoice.ECHO_TAIL_MS)
            echoTail = false
        }
    }
    val pause = if (s == null) HubVoice.Pause.NOT_VISIBLE else HubVoice.pause(
        granted = granted,
        enabled = s.hubListen,
        visible = resumed,
        inCall = inCall,
        recognizer = recognizer,
        failed = failed,
        speaking = speaking || echoTail,
        busy = sending || replyRunning,
    )

    val heard by rememberUpdatedState<(String) -> Unit> { text ->
        val recent = SystemClock.elapsedRealtime() - stoppedAt < HubVoice.ECHO_WINDOW_MS
        if (recent && HubVoice.isEcho(text, lastSpoken)) {
            // Val heard itself: drop it and listen again (turn restarts the listener, which stopped on the result).
            graph.debugLog.add("hub_heard", detail = "echo dropped chars=${text.length}")
            lastHeard = "(ignored: ${settings?.companionName ?: "Val"} heard itself)"
            turn++
            return@rememberUpdatedState
        }
        // Never the text: only that something was heard and how long it was.
        graph.debugLog.add("hub_heard", detail = "chars=${text.length}")
        lastHeard = text
        sending = true
        graph.appScope.launch {
            try {
                // A voice turn gets a voice answer, read sentence by sentence as it is written, whatever
                // "Read replies aloud" says (sendSpoken also stops anything still being read).
                val reply = graph.speech.sendSpoken(graph.chat.streaming, always = true) { graph.chat.send(text) }
                if (!reply.isError && reply.text.isNotBlank()) lastSpoken = reply.text
                graph.debugLog.add("hub_reply", detail = when {
                    reply.isError -> "error row, not spoken"
                    reply.text.isBlank() -> "empty, not spoken"
                    // The reply was handed to the voice; tts_stop / tts_error say if it was then silenced.
                    else -> "reply chars=${reply.text.length}"
                })
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                graph.debugLog.add("hub_heard", detail = "send failed: ${e::class.simpleName}")
            } finally {
                sending = false
                turn++
            }
        }
    }
    val listener = remember {
        HubListener(
            ctx,
            onHeard = { heard(it) },
            onState = { hearing = it },
            onFailure = { code -> graph.debugLog.add("hub_listen", detail = "recognizer error $code") },
            onGaveUp = {
                failed = true
                graph.debugLog.add("hub_listen", detail = "gave up")
            },
        )
    }
    val listen = pause == null
    // "hub_listen on" and "off <reason>" say whether the Hub's mic may listen. "off" is a deliberate
    // pause, not a failure: no_permission (no mic grant), muted (the switch is off), not_visible (the
    // Hub is not on screen), in_call, no_recognizer (no on-device recognizer), recognizer_failed (it
    // gave up), speaking (Val is talking) and busy (a chat turn is running) all mean one thing:
    // listening waits (#457-6).
    // The line is written when the state changes, not when the effect re-runs: the effect also re-runs
    // after every voice turn, and the repeated "off not_visible" lines were log spam (#457-6).
    val hubState = remember { mutableStateOf<String?>(null) }
    DisposableEffect(listen, turn, pause) {
        if (listen) listener.start() else listener.stop()
        val detail = if (listen) "on" else "off ${pause?.name?.lowercase()}"
        if (hubState.value != detail) {
            hubState.value = detail
            graph.debugLog.add("hub_listen", detail = detail)
        }
        onDispose { listener.stop() }
    }

    return HubVoiceUi(
        name = s?.companionName ?: "",
        avatarMode = s?.avatarMode ?: AvatarMode.DEFAULT,
        pose = when {
            speaking -> AvatarPose.TALK
            sending || replyRunning -> AvatarPose.GENERATING
            pause == null && hearing == HubListener.Hearing.HEARING -> AvatarPose.TUNING
            pause == null -> AvatarPose.IDLE
            else -> AvatarPose.STANDBY
        },
        pause = pause,
        hearing = hearing,
        speaking = speaking,
        lastHeard = lastHeard,
        mic = { mic.value },
        speaker = { speaker.value },
        onAllow = {
            if (deniedForGood) {
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
                }
            } else {
                ask.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onMute = { muted -> graph.appScope.launch { graph.settings.setHubListen(!muted) } },
        onStopSpeaking = { graph.speech.stopAll() },
    )
}

/** The activity behind a (possibly wrapped, e.g. themed) context, or null. */
private fun android.content.Context.findActivity(): Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

internal fun hasMic(ctx: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Val docked in the Hub's core: the companion's face with a live waveform ring round the rim. The ring
 * follows the mic while the Hub listens and Val's voice while it plays (a soft pulse for the system voice,
 * which gives the app no audio). Tapping Val while it speaks stops the speech.
 */
@Composable
internal fun DockedVal(diameter: Dp, voice: HubVoiceUi, mood: InstrumentMood) {
    val spin = rememberSpin(enabled = true, periodMs = 2_400, label = "hubWave")
    val hellscape = isHellscape()
    val from = if (hellscape) HellscapePalette.ember else AeroPalette.aqua
    val to = if (hellscape) HellscapePalette.sulfur else AeroPalette.violet
    val status = hubVoiceStatus(voice.name, voice.pause, voice.hearing, voice.speaking)
    Box(
        Modifier
            .sizeIn(minWidth = diameter, minHeight = diameter)
            .clip(CircleShape)
            .then(if (voice.speaking) Modifier.clickable(onClickLabel = "Stop speaking", onClick = voice.onStopSpeaking) else Modifier)
            .drawWithCache {
                // One path and brush per size; the level and phase are read here, in the draw phase only.
                val path = Path()
                val brush = Brush.linearGradient(listOf(from, to))
                val r = size.minDimension / 2f - 4.dp.toPx()
                val c = Offset(size.width / 2f, size.height / 2f)
                onDrawWithContent {
                    drawContent()
                    val phase = Math.toRadians((spin?.value ?: 0f).toDouble()).toFloat()
                    val level = HubVoice.shown(voice.mic(), voice.speaker(), voice.speaking, phase * 2f)
                    val amp = r * (0.015f + 0.07f * level)
                    path.rewind()
                    for (i in 0..RING_STEPS) {
                        val t = (2.0 * PI * i / RING_STEPS).toFloat()
                        val rr = r - amp + amp * sin(7f * t + phase * 3f) * (0.6f + 0.4f * sin(3f * t - phase))
                        val x = c.x + rr * cos(t)
                        val y = c.y + rr * sin(t)
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, brush, alpha = 0.5f + 0.5f * level, style = Stroke((1.5f + 2.5f * level).dp.toPx()))
                }
            }
            .semantics { contentDescription = "${voice.name}. $status" },
        contentAlignment = Alignment.Center,
    ) {
        AvatarFace(
            name = voice.name,
            pose = voice.pose,
            frame = 0,
            atlas = null,
            size = diameter * 0.78f,
            avatarMode = voice.avatarMode,
            mood = mood,
            level = { HubVoice.shown(voice.mic(), voice.speaker(), voice.speaking, 0f) },
            showStatusDot = false,
        )
    }
}

/**
 * The Hub's voice row, right under the "Hub" title (UI-66, wireframe v4): pHi's status light and what the ear is
 * doing on the left, the one control that fits the state (Turn on listening, Unmute or Mute, plus Stop while
 * speaking) on the right, and the last thing heard on a quiet line below.
 */
@Composable
internal fun HubVoiceStrip(voice: HubVoiceUi, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val status = hubVoiceStatus(voice.name, voice.pause, voice.hearing, voice.speaking)
    // The pose word labels the lamp; skip it when it repeats the status (e.g. Thinking).
    val readout = if (status.equals(voice.pose.label, ignoreCase = true)) status else "${voice.pose.label} · $status"
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
        // No live region: "Listening" / "Hearing you" flip with every phrase and would be read out each time.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            VoiceStatusLamp(voice.pose)
            Text(
                readout, style = CodeStyle, color = cs.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            when (voice.pause) {
                HubVoice.Pause.NO_PERMISSION -> PillButton("Turn on listening", onClick = voice.onAllow, filled = true)
                HubVoice.Pause.MUTED -> PillButton("Unmute", onClick = { voice.onMute(false) })
                HubVoice.Pause.NO_RECOGNIZER, HubVoice.Pause.RECOGNIZER_FAILED -> Unit
                else -> PillButton("Mute", onClick = { voice.onMute(true) })
            }
            if (voice.speaking) PillButton("Stop", onClick = voice.onStopSpeaking)
        }
        voice.lastHeard?.let {
            Text(
                "“$it”", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics { contentDescription = "You said: $it" },
            )
        }
    }
}

/** pHi's status light: a socketed LED in the pose colour, beside the pose word. Decorative: the word speaks. */
@Composable
private fun VoiceStatusLamp(pose: AvatarPose, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val led = Color(pose.dot)
    Spacer(
        modifier
            .size(14.dp)
            .drawWithCache {
                val r = size.minDimension / 2f
                val c = Offset(size.width / 2f, size.height / 2f)
                val halo = Brush.radialGradient(
                    colors = listOf(led.copy(alpha = 0.4f), Color.Transparent),
                    center = c,
                    radius = r,
                )
                val socketR = r * 0.78f
                val edge = Stroke(1.dp.toPx())
                onDrawBehind {
                    drawCircle(halo)
                    drawCircle(cs.surfaceContainerHigh, socketR, c)
                    drawCircle(cs.outlineVariant, socketR, c, style = edge)
                    drawCircle(led, socketR * 0.56f, c)
                    drawCircle(Color.White.copy(alpha = 0.45f), socketR * 0.16f, c - Offset(socketR * 0.22f, socketR * 0.22f))
                }
            },
    )
}

private const val RING_STEPS = 72
