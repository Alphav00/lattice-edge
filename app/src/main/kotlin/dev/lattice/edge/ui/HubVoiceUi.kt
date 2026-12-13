package dev.lattice.edge.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.overlay.AvatarFace
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.tts.SpeechController
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.rememberSpin
import dev.lattice.edge.voice.AudioLevels
import dev.lattice.edge.voice.HubListener
import dev.lattice.edge.voice.HubVoice
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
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
    HubVoice.Pause.SPEAKING -> if (speaking) "$name is speaking. Tap $name to stop." else "Not listening"
    HubVoice.Pause.BUSY -> "Thinking"
}

/** Builds [HubVoiceUi] and runs the listener while the Hub is resumed. Call once from [HubScreen]. */
@Composable
internal fun rememberHubVoice(graph: AppGraph): HubVoiceUi {
    val ctx = LocalContext.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val playback by graph.speech.state.collectAsStateWithLifecycle()
    val streaming by graph.chat.streaming.collectAsStateWithLifecycle()
    val inCall by ScreenGuard.inCall.collectAsStateWithLifecycle()
    val mic = AudioLevels.mic.collectAsStateWithLifecycle()
    val speaker = AudioLevels.speaker.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(hasMic(ctx)) }
    var resumed by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var hearing by remember { mutableStateOf(HubListener.Hearing.OFF) }
    var lastHeard by remember { mutableStateOf<String?>(null) }
    val recognizer = remember { HubListener.available(ctx) }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        graph.debugLog.add("hub_listen", detail = if (ok) "mic granted" else "mic denied")
    }

    // Resumed = the Hub tab on screen with the screen on. The grant is re-read here (it can be revoked in Settings).
    LifecycleResumeEffect(Unit) {
        granted = hasMic(ctx)
        resumed = true
        onPauseOrDispose { resumed = false }
    }

    val s = settings
    val speaking = playback.busy
    val pause = if (s == null) HubVoice.Pause.NOT_VISIBLE else HubVoice.pause(
        granted = granted,
        enabled = s.hubListen,
        visible = resumed,
        inCall = inCall,
        recognizer = recognizer,
        speaking = speaking,
        busy = sending || streaming != null,
    )

    val heard by rememberUpdatedState<(String) -> Unit> { text ->
        // Never the text: only that something was heard and how long it was.
        graph.debugLog.add("hub_heard", detail = "chars=${text.length}")
        lastHeard = text
        sending = true
        graph.speech.stopAll()
        graph.appScope.launch {
            try {
                // A voice turn gets a voice answer: streamed when auto-speak is on, read at the end otherwise.
                val reply = graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.send(text) }
                if (!graph.settings.snapshot().tts.autoSpeak && !reply.isError && reply.text.isNotBlank()) {
                    graph.speech.speak(SpeechController.chatId(reply.content), reply.text, onDeviceOnly = reply.onDeviceOnly)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                graph.debugLog.add("hub_heard", detail = "send failed: ${e::class.simpleName}")
            } finally {
                sending = false
            }
        }
    }
    val listener = remember {
        HubListener(
            ctx,
            onHeard = { heard(it) },
            onState = { hearing = it },
            onError = { code -> graph.debugLog.add("hub_listen", detail = "recognizer error $code") },
        )
    }
    val listen = pause == null
    DisposableEffect(listen) {
        if (listen) listener.start() else listener.stop()
        graph.debugLog.add("hub_listen", detail = if (listen) "on" else "off ${pause?.name?.lowercase()}")
        onDispose { listener.stop() }
    }

    return HubVoiceUi(
        name = s?.companionName ?: "",
        avatarMode = s?.avatarMode ?: AvatarMode.DEFAULT,
        pose = when {
            speaking -> AvatarPose.TALK
            sending || streaming != null -> AvatarPose.GENERATING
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
        onAllow = { ask.launch(Manifest.permission.RECORD_AUDIO) },
        onMute = { muted -> graph.appScope.launch { graph.settings.setHubListen(!muted) } },
        onStopSpeaking = { graph.speech.stopAll() },
    )
}

private fun hasMic(ctx: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Val docked in the Hub's core: the companion's face with a live waveform ring round the rim. The ring
 * follows the mic while the Hub listens and Val's voice while it plays (a soft pulse for the system voice,
 * which gives the app no audio). Tapping Val while it speaks stops the speech.
 */
@Composable
internal fun DockedVal(diameter: Dp, voice: HubVoiceUi, mood: InstrumentMood) {
    val spin = rememberSpin(enabled = true, periodMs = 2_400, label = "hubWave")
    val from = AeroPalette.aqua
    val to = AeroPalette.violet
    val status = hubVoiceStatus(voice.name, voice.pause, voice.hearing, voice.speaking)
    Box(
        Modifier
            .sizeIn(minWidth = diameter, minHeight = diameter)
            .clip(CircleShape)
            .then(if (voice.speaking) Modifier.clickable(onClickLabel = "Stop speaking", onClick = voice.onStopSpeaking) else Modifier)
            .drawWithContent {
                drawContent()
                val phase = Math.toRadians((spin?.value ?: 0f).toDouble()).toFloat()
                val level = HubVoice.shown(voice.mic(), voice.speaker(), voice.speaking, phase * 2f)
                val r = size.minDimension / 2f - 4.dp.toPx()
                val amp = r * (0.015f + 0.07f * level)
                val c = Offset(size.width / 2f, size.height / 2f)
                val path = Path()
                val steps = 72
                for (i in 0..steps) {
                    val t = (2.0 * PI * i / steps).toFloat()
                    val rr = r - amp + amp * sin(7f * t + phase * 3f) * (0.6f + 0.4f * sin(3f * t - phase))
                    val x = c.x + rr * cos(t)
                    val y = c.y + rr * sin(t)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Brush.linearGradient(listOf(from, to)), alpha = 0.5f + 0.5f * level, style = Stroke((1.5f + 2.5f * level).dp.toPx()))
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
            level = HubVoice.shown(voice.mic(), voice.speaker(), voice.speaking, 0f),
        )
    }
}

/** The line under the stage: what the ear is doing, the last thing heard, and the Allow or Mute control. */
@Composable
internal fun HubVoiceStrip(voice: HubVoiceUi, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val status = hubVoiceStatus(voice.name, voice.pause, voice.hearing, voice.speaking)
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            status, style = CodeStyle, color = cs.onSurface, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        voice.lastHeard?.let {
            Text(
                "“$it”", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                maxLines = 2, textAlign = TextAlign.Center,
                modifier = Modifier.clearAndSetSemantics { contentDescription = "You said: $it" },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (voice.pause) {
                HubVoice.Pause.NO_PERMISSION -> PillButton("Turn on listening", onClick = voice.onAllow, filled = true)
                HubVoice.Pause.MUTED -> PillButton("Unmute", onClick = { voice.onMute(false) })
                HubVoice.Pause.NO_RECOGNIZER -> Unit
                else -> PillButton("Mute", onClick = { voice.onMute(true) })
            }
            if (voice.speaking) PillButton("Stop", onClick = voice.onStopSpeaking)
        }
    }
}
