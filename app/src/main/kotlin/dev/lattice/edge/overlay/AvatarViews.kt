package dev.lattice.edge.overlay

import android.graphics.RuntimeShader
import android.os.Build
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
import androidx.compose.ui.graphics.ShaderBrush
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
import dev.lattice.edge.avatar.HexCoreState
import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.screen.ScreenCloud
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.theme.HexCoreTokens
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.palette
import androidx.compose.runtime.remember
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Candy palette from the Candy Cockpit deck (mint, grape, pink). */
private val Grape = Color(0xFF7C5CFF)
private val Pink = Color(0xFFFF5C9E)
private val Mint = Color(0xFF19C37D)
private val Ink = Color(0xFF1D1430)

private val HexDeepGunmetal = HexCoreTokens.deepGunmetal
private val HexGunmetal = HexCoreTokens.gunmetal
private val HexCyan = HexCoreTokens.cyan
private val HexViolet = HexCoreTokens.violet
private val HexIce = HexCoreTokens.ice

/**
 * Single-pass AGSL holographic shader for API 33+ (Android 13+).
 * Enforces the [HexCoreState.BLOOM_CAP] (`0.26f`) ceiling and stays within the
 * `< 8.3ms` 120Hz frame budget (no multi-pass blur or texture loops).
 */
const val HEXCORE_HOLOGRAPHIC_AGSL = """
    uniform float2 uResolution;
    uniform float uTime;
    uniform float uBloom;
    uniform float uMode;
    uniform float uLevel;
    layout(color) uniform half4 uDeepGunmetal;
    layout(color) uniform half4 uGunmetal;
    layout(color) uniform half4 uCyan;
    layout(color) uniform half4 uViolet;
    layout(color) uniform half4 uIce;

    half4 main(float2 fragCoord) {
        float minDim = max(min(uResolution.x, uResolution.y), 1.0);
        float2 uv = (fragCoord - 0.5 * uResolution) / minDim;
        float r = length(uv) * 2.0;
        float theta = atan(uv.y, uv.x);

        float wellMask = 1.0 - smoothstep(0.84, 0.94, r);
        half4 baseWell = mix(uGunmetal, uDeepGunmetal, half(clamp(r * 0.95, 0.0, 1.0)));

        // Thin-film holographic interference modulated by the 5 HexCoreState modes
        float prismPhase = theta * 3.0 + uTime * (1.2 + 0.35 * uMode) - r * 4.2;
        float prismWave = 0.5 + 0.5 * sin(prismPhase);
        half4 prismTint = mix(uCyan, uViolet, half(prismWave));
        prismTint = mix(prismTint, uIce, half(0.25 * (0.5 + 0.5 * cos(theta * 2.0 - uTime))));

        // Capped <= 0.26f radial bloom halo around the hex core
        float cappedBloom = min(uBloom, 0.26);
        float ringDist = abs(r - (0.48 + 0.05 * uLevel));
        float halo = exp(-ringDist * ringDist * 14.0) * cappedBloom;
        float coreGlow = exp(-r * r * 6.5) * (cappedBloom * 0.72);

        // Mode 4 (ERROR) shifts emphasis toward violet/ice alert pulse without exceeding bloom cap
        float alertBias = step(3.5, uMode) * 0.25;
        half4 holo = mix(prismTint, uViolet, half(alertBias));

        half3 rgb = baseWell.rgb + holo.rgb * half(halo + coreGlow);
        return half4(rgb * half(wellMask), half(wellMask));
    }
"""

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
    /**
     * Live loudness 0..1 (mic, Val's voice) for the HexCore waveform rings, read in the draw phase so a level
     * change only redraws; null = rings follow [mood] only.
     */
    level: (() -> Float)? = null,
    nextFrame: Int = frame,
    frameBlend: Float = 0f,
    outgoingPose: AvatarPose? = null,
    outgoingFrame: Int = 0,
    crossfadeAlpha: Float = 0f,
) {
    val effectiveMode = when {
        avatarMode == AvatarMode.SPRITE && atlas != null -> AvatarMode.SPRITE
        avatarMode == AvatarMode.HEXCORE -> AvatarMode.HEXCORE
        avatarMode == AvatarMode.ORB -> AvatarMode.ORB
        atlas != null -> AvatarMode.SPRITE
        else -> AvatarMode.ORB
    }

    if (effectiveMode == AvatarMode.HEXCORE) {
        HexCoreAvatar(name = name, pose = pose, mood = mood, size = size, modifier = modifier, level = level)
        return
    }

    Box(
        modifier
            .size(size)
            .semantics { contentDescription = "$name, ${pose.label}" },
    ) {
        Canvas(Modifier.size(size)) {
            if (effectiveMode == AvatarMode.SPRITE && atlas != null) {
                drawAtlasPortrait(
                    atlas = atlas,
                    pose = pose,
                    frame = frame,
                    nextFrame = nextFrame,
                    frameBlend = frameBlend,
                    outgoingPose = outgoingPose,
                    outgoingFrame = outgoingFrame,
                    crossfadeAlpha = crossfadeAlpha,
                )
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
    level: (() -> Float)? = null,
) {
    val reduced = rememberReducedMotion() || LocalInspectionMode.current
    val moodPalette = mood.palette()
    val hexState = HexCoreState.fromPose(pose)
    val agslShader = remember(reduced) {
        if (!reduced && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(HEXCORE_HOLOGRAPHIC_AGSL) }.getOrNull()
        } else {
            null
        }
    }

    val spinDeg: Float
    val wavePhase: Float
    val floatPhase: Float
    if (reduced) {
        spinDeg = 0f
        wavePhase = 0f
        floatPhase = 0f
    } else {
        val transition = rememberInfiniteTransition(label = "hexCore")
        val basePeriodMs = when (mood) {
            InstrumentMood.VFX_CHARGE, InstrumentMood.FAULT -> 4200
            InstrumentMood.FOCUSED, InstrumentMood.LOCAL_FLOW, InstrumentMood.REMOTE_LINK -> 5800
            InstrumentMood.CAUTION -> 6800
            InstrumentMood.CALM -> 9200
        }
        val spinPeriodMs = (basePeriodMs / hexState.spinRateMultiplier).toInt().coerceAtLeast(2400)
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
                hexState = hexState,
                mood = mood,
                moodLead = moodPalette.lead,
                moodMid = moodPalette.mid,
                spinDeg = spinDeg,
                wavePhase = wavePhase,
                floatPhase = floatPhase,
                reduced = reduced,
                level = level?.invoke(),
                agslShader = agslShader,
            )
            drawStatusDot(pose)
        }
    }
}

private fun DrawScope.drawHexCore(
    pose: AvatarPose,
    hexState: HexCoreState,
    mood: InstrumentMood,
    moodLead: Color,
    moodMid: Color,
    spinDeg: Float,
    wavePhase: Float,
    floatPhase: Float,
    reduced: Boolean,
    level: Float? = null,
    agslShader: RuntimeShader? = null,
) {
    val d = size.minDimension
    val bobY = if (reduced) 0f else sin(floatPhase) * d * 0.028f
    val center = Offset(size.width / 2f, size.height / 2f + bobY)
    val outerR = d * 0.46f
    val bloom = hexState.bloomIntensity.coerceIn(0f, HexCoreState.BLOOM_CAP)

    if (agslShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // API 33+ single-pass AGSL RuntimeShader (< 8.3ms 120Hz budget, 0.26f bloom cap)
        agslShader.setFloatUniform("uResolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        agslShader.setFloatUniform("uTime", wavePhase)
        agslShader.setFloatUniform("uBloom", bloom)
        agslShader.setFloatUniform("uMode", hexState.shaderModeId.toFloat())
        agslShader.setFloatUniform("uLevel", (level ?: 0f).coerceIn(0f, 1f))
        agslShader.setColorUniform("uDeepGunmetal", HexDeepGunmetal.value.toLong())
        agslShader.setColorUniform("uGunmetal", HexGunmetal.value.toLong())
        agslShader.setColorUniform("uCyan", HexCyan.value.toLong())
        agslShader.setColorUniform("uViolet", HexViolet.value.toLong())
        agslShader.setColorUniform("uIce", HexIce.value.toLong())
        drawCircle(
            brush = ShaderBrush(agslShader),
            radius = outerR,
            center = Offset(size.width / 2f, size.height / 2f),
        )
    } else {
        // API 31-32 & reduced-motion radial-gradient fallback with matching 0.26f bloom cap
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(HexGunmetal, HexDeepGunmetal),
                center = center,
                radius = outerR * 1.15f,
            ),
            radius = outerR,
            center = Offset(size.width / 2f, size.height / 2f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    HexCyan.copy(alpha = bloom * 0.72f),
                    HexViolet.copy(alpha = bloom * 0.45f),
                    Color.Transparent,
                ),
                center = center,
                radius = outerR * 0.92f,
            ),
            radius = outerR * 0.92f,
            center = center,
        )
    }

    // Concentric cyan-to-violet waveform rings driven by InstrumentMood
    val ringBrush = Brush.linearGradient(
        colors = listOf(HexCyan, moodLead, HexViolet),
        start = Offset(center.x - outerR, center.y - outerR),
        end = Offset(center.x + outerR, center.y + outerR),
    )
    val outerWaveAmp = when {
        reduced -> 0f
        // Live audio: a whisper of movement in silence, up to twice the fault swing at full voice.
        level != null -> d * (0.006f + 0.046f * level.coerceIn(0f, 1f))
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

private fun DrawScope.drawAtlasPortrait(
    atlas: AvatarSprite,
    pose: AvatarPose,
    frame: Int,
    nextFrame: Int = frame,
    frameBlend: Float = 0f,
    outgoingPose: AvatarPose? = null,
    outgoingFrame: Int = 0,
    crossfadeAlpha: Float = 0f,
) {
    val dst = IntSize(size.width.toInt(), size.height.toInt())
    drawCircle(Brush.linearGradient(listOf(Color(0xFFE6DFFF), Color(0xFFFFE0EE))))
    val fadeOut = crossfadeAlpha.coerceIn(0f, 1f)
    if (outgoingPose != null && fadeOut > 0.001f) {
        val (ox, oy, os) = atlas.layout.portrait(outgoingPose, outgoingFrame).toList()
        drawImage(
            atlas.image,
            srcOffset = IntOffset(ox, oy),
            srcSize = IntSize(os, os),
            dstSize = dst,
            alpha = fadeOut,
            filterQuality = FilterQuality.None,
        )
    }
    val incomingAlpha = if (outgoingPose != null && fadeOut > 0.001f) 1f - fadeOut else 1f
    val blend = frameBlend.coerceIn(0f, 1f)
    val (sx, sy, s) = atlas.layout.portrait(pose, frame).toList()
    if (blend > 0.001f && nextFrame != frame) {
        val (nx, ny, ns) = atlas.layout.portrait(pose, nextFrame).toList()
        drawImage(
            atlas.image,
            srcOffset = IntOffset(sx, sy),
            srcSize = IntSize(s, s),
            dstSize = dst,
            alpha = incomingAlpha * (1f - blend),
            filterQuality = FilterQuality.None,
        )
        drawImage(
            atlas.image,
            srcOffset = IntOffset(nx, ny),
            srcSize = IntSize(ns, ns),
            dstSize = dst,
            alpha = incomingAlpha * blend,
            filterQuality = FilterQuality.None,
        )
    } else {
        drawImage(
            atlas.image,
            srcOffset = IntOffset(sx, sy),
            srcSize = IntSize(s, s),
            dstSize = dst,
            alpha = incomingAlpha,
            filterQuality = FilterQuality.None,
        )
    }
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
    nextFrame: Int = frame,
    frameBlend: Float = 0f,
    outgoingPose: AvatarPose? = null,
    outgoingFrame: Int = 0,
    crossfadeAlpha: Float = 0f,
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
        AvatarFace(
            name = name,
            pose = pose,
            frame = frame,
            atlas = atlas,
            size = size - 6.dp,
            avatarMode = avatarMode,
            mood = mood,
            nextFrame = nextFrame,
            frameBlend = frameBlend,
            outgoingPose = outgoingPose,
            outgoingFrame = outgoingFrame,
            crossfadeAlpha = crossfadeAlpha,
        )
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
    /** Quick-macro chip the shown answer was asked with; the Pin pill pins it (#116). */
    val answerMacro: Macro? = null,
    /** Pinned chip (#116): stays selected after each answer until unpinned. Memory only. */
    val pinnedMacro: Macro? = null,
    /** A question is kept in memory for Retry (#116); false hides the Retry pill. */
    val canRetry: Boolean = false,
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
    /** Retry pill (#116): re-send the last question with the same macro. */
    onRetry: () -> Unit = {},
    /** Pin pill (#116): pin or unpin the answer's quick-macro chip. */
    onPin: () -> Unit = {},
    /** Screen-to-Open-WebUI pill (#123): true asks to turn it on (the warning shows first), false turns it off. */
    onScreenCloud: (Boolean) -> Unit = {},
    /** The warning's Allow pill. */
    onScreenCloudConfirm: () -> Unit = {},
    /** The warning's Cancel pill. */
    onScreenCloudCancel: () -> Unit = {},
    avatarMode: AvatarMode = AvatarMode.DEFAULT,
    mood: InstrumentMood = InstrumentMood.CALM,
    nextFrame: Int = frame,
    frameBlend: Float = 0f,
    outgoingPose: AvatarPose? = null,
    outgoingFrame: Int = 0,
    crossfadeAlpha: Float = 0f,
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
            AvatarFace(
                name = name,
                pose = pose,
                frame = frame,
                atlas = atlas,
                size = 44.dp,
                avatarMode = avatarMode,
                mood = mood,
                nextFrame = nextFrame,
                frameBlend = frameBlend,
                outgoingPose = outgoingPose,
                outgoingFrame = outgoingFrame,
                crossfadeAlpha = crossfadeAlpha,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pose.line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PillButton("Close", onClose)
        }
        val answer = state.answer
        if (answer != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(cs.surfaceContainerHigh)
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(answer, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            }
        }
        state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
        state.screenCloud?.let { row -> ScreenCloudSwitch(row, state.screenCloudConfirm, !state.busy, onScreenCloud, onScreenCloudConfirm, onScreenCloudCancel) }
        OutlinedTextField(
            value = state.input,
            onValueChange = onInput,
            enabled = !state.busy,
            placeholder = { Text("Ask $name…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onAsk() }),
            modifier = Modifier.fillMaxWidth(),
        )
        // All 12 built-in macros + tone & structured JSON chips (#115, #200 / CHI-91):
        // One scrolling row, so the chips never wrap and push the action row out of the capped panel.
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OverlayMacros.ALL_MACROS.forEach { m ->
                val on = state.selectedMacro == m
                val label = OverlayMacros.label(m)
                PillButton(
                    label,
                    onClick = { onMacro(if (on) null else m) },
                    filled = on,
                    enabled = !state.busy,
                    modifier = Modifier.semantics {
                        contentDescription = "$label macro"
                        selected = on
                    },
                )
            }
            val toneName = state.tone.name.lowercase().replaceFirstChar { it.uppercase() }
            PillButton(
                "Tone: $toneName",
                onClick = {
                    val entries = Tone.entries
                    onTone(entries[(state.tone.ordinal + 1) % entries.size])
                },
                filled = state.tone != Tone.NEUTRAL,
                enabled = !state.busy,
                modifier = Modifier.semantics {
                    contentDescription = "Tone: $toneName"
                    selected = state.tone != Tone.NEUTRAL
                },
            )
            PillButton(
                "JSON",
                onClick = { onStructuredJson(!state.structuredJson) },
                filled = state.structuredJson,
                enabled = !state.busy,
                modifier = Modifier.semantics {
                    contentDescription = "Structured JSON output"
                    selected = state.structuredJson
                },
            )
        }
        // With an answer the row holds up to five pills, more than a phone's width: the left group
        // scrolls (like the chip row above) and Hide stays pinned on the right.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.busy) PillButton("Cancel", onCancel, filled = true)
                else PillButton("Ask", onAsk, filled = true, enabled = state.input.isNotBlank())
                if (state.answer != null && !state.busy) {
                    if (!state.answerIsError) {
                        PillButton(
                            if (state.speaking) "Stop" else "Speak", onSpeak,
                            modifier = Modifier.semantics { contentDescription = if (state.speaking) "Stop reading aloud" else "Read answer aloud" },
                        )
                    }
                    PillButton("Copy", onCopy)
                    if (state.canRetry) {
                        PillButton("Retry", onRetry, modifier = Modifier.semantics { contentDescription = "Ask the same question again" })
                    }
                    // No Pin on an error row: there is no answer to judge.
                    state.answerMacro?.takeIf { !state.answerIsError }?.let { m ->
                        val pinned = state.pinnedMacro == m
                        val label = OverlayMacros.label(m)
                        PillButton(
                            if (pinned) "Unpin" else "Pin $label", onPin,
                            filled = pinned,
                            modifier = Modifier.semantics {
                                contentDescription = if (pinned) "Unpin $label macro" else "Pin $label macro"
                                selected = pinned
                            },
                        )
                    }
                }
                PillButton("Open app", onOpenApp)
            }
            Spacer(Modifier.width(8.dp))
            // A long name would push the pills off the row: past HIDE_LABEL_MAX it is just "Hide".
            PillButton(if (name.length <= HIDE_LABEL_MAX) "Hide $name" else "Hide", onHide)
        }
    }
}

/**
 * One line under the status: may this app's screen text go to Open WebUI (#123)? Turning it on shows the
 * warning first and needs Allow; turning it off is one tap.
 */
@Composable
private fun ScreenCloudSwitch(
    row: ScreenCloudRow,
    confirming: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    if (confirming) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(cs.surfaceContainerHigh)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(ScreenCloud.warning(row.appName), style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    "Allow", onConfirm, filled = true,
                    modifier = Modifier.semantics { contentDescription = "Allow ${row.appName}'s screen on Open WebUI" },
                )
                PillButton("Cancel", onCancel)
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${row.appName} screen to Open WebUI",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            PillButton(
                if (row.allowed) "On" else "Off", { onToggle(!row.allowed) }, filled = row.allowed, enabled = enabled,
                modifier = Modifier.semantics {
                    contentDescription = "Send ${row.appName}'s screen to Open WebUI"
                    selected = row.allowed
                },
            )
        }
    }
}

/** Longest name that still fits in the panel's "Hide <name>" pill. */
private const val HIDE_LABEL_MAX = 12
