package dev.lattice.edge.overlay

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.screen.ScreenCloud
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.palette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Candy palette from the Candy Cockpit deck (mint, grape, pink). */
private val Grape = Color(0xFF7C5CFF)
private val Pink = Color(0xFFFF5C9E)
private val Mint = Color(0xFF19C37D)
private val Ink = Color(0xFF1D1430)

private val HexDeepGunmetal = Color(0xFF0B111A)
private val HexGunmetal = Color(0xFF111927)
private val HexCyan = AeroPalette.aqua
private val HexViolet = AeroPalette.violet
private val HexIce = AeroPalette.ice

/**
 * The avatar face at [size]. Renders the procedural Lattice HexCore in [AvatarMode.HEXCORE],
 * the imported 8-row sprite sheet in [AvatarMode.SPRITE] (when [atlas] is present), or the
 * built-in candy orb in [AvatarMode.ORB].
 */
@Composable
fun AvatarFace(
    name: String,
    pose: AvatarPose,
    frame: Int,
    atlas: AvatarSprite?,
    size: Dp,
    modifier: Modifier = Modifier,
    avatarMode: AvatarMode = AvatarMode.DEFAULT,
    mood: InstrumentMood = InstrumentMood.CALM,
) {
    val effectiveMode = when {
        avatarMode == AvatarMode.SPRITE && atlas != null -> AvatarMode.SPRITE
        avatarMode == AvatarMode.HEXCORE -> AvatarMode.HEXCORE
        avatarMode == AvatarMode.ORB -> AvatarMode.ORB
        atlas != null -> AvatarMode.SPRITE
        else -> AvatarMode.ORB
    }

    if (effectiveMode == AvatarMode.HEXCORE) {
        HexCoreAvatar(name = name, pose = pose, mood = mood, size = size, modifier = modifier)
        return
    }

    Box(
        modifier
            .size(size)
            .semantics { contentDescription = "$name, ${pose.label}" },
    ) {
        Canvas(Modifier.size(size)) {
            if (effectiveMode == AvatarMode.SPRITE && atlas != null) {
                drawAtlasPortrait(atlas, pose, frame)
            } else {
                drawOrb(pose, frame)
            }
            drawStatusDot(pose)
        }
    }
}

/**
 * Procedural Canvas/vector Lattice HexCore geometric avatar inside concentric cyan-to-violet
 * waveform rings driven by [mood]. Uses a deterministic static fallback when
 * [rememberReducedMotion] or [LocalInspectionMode] is active.
 */
@Composable
private fun HexCoreAvatar(
    name: String,
    pose: AvatarPose,
    mood: InstrumentMood,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val reduced = rememberReducedMotion() || LocalInspectionMode.current
    val moodPalette = mood.palette()

    val spinDeg: Float
    val wavePhase: Float
    val floatPhase: Float
    if (reduced) {
        spinDeg = 0f
        wavePhase = 0f
        floatPhase = 0f
    } else {
        val transition = rememberInfiniteTransition(label = "hexCore")
        val spinPeriodMs = when (mood) {
            InstrumentMood.VFX_CHARGE, InstrumentMood.FAULT -> 4200
            InstrumentMood.FOCUSED, InstrumentMood.LOCAL_FLOW, InstrumentMood.REMOTE_LINK -> 5800
            InstrumentMood.CAUTION -> 6800
            InstrumentMood.CALM -> 9200
        }
        val spin by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(spinPeriodMs, easing = LinearEasing), RepeatMode.Restart),
            label = "hexSpin",
        )
        val wave by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(3400, easing = LinearEasing), RepeatMode.Restart),
            label = "hexWave",
        )
        val bob by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(2800, easing = LinearEasing), RepeatMode.Restart),
            label = "hexFloat",
        )
        spinDeg = spin
        wavePhase = wave
        floatPhase = bob
    }

    Box(
        modifier
            .size(size)
            .semantics { contentDescription = "$name, ${pose.label}" },
    ) {
        Canvas(Modifier.size(size)) {
            drawHexCore(
                pose = pose,
                mood = mood,
                moodLead = moodPalette.lead,
                moodMid = moodPalette.mid,
                spinDeg = spinDeg,
                wavePhase = wavePhase,
                floatPhase = floatPhase,
                reduced = reduced,
            )
            drawStatusDot(pose)
        }
    }
}

private fun DrawScope.drawHexCore(
    pose: AvatarPose,
    mood: InstrumentMood,
    moodLead: Color,
    moodMid: Color,
    spinDeg: Float,
    wavePhase: Float,
    floatPhase: Float,
    reduced: Boolean,
) {
    val d = size.minDimension
    val bobY = if (reduced) 0f else sin(floatPhase) * d * 0.028f
    val center = Offset(size.width / 2f, size.height / 2f + bobY)
    val outerR = d * 0.46f

    // Layered Dark Aero gunmetal well
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(HexGunmetal, HexDeepGunmetal),
            center = center,
            radius = outerR * 1.15f,
        ),
        radius = outerR,
        center = Offset(size.width / 2f, size.height / 2f),
    )

    // Concentric cyan-to-violet waveform rings driven by InstrumentMood
    val ringBrush = Brush.linearGradient(
        colors = listOf(HexCyan, moodLead, HexViolet),
        start = Offset(center.x - outerR, center.y - outerR),
        end = Offset(center.x + outerR, center.y + outerR),
    )
    val outerWaveAmp = when {
        reduced -> 0f
        mood == InstrumentMood.FAULT || mood == InstrumentMood.VFX_CHARGE -> d * 0.026f
        mood == InstrumentMood.CALM -> d * 0.010f
        else -> d * 0.018f
    }
    val innerWaveAmp = outerWaveAmp * 0.72f
    val ring1 = buildWaveformRing(center, outerR * 0.92f, outerWaveAmp, harmonics = 6, phase = wavePhase)
    val ring2 = buildWaveformRing(center, outerR * 0.74f, innerWaveAmp, harmonics = 4, phase = -wavePhase * 1.3f)

    drawPath(
        path = ring1,
        brush = ringBrush,
        alpha = 0.85f,
        style = Stroke(width = (d * 0.024f).coerceAtLeast(1.2f), join = StrokeJoin.Round),
    )
    drawPath(
        path = ring2,
        brush = Brush.linearGradient(
            colors = listOf(HexViolet, moodMid, HexCyan),
            start = Offset(center.x + outerR, center.y - outerR),
            end = Offset(center.x - outerR, center.y + outerR),
        ),
        alpha = 0.65f,
        style = Stroke(width = (d * 0.018f).coerceAtLeast(1f), join = StrokeJoin.Round),
    )

    // Geometric Lattice HexCore (outer spinning hexagon + counter-spinning inner lattice + spokes)
    val hexR = outerR * 0.56f
    val innerHexR = hexR * 0.52f
    val outerRad = (spinDeg * PI / 180.0).toFloat()
    val innerRad = ((-spinDeg * 0.65f + 30f) * PI / 180.0).toFloat()

    val outerVertices = hexVertices(center, hexR, outerRad)
    val innerVertices = hexVertices(center, innerHexR, innerRad)

    val latticeBrush = Brush.verticalGradient(
        colors = listOf(HexCyan, HexViolet),
        startY = center.y - hexR,
        endY = center.y + hexR,
    )

    // Lattice spokes: center -> outer vertices and cross-chords between alternating vertices
    val spokeStroke = (d * 0.018f).coerceAtLeast(1f)
    for (i in 0 until 6) {
        drawLine(
            brush = latticeBrush,
            start = center,
            end = outerVertices[i],
            strokeWidth = spokeStroke,
            alpha = 0.65f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = HexCyan.copy(alpha = 0.45f),
            start = outerVertices[i],
            end = outerVertices[(i + 2) % 6],
            strokeWidth = spokeStroke * 0.8f,
            cap = StrokeCap.Round,
        )
    }

    // Outer hexagon frame
    val outerHexPath = polygonPath(outerVertices)
    drawPath(
        path = outerHexPath,
        brush = latticeBrush,
        style = Stroke(width = (d * 0.032f).coerceAtLeast(1.5f), join = StrokeJoin.Round),
    )

    // Inner counter-rotated hexagon frame
    val innerHexPath = polygonPath(innerVertices)
    drawPath(
        path = innerHexPath,
        color = HexIce.copy(alpha = 0.85f),
        style = Stroke(width = (d * 0.020f).coerceAtLeast(1f), join = StrokeJoin.Round),
    )

    // Vertex nodes + central core
    val nodeR = (d * 0.028f).coerceAtLeast(1.4f)
    for (v in outerVertices) {
        drawCircle(color = HexCyan, radius = nodeR, center = v)
    }
    val coreColor = if (pose == AvatarPose.ERROR) Color(pose.dot) else HexIce
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(coreColor, HexCyan.copy(alpha = 0.85f), HexViolet.copy(alpha = 0.0f)),
            center = center,
            radius = innerHexR * 0.72f,
        ),
        radius = innerHexR * 0.72f,
        center = center,
    )
    drawCircle(color = coreColor, radius = (d * 0.055f).coerceAtLeast(2.2f), center = center)
}

private fun hexVertices(center: Offset, radius: Float, angleOffsetRad: Float): List<Offset> =
    List(6) { i ->
        val a = angleOffsetRad + (i * PI / 3.0).toFloat()
        Offset(center.x + radius * cos(a), center.y + radius * sin(a))
    }

private fun polygonPath(vertices: List<Offset>): Path = Path().apply {
    if (vertices.isEmpty()) return@apply
    moveTo(vertices[0].x, vertices[0].y)
    for (i in 1 until vertices.size) lineTo(vertices[i].x, vertices[i].y)
    close()
}

private fun buildWaveformRing(
    center: Offset,
    baseRadius: Float,
    amplitude: Float,
    harmonics: Int,
    phase: Float,
    steps: Int = 48,
): Path = Path().apply {
    for (i in 0 until steps) {
        val theta = (2.0 * PI * i / steps).toFloat()
        val r = baseRadius + amplitude * sin(harmonics * theta + phase)
        val x = center.x + r * cos(theta)
        val y = center.y + r * sin(theta)
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private fun DrawScope.drawStatusDot(pose: AvatarPose) {
    // Status dot, bottom right (the cockpit's live pulse dot).
    val r = this.size.minDimension * 0.11f
    val c = Offset(this.size.width - r * 1.3f, this.size.height - r * 1.3f)
    drawCircle(Color.White, r * 1.35f, c)
    drawCircle(Color(pose.dot), r, c)
}

private fun DrawScope.drawAtlasPortrait(atlas: AvatarSprite, pose: AvatarPose, frame: Int) {
    val (sx, sy, s) = atlas.layout.portrait(pose, frame).toList()
    drawCircle(Brush.linearGradient(listOf(Color(0xFFE6DFFF), Color(0xFFFFE0EE))))
    drawImage(
        atlas.image,
        srcOffset = IntOffset(sx, sy),
        srcSize = IntSize(s, s),
        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
        filterQuality = FilterQuality.None,
    )
}

/** Original built-in avatar: a candy orb with a face whose expression follows the pose. */
private fun DrawScope.drawOrb(pose: AvatarPose, frame: Int) {
    val d = size.minDimension
    val bob = if (pose == AvatarPose.GENERATING || pose == AvatarPose.TALK) sin(frame * PI / 2).toFloat() * d * 0.015f else 0f
    val center = Offset(d / 2, d / 2 + bob)
    val r = d * 0.44f
    drawCircle(Brush.radialGradient(listOf(Pink, Grape), center = center - Offset(r * 0.4f, r * 0.5f), radius = r * 1.9f), r, center)
    drawCircle(Color.White.copy(alpha = 0.35f), r * 0.22f, center - Offset(r * 0.45f, r * 0.5f))

    val eyeY = center.y - r * 0.08f
    val eyeDx = r * 0.32f
    val eyeW = r * 0.16f
    val closed = pose == AvatarPose.STANDBY || (pose == AvatarPose.IDLE && frame == 3)
    for (sign in listOf(-1f, 1f)) {
        val c = Offset(center.x + sign * eyeDx, eyeY)
        if (closed) {
            drawLine(Ink, c - Offset(eyeW, 0f), c + Offset(eyeW, 0f), strokeWidth = d * 0.035f, cap = StrokeCap.Round)
        } else {
            drawOval(Ink, topLeft = c - Offset(eyeW / 2, eyeW * 0.8f), size = Size(eyeW, eyeW * 1.6f))
        }
    }

    val mouthY = center.y + r * 0.32f
    val mw = r * 0.34f
    val stroke = Stroke(width = d * 0.035f, cap = StrokeCap.Round)
    when (pose) {
        AvatarPose.ERROR -> drawArc(Ink, 200f, 140f, false, topLeft = Offset(center.x - mw / 2, mouthY), size = Size(mw, mw * 0.6f), style = stroke)
        AvatarPose.TALK, AvatarPose.WAVE -> {
            val open = if (frame % 2 == 0) 0.45f else 0.2f
            drawOval(Ink, topLeft = Offset(center.x - mw / 3, mouthY - mw * open / 2), size = Size(mw * 2 / 3, mw * open))
        }
        AvatarPose.STANDBY -> drawLine(Ink, Offset(center.x - mw / 4, mouthY), Offset(center.x + mw / 4, mouthY), strokeWidth = d * 0.03f, cap = StrokeCap.Round)
        else -> drawArc(Ink, 20f, 140f, false, topLeft = Offset(center.x - mw / 2, mouthY - mw * 0.45f), size = Size(mw, mw * 0.6f), style = stroke)
    }

    if (pose == AvatarPose.GENERATING) {
        // Thinking ring: a mint arc that sweeps one step per frame.
        val inset = d * 0.03f
        drawArc(
            Mint, startAngle = frame * 60f - 90f, sweepAngle = 110f, useCenter = false,
            topLeft = Offset(inset, inset), size = Size(d - 2 * inset, d - 2 * inset),
            style = Stroke(width = d * 0.05f, cap = StrokeCap.Round),
        )
    }
}

/** The floating bubble. */
@Composable
fun AvatarBubble(
    name: String,
    pose: AvatarPose,
    frame: Int,
    atlas: AvatarSprite?,
    size: Dp,
    modifier: Modifier = Modifier,
    avatarMode: AvatarMode = AvatarMode.DEFAULT,
    mood: InstrumentMood = InstrumentMood.CALM,
) {
    val borderBrush = if (avatarMode == AvatarMode.HEXCORE) {
        Brush.verticalGradient(listOf(HexCyan, HexViolet))
    } else {
        Brush.linearGradient(listOf(Color(pose.dot), Color(pose.dot)))
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (avatarMode == AvatarMode.HEXCORE) HexDeepGunmetal else MaterialTheme.colorScheme.surface)
            .border(2.dp, borderBrush, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AvatarFace(name, pose, frame, atlas, size - 6.dp, avatarMode = avatarMode, mood = mood)
    }
}

/** State of the ask panel. */
data class PanelState(
    val input: String = "",
    val answer: String? = null,
    val busy: Boolean = false,
    /** One-line status under the field, e.g. queued behind a running reply, or cancelled. */
    val status: String? = null,
    /** Quick-macro chip (#115) applied to the next ask; null asks the plain question. */
    val selectedMacro: Macro? = null,
    /** Tone register applied to the next ask (#200 / CHI-91). */
    val tone: Tone = Tone.NEUTRAL,
    /** Whether the next ask requests structured JSON matching `chi91.tone_adjustment.v1` (#200 / CHI-91). */
    val structuredJson: Boolean = false,
    /** The answer is being read aloud (#112): the Speak pill reads "Stop". */
    val speaking: Boolean = false,
    /** The answer is an error, not a reply: no Speak pill (error text is never read aloud). */
    val answerIsError: Boolean = false,
    /** Per-app "screen to Open WebUI" switch (#123); null hides it (setting off, Private mode, app never read). */
    val screenCloud: ScreenCloudRow? = null,
    /** The one-time warning is showing before the switch turns on. */
    val screenCloudConfirm: Boolean = false,
)

/** Panel that opens from the bubble: ask the assistant without leaving the current app. */
@Composable
fun AvatarPanel(
    name: String,
    pose: AvatarPose,
    frame: Int,
    atlas: AvatarSprite?,
    state: PanelState,
    maxHeight: Dp,
    onInput: (String) -> Unit,
    onAsk: () -> Unit,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onOpenApp: () -> Unit,
    onHide: () -> Unit,
    onClose: () -> Unit,
    /** Chip tapped: the macro to select, or null when the selected chip is tapped again. */
    onMacro: (Macro?) -> Unit = {},
    /** Cycles or selects the target tone for the next ask (#200 / CHI-91). */
    onTone: (Tone) -> Unit = {},
    /** Toggles structured JSON output mode for the next ask (#200 / CHI-91). */
    onStructuredJson: (Boolean) -> Unit = {},
    /** Speak/Stop pill (#112): read the answer aloud, or stop reading it. */
    onSpeak: () -> Unit = {},
    /** Screen-to-Open-WebUI pill (#123): true asks to turn it on (the warning shows first), false turns it off. */
    onScreenCloud: (Boolean) -> Unit = {},
    /** The warning's Allow pill. */
    onScreenCloudConfirm: () -> Unit = {},
    /** The warning's Cancel pill. */
    onScreenCloudCancel: () -> Unit = {},
    avatarMode: AvatarMode = AvatarMode.DEFAULT,
    mood: InstrumentMood = InstrumentMood.CALM,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .clip(RoundedCornerShape(20.dp))
            .background(cs.surfaceContainer)
            .border(1.5.dp, Color(pose.dot).copy(alpha = 0.7f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AvatarFace(name, pose, frame, atlas, 44.dp, avatarMode = avatarMode, mood = mood)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pose.line, style = MateriamQ¡•µ”¹ÑåÁ½É…Á¡ä¹‰½‘åMµ…±°°½±½È€ôÌ¹½¹MÕÉ™…•Y…É¥…¹Ð°µ…á1¥¹•Ì€ô€Ä°½Ù•É™±½Ü€ôQ•áÑ=Ù•É™±½Ü¹±±¥ÁÍ¥Ì¤(€€€€€€€€€€€ô(€€€€€€€€€€€A¥±±	ÕÑÑ½¸ ‰±½Í”ˆ°½¹±½Í”¤(€€€€€€€ô(€€€€€€€Ù…°…¹ÍÝ•È€ôÍÑ…Ñ”¹…¹ÍÝ•È(€€€€€€€¥˜€¡…¹ÍÝ•È€„ô¹Õ±°¤ì(€€€€€€€€€€€	½à (€€€€€€€€€€€€€€€5½‘¥™¥•È(€€€€€€€€€€€€€€€€€€€€¹™¥±±5…á]¥‘Ñ  ¤(€€€€€€€€€€€€€€€€€€€€¹¡•¥¡Ñ%¸¡µ…à€ô€ÈÈÀ¹‘À¤(€€€€€€€€€€€€€€€€€€€€¹±¥À¡I½Õ¹‘•‘½É¹•ÉM¡…Á” ÄÈ¹‘À¤¤(€€€€€€€€€€€€€€€€€€€€¹‰…­É½Õ¹¡Ì¹ÍÕÉ™…•½¹Ñ…¥¹•É!¥ ¤(€€€€€€€€€€€€€€€€€€€€¹Ù•ÉÑ¥…±MÉ½±°¡É•µ•µ‰•ÉMÉ½±±MÑ…Ñ” ¤¤(€€€€€€€€€€€€€€€€€€€€¹Á…‘‘¥¹œ ÄÀ¹‘À¤°(€€€€€€€€€€€€¤ì(€€€€€€€€€€€€€€€Q•áÐ¡…¹ÍÝ•È°ÍÑå±”€ô5…Ñ•É¥…±Q¡•µ”¹ÑåÁ½É…Á¡ä¹‰½‘å5•‘¥Õ´°½±½È€ôÌ¹½¹MÕÉ™…”¤(€€€€€€€€€€€ô(€€€€€€€ô(€€€€€€€ÍÑ…Ñ”¹ÍÑ…ÑÕÌü¹±•ÐìQ•áÐ¡¥Ð°ÍÑå±”€ô5…Ñ•É¥…±Q¡•µ”¹ÑåÁ½É…Á¡ä¹‰½‘åMµ…±°°½±½È€ôÌ¹½¹MÕÉ™…•Y…É¥…¹Ð¤ô(€€€€€€€ÍÑ…Ñ”¹ÍÉ••¹±½Õü¹±•ÐìÉ½Ü€´øMÉ••¹±½Õ‘MÝ¥Ñ ¡É½Ü°ÍÑ…Ñ”¹ÍÉ••¹±½Õ‘½¹™¥É´°€…ÍÑ…Ñ”¹‰ÕÍä°½¹MÉ••¹±½Õ°½¹MÉ••¹±½Õ‘½¹™¥É´°½¹MÉ••¹±½Õ‘…¹•°¤ô(€€€€€€€=ÕÑ±¥¹•‘Q•áÑ¥•± (€€€€€€€€€€€Ù…±Õ”€ôÍÑ…Ñ”¹¥¹ÁÕÐ°(€€€€€€€€€€€½¹Y…±Õ•¡…¹”€ô½¹%¹ÁÕÐ°(€€€€€€€€€€€•¹…‰±•€ô€…ÍÑ…Ñ”¹‰ÕÍä°(€€€€€€€€€€€Á±…•¡½±‘•È€ôìQ•áÐ ‰Í¬€‘¹…µ—Š˜ˆ°µ…á1¥¹•Ì€ô€Ä°½Ù•É™±½Ü€ôQ•áÑ=Ù•É™±½Ü¹±±¥ÁÍ¥Ì¤ô°(€€€€€€€€€€€µ…á1¥¹•Ì€ô€Ð°(€€€€€€€€€€€­•å‰½…É‘=ÁÑ¥½¹Ì€ô-•å‰½…É‘=ÁÑ¥½¹Ì¡¥µ•Ñ¥½¸€ô%µ•Ñ¥½¸¹M•¹¤°(€€€€€€€€€€€­•å‰½…É‘Ñ¥½¹Ì€ô-•å‰½…É‘Ñ¥½¹Ì¡½¹M•¹€ôì½¹Í¬ ¤ô¤°(€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹™¥±±5…á]¥‘Ñ  ¤°(€€€€€€€€¤(€€€€€€€€¼¼±°€ÄÈ‰Õ¥±Ðµ¥¸µ…É½Ì€¬Ñ½¹”€˜ÍÑÉÕÑÕÉ•)M=8¡¥ÁÌ€ ŒÄÄÔ°€ŒÈÀÀ€¼!$´äÄ¤è(€€€€€€€€¼¼=¹”ÍÉ½±±¥¹œÉ½Ü°Í¼Ñ¡”¡¥ÁÌ¹•Ù•ÈÝÉ…À…¹ÁÕÍ Ñ¡”…Ñ¥½¸É½Ü½ÕÐ½˜Ñ¡”…ÁÁ•Á…¹•°¸(€€€€€€€I½Ü¡5½‘¥™¥•È¹¡½É¥é½¹Ñ…±MÉ½±°¡É•µ•µ‰•ÉMÉ½±±MÑ…Ñ” ¤¤°¡½É¥é½¹Ñ…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤¤ì(€€€€€€€€€€€=Ù•É±…å5…É½Ì¹11}5I=L¹™½É… ì´€´ø(€€€€€€€€€€€€€€€Ù…°½¸€ôÍÑ…Ñ”¹Í•±•Ñ•‘5…É¼€ôô´(€€€€€€€€€€€€€€€Ù…°±…‰•°€ô=Ù•É±…å5…É½Ì¹±…‰•°¡´¤(€€€€€€€€€€€€€€€A¥±±	ÕÑÑ½¸ (€€€€€€€€€€€€€€€€€€€±…‰•°°(€€€€€€€€€€€€€€€€€€€½¹±¥¬€ôì½¹5…É¼¡¥˜€¡½¸¤¹Õ±°•±Í”´¤ô°(€€€€€€€€€€€€€€€€€€€™¥±±•€ô½¸°(€€€€€€€€€€€€€€€€€€€•¹…‰±•€ô€…ÍÑ…Ñ”¹‰ÕÍä°(€€€€€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹Í•µ…¹Ñ¥Ìì(€€€€€€€€€€€€€€€€€€€€€€€½¹Ñ•¹Ñ•ÍÉ¥ÁÑ¥½¸€ô€ˆ‘±…‰•°µ…É¼ˆ(€€€€€€€€€€€€€€€€€€€€€€€Í•±•Ñ•€ô½¸(€€€€€€€€€€€€€€€€€€€ô°(€€€€€€€€€€€€€€€€¤(€€€€€€€€€€€ô(€€€€€€€€€€€Ù…°Ñ½¹•9…µ”€ôÍÑ…Ñ”¹Ñ½¹”¹¹…µ”¹±½Ý•É…Í” ¤¹É•Á±…•¥ÉÍÑ¡…Èì¥Ð¹ÕÁÁ•É…Í” ¤ô(€€€€€€€€€€€A¥±±	ÕÑÑ½¸ (€€€€€€€€€€€€€€€€‰Q½¹”è€‘Ñ½¹•9…µ”ˆ°(€€€€€€€€€€€€€€€½¹±¥¬€ôì(€€€€€€€€€€€€€€€€€€€Ù…°•¹ÑÉ¥•Ì€ôQ½¹”¹•¹ÑÉ¥•Ì(€€€€€€€€€€€€€€€€€€€½¹Q½¹”¡•¹ÑÉ¥•Íl¡ÍÑ…Ñ”¹Ñ½¹”¹½É‘¥¹…°€¬€Ä¤€”•¹ÑÉ¥•Ì¹Í¥é•t¤(€€€€€€€€€€€€€€€ô°(€€€€€€€€€€€€€€€™¥±±•€ôÍÑ…Ñ”¹Ñ½¹”€„ôQ½¹”¹9UQI0¸(€€€€€€€€€€€€€€€•¹…‰±•€ô€…ÍÑ…Ñ”¹‰ÕÍä°(€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹Í•µ…¹Ñ¥Ìì(€€€€€€€€€€€€€€€€€€€½¹Ñ•¹Ñ•ÍÉ¥ÁÑ¥½¸€ô€‰Q½¹”è€‘Ñ½¹•9…µ”ˆ(€€€€€€€€€€€€€€€€€€€Í•±•Ñ•€ôÍÑ…Ñ”¹Ñ½¹”€„ôQ½¹”¹9UQI0(€€€€€€€€€€€€€€€ô°(€€€€€€€€€€€€¤(€€€€€€€€€€€A¥±±	ÕÑÑ½¸ (€€€€€€€€€€€€€€€€‰)M=8ˆ°(€€€€€€€€€€€€€€€½¹±¥¬€ôì½¹MÑÉÕÑÕÉ•‘)Í½¸ …ÍÑ…Ñ”¹ÍÑÉÕÑÕÉ•‘)Í½¸¤ô°(€€€€€€€€€€€€€€€™¥±±•€ôÍÑ…Ñ”¹ÍÑÉÕÑÕÉ•‘)Í½¸°(€€€€€€€€€€€€€€€•¹…‰±•€ô€…ÍÑ…Ñ”¹‰ÕÍä°(€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹Í•µ…¹Ñ¥Ìì(€€€€€€€€€€€€€€€€€€€½¹Ñ•¹Ñ•ÍÉ¥ÁÑ¥½¸€ô€‰MÑÉÕÑÕÉ•)M=8½ÕÑÁÕÐˆ(€€€€€€€€€€€€€€€€€€€Í•±•Ñ•€ôÍÑ…Ñ”¹ÍÑÉÕÑÕÉ•‘)Í½¸(€€€€€€€€€€€€€€€ô°(€€€€€€€€€€€€¤(€€€€€€€ô(€€€€€€€€¼¼]¥Ñ …¸…¹ÍÝ•ÈÑ¡”É½Ü¡½±‘ÌÕÀÑ¼™¥Ù”Á¥±±Ì°µ½É”Ñ¡…¸„Á¡½¹”ÌÝ¥‘Ñ èÑ¡”±•™ÐÉ½ÕÀ(€€€€€€€€¼¼ÍÉ½±±Ì€¡±¥­”Ñ¡”¡¥ÀÉ½Ü…‰½Ù”¤…¹!¥‘”ÍÑ…åÌÁ¥¹¹•½¸Ñ¡”É¥¡Ð¸(€€€€€€€I½Ü¡5½‘¥™¥•È¹™¥±±5…á]¥‘Ñ  ¤°Ù•ÉÑ¥…±±¥¹µ•¹Ð€ô±¥¹µ•¹Ð¹•¹Ñ•ÉY•ÉÑ¥…±±ä¤ì(€€€€€€€€€€€I½Ü (€€€€€€€€€€€€€€€5½‘¥™¥•È¹Ý•¥¡Ð Å˜¤¹¡½É¥é½¹Ñ…±MÉ½±°¡É•µ•µ‰•ÉMÉ½±±MÑ…Ñ” ¤¤°(€€€€€€€€€€€€€€€¡½É¥é½¹Ñ…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤°(€€€€€€€€€€€€¤ì(€€€€€€€€€€€€€€€¥˜€¡ÍÑ…Ñ”¹‰ÕÍä¤A¥±±	ÕÑÑ½¸ ‰…¹•°ˆ°½¹…¹•°°™¥±±•€ôÑÉÕ”¤(€€€€€€€€€€€€€€€•±Í”A¥±±	ÕÑÑ½¸ ‰Í¬ˆ°½¹Í¬°™¥±±•€ôÑÉÕ”°•¹…‰±•€ôÍÑ…Ñ”¹¥¹ÁÕÐ¹¥Í9½Ñ	±…¹¬ ¤¤(€€€€€€€€€€€€€€€¥˜€¡ÍÑ…Ñ”¹…¹ÍÝ•È€„ô¹Õ±°€˜˜€…ÍÑ…Ñ”¹‰ÕÍä¤ì(€€€€€€€€€€€€€€€€€€€¥˜€ …ÍÑ…Ñ”¹…¹ÍÝ•É%ÍÉÉ½È¤ì(€€€€€€€€€€€€€€€€€€€€€€€A¥±±	ÕÑÑ½¸ (€€€€€€€€€€€€€€€€€€€€€€€€€€€¥˜€¡ÍÑ…Ñ”¹ÍÁ•…­¥¹œ¤€‰MÑ½Àˆ•±Í”€‰MÁ•…¬ˆ°½¹MÁ•…¬°(€€€€€€€€€€€€€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹Í•µ…¹Ñ¥Ìì½¹Ñ•¹Ñ•ÍÉ¥ÁÑ¥½¸€ô¥˜€¡ÍÑ…Ñ”¹ÍÁ•…­¥¹œ¤€‰MÑ½ÀÉ•…‘¥¹œ…±½Õˆ•±Í”€‰I•……¹ÍÝ•È…±½Õˆô°(€€€€€€€€€€€€€€€€€€€€€€€€¤(€€€€€€€€€€€€€€€€€€€ô(€€€€€€€€€€€€€€€€€€€A¥±±	ÕÑÑ½¸ ‰½Áäˆ°½¹½Áä¤(€€€€€€€€€€€€€€€ô(€€€€€€€€€€€€€€€A¥±±	ÕÑÑ½¸ ‰=Á•¸…ÁÀˆ°½¹=Á•¹ÁÀ¤(€€€€€€€€€€€ô(€€€€€€€€€€€MÁ…•È¡5½‘¥™¥•È¹Ý¥‘Ñ  à¹‘À¤¤(€€€€€€€€€€€€¼¼±½¹œ¹…µ”Ý½Õ±ÁÕÍ Ñ¡”Á¥±±Ì½™˜Ñ¡”É½ÜèÁ…ÍÐ!%}1	1}5`¥Ð¥Ì©ÕÍÐ€‰!¥‘”ˆ¸(€€€€€€€€€€€A¥±±	ÕÑÑ½¸¡¥˜€¡¹…µ”¹±•¹Ñ €ðô!%}1	1}5`¤€‰!¥‘”€‘¹…µ”ˆ•±Í”€‰!¥‘”ˆ°½¹!¥‘”¤(€€€€€€€ô(€€€ô)ô((¼¨¨(€¨=¹”±¥¹”Õ¹‘•ÈÑ¡”ÍÑ…ÑÕÌèµ…äÑ¡¥Ì…ÁÀÌÍÉ••¸Ñ•áÐ¼Ñ¼=Á•¸]•‰U$€ ŒÄÈÌ¤üQÕÉ¹¥¹œ¥Ð½¸Í¡½ÝÌÑ¡”(€¨Ý…É¹¥¹œ™¥ÉÍÐ…¹¹••‘Ì±±½ÜìÑÕÉ¹¥¹œ¥Ð½™˜¥Ì½¹”Ñ…À¸(€¨¼)½µÁ½Í…‰±”)ÁÉ¥Ù…Ñ”™Õ¸MÉ••¹±½Õ‘MÝ¥Ñ  (€€€É½ÜèMÉ••¹±½Õ‘I½Ü°(€€€½¹™¥Éµ¥¹œè	½½±•…¸°(€€€•¹…‰±•è	½½±•…¸°(€€€½¹Q½±”è€¡	½½±•…¸¤€´øU¹¥Ð°(€€€½¹½¹™¥É´è€ ¤€´øU¹¥Ð°(€€€½¹…¹•°è€ ¤€´øU¹¥Ð°(¤ì(€€€Ù…°Ì€ô5…Ñ•É¥…±Q¡•µ”¹½±½ÉM¡•µ”(€€€¥˜€¡½¹™¥Éµ¥¹œ¤ì(€€€€€€€½±Õµ¸ (€€€€€€€€€€€5½‘¥™¥•È(€€€€€€€€€€€€€€€€¹™¥±±5…á]¥‘Ñ  ¤(€€€€€€€€€€€€€€€€¹±¥À¡I½Õ¹‘•‘½É¹•ÉM¡…Á” ÄÈ¹‘À¤¤(€€€€€€€€€€€€€€€€¹‰…­É½Õ¹¡Ì¹ÍÕÉ™…•½¹Ñ…¥¹•É!¥ ¤(€€€€€€€€€€€€€€€€¹Á…‘‘¥¹œ ÄÀ¹‘À¤°(€€€€€€€€€€€Ù•ÉÑ¥…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤°(€€€€€€€€¤ì(€€€€€€€€€€€Q•áÐ¡MÉ••¹±½Õ¹Ý…É¹¥¹œ¡É½Ü¹…ÁÁ9…µ”¤°ÍÑå±”€ô5…Ñ•É¥…±Q¡•µ”¹ÑåÁ½É…Á¡ä¹‰½‘åMµ…±°°½±½È€ôÌ¹½¹MÕÉ™…”¤(€€€€€€€€€€€I½Ü¡¡½É¥é½¹Ñ…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤¤ì(€€€€€€€€€€€€€€€A¥±±	ÕÑÑ½¸ (€€€€€€€€€€€€€€€€€€€€‰±±½Üˆ°½¹½¹™¥É´°™¥±±•€ôÑÉÕ”°(€€€€€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹Í•µ…¹Ñ¥Ìì½¹Ñ•¹Ñ•ÍÉ¥ÁÑ¥½¸€ô€‰±±½Ü€‘íÉ½Ü¹…ÁÁ9…µ•ôÌÍÉ••¸½¸=Á•¸]•‰U$ˆô°(€€€€€€€€€€€€€€€€¤(€€€€€€€€€€€€€€€A¥±±	ÕÑÑ½¸ ‰…¹•°ˆ°½¹…¹•°¤(€€€€€€€€€€€ô(€€€€€€€ô(€€€ô•±Í”ì(€€€€€€€I½Ü¡5½‘¥™¥•È¹™¥±±5…á]¥‘Ñ  ¤°Ù•ÉÑ¥…±±¥¹µ•¹Ð€ô±¥¹µ•¹Ð¹•¹Ñ•ÉY•ÉÑ¥…±±ä¤ì(€€€€€€€€€€€Q•áÐ (€€€€€€€€€€€€€€€€ˆ‘íÉ½Ü¹…ÁÁ9…µ•ôÍÉ••¸Ñ¼=Á•¸]•‰U$ˆ°(€€€€€€€€€€€€€€€ÍÑå±”€ô5…Ñ•É¥…±Q¡•µ”¹ÑåÁ½É…Á¡ä¹‰½‘åMµ…±°°½±½È€ôÌ¹½¹MÕÉ™…•Y…É¥…¹Ð°(€€€€€€€€€€€€€€€µ…á1¥¹•Ì€ô€Ä°½Ù•É™±½Ü€ôQ•áÑ=Ù•É™±½Ü¹±±¥ÁÍ¥Ì°µ½‘¥™¥•È€ô5½‘¥™¥•È¹Ý•¥¡Ð Å˜¤°(€€€€€€€€€€€€¤(€€€€€€€€€€€MÁ…•È¡5½‘¥™¥•È¹Ý¥‘Ñ  à¹‘À¤¤(€€€€€€€€€€€A¥±±	ÕÑÑ½¸ (€€€€€€€€€€€€€€€¥˜€¡É½Ü¹…±±½Ý•¤€‰=¸ˆ•±Í”€‰=™˜ˆ°ì½¹Q½±” …É½Ü¹…±±½Ý•¤ô°™¥±±•€ôÉ½Ü¹…±±½Ý•°•¹…‰±•€ô•¹…‰±•°(€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È¹Í•µ…¹Ñ¥Ìì(€€€€€€€€€€€€€€€€€€€½¹Ñ•¹Ñ•ÍÉ¥ÁÑ¥½¸€ô€‰M•¹€‘íÉ½Ü¹…ÁÁ9…µ•ôÌÍÉ••¸Ñ¼=Á•¸]•‰U$ˆ(€€€€€€€€€€€€€€€€€€€Í•±•Ñ•€ôÉ½Ü¹…±±½Ý•(€€€€€€€€€€€€€€€ô°(€€€€€€€€€€€€¤(€€€€€€€ô(€€€ô)ô((¼¨¨1½¹•ÍÐ¹…µ”Ñ¡…ÐÍÑ¥±°™¥ÑÌ¥¸Ñ¡”Á…¹•°Ì€‰!¥‘”€ñ¹…µ”øˆÁ¥±°¸€¨¼)ÁÉ¥Ù…Ñ”½¹ÍÐÙ…°!%}1	1}5`€ô€ÄÈ(