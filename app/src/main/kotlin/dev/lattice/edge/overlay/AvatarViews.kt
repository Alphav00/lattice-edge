package dev.lattice.edge.overlay

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.graphics.drawscope.withTransform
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

/** Hard Dark Aero 2000 bloom alpha ceiling (<= 0.26f). */
private const val HEXCORE_BLOOM_ALPHA_CAP = 0.26f

/**
 * Five semantic chromatic states for the full-spectrum holographic HexCore avatar.
 */
internal enum class HexCoreState(val primary: Color, val accent: Color) {
    IDLE(primary = Color(0xFF38BDF8), accent = Color(0xFF00F0FF)),
    LOCAL_ACTIVE(primary = Color(0xFF10B981), accent = Color(0xFF34D399)),
    REMOTE_ACTIVE(primary = Color(0xFF818CF8), accent = Color(0xFF38BDF8)),
    TOOL_RUNNING(primary = Color(0xFFF59E0B), accent = Color(0xFFFBBF24)),
    ERROR(primary = Color(0xFFF43F5E), accent = Color(0xFFFB7185)),
}

internal fun resolveHexCoreState(pose: AvatarPose, mood: InstrumentMood): HexCoreState = when {
    pose == AvatarPose.ERROR || mood == InstrumentMood.FAULT -> HexCoreState.ERROR
    pose == AvatarPose.GENERATING || pose == AvatarPose.TUNING ||
        mood == InstrumentMood.CAUTION || mood == InstrumentMood.VFX_CHARGE -> HexCoreState.TOOL_RUNNING
    mood == InstrumentMood.LOCAL_FLOW -> HexCoreState.LOCAL_ACTIVE
    mood == InstrumentMood.REMOTE_LINK || mood == InstrumentMood.FOCUSED ||
        pose == AvatarPose.TALK || pose == AvatarPose.WAVE -> HexCoreState.REMOTE_ACTIVE
    else -> HexCoreState.IDLE
}

private const val HEXCORE_HOLOGRAPHIC_AGSL = """
uniform float2 uResolution;
uniform float uTime;
uniform float3 uPrimary;
uniform float3 uAccent;
uniform float uLevel;
uniform float uBloomCap;

half4 main(float2 fragCoord) {
    float minDim = max(min(uResolution.x, uResolution.y), 1.0);
    float2 uv = (fragCoord - 0.5 * uResolution) / minDim;
    float r = length(uv) * 2.0;

    // Dark Aero 2000 (#0B111A) obsidian-gunmetal base
    float3 baseWell = float3(0.043137, 0.066667, 0.101961);
    float3 midWell = float3(0.066667, 0.098039, 0.152941);
    float3 well = mix(midWell, baseWell, clamp(r, 0.0, 1.0));

    // Full-spectrum thin-film holographic interference
    float angle = atan(uv.y, uv.x);
    float phase = r * 2.2 - uTime * 0.25 + sin(angle * 3.0 + uTime * 0.4) * 0.12;
    float3 spectrum = 0.5 + 0.5 * cos(6.28318 * (phase + float3(0.0, 0.33, 0.67)));
    float3 holo = mix(uPrimary, spectrum, 0.45);
    holo = mix(holo, uAccent, 0.30);

    // Hexagonal lattice field + harmonic pulse
    float2 p = abs(uv);
    float hexDist = max(p.x * 0.8660254 + p.y * 0.5, p.y) * 2.0;
    float hexBand = exp(-abs(hexDist - 0.48) * 14.0);
    float coreHalo = exp(-r * r * 3.2) * (0.65 + 0.35 * uLevel);

    float rawBloom = (coreHalo * 0.55 + hexBand * 0.45) * clamp(1.0 - r * 0.72, 0.0, 1.0);
    float cappedBloom = min(rawBloom, uBloomCap);
    float3 rgb = well + holo * cappedBloom;
    float edgeMask = smoothstep(0.98, 0.90, r);
    return half4(rgb * edgeMask, edgeMask);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun createHexCoreShader(): RuntimeShader = RuntimeShader(HEXCORE_HOLOGRAPHIC_AGSL)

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
                drawAtlasPortrait(atlas, pose, frame)
            } else {
                drawOrb(pose, frame)
            }
            drawStatusDot(pose)
        }
    }
}

/**
 * Full-spectrum holographic Lattice HexCore avatar inside concentric waveform rings driven by
 * [mood] and [pose]. Uses an AGSL [RuntimeShader] on API 33+ with a cached [Brush.radialGradient]
 * fallback on API 31-32, zero per-frame DrawScope allocations, and 0% idle CPU when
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
    val coreState = resolveHexCoreState(pose, mood)

    val spinState: State<Float>?
    val waveState: State<Float>?
    val floatState: State<Float>?
    if (reduced) {
        spinState = null
        waveState = null
        floatState = null
    } else {
        val transition = rememberInfiniteTransition(label = "hexCore")
        val spinPeriodMs = when (coreState) {
            HexCoreState.ERROR, HexCoreState.TOOL_RUNNING -> 4200
            HexCoreState.LOCAL_ACTIVE, HexCoreState.REMOTE_ACTIVE -> 5800
            HexCoreState.IDLE -> 9200
        }
        spinState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(spinPeriodMs, easing = LinearEasing), RepeatMode.Restart),
            label = "hexSpin",
        )
        waveState = transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(3400, easing = LinearEasing), RepeatMode.Restart),
            label = "hexWave",
        )
        floatState = transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(2800, easing = LinearEasing), RepeatMode.Restart),
            label = "hexFloat",
        )
    }

    val ring1Path = remember { Path() }
    val ring2Path = remember { Path() }
    val outerHexPath = remember { Path() }
    val innerHexPath = remember { Path() }
    val outerVerts = remember { FloatArray(12) }
    val innerVerts = remember { FloatArray(12) }

    Box(
        modifier
            .size(size)
            .semantics { contentDescription = "$name, ${pose.label}" }
            .drawWithCache {
                val d = this.size.minDimension
                val baseCenter = Offset(this.size.width / 2f, this.size.height / 2f)
                val outerR = d * 0.46f
                val hexR = outerR * 0.56f
                val innerHexR = hexR * 0.52f

                val statePrimary = coreState.primary
                val stateAccent = coreState.accent

                val agslShader = if (!reduced && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    createHexCoreShader()
                } else {
                    null
                }
                val agslBrush = agslShader?.let { ShaderBrush(it) }

                val wellBrush = Brush.radialGradient(
                    colors = listOf(HexGunmetal, HexDeepGunmetal),
                    center = baseCenter,
                    radius = outerR * 1.15f,
                )
                val fallbackBloomBrush = Brush.radialGradient(
                    colors = listOf(
                        statePrimary.copy(alpha = HEXCORE_BLOOM_ALPHA_CAP),
                        stateAccent.copy(alpha = HEXCORE_BLOOM_ALPHA_CAP * 0.5f),
                        Color.Transparent,
                    ),
                    center = baseCenter,
                    radius = outerR * 0.95f,
                )
                val ring1Brush = Brush.linearGradient(
                    colors = listOf(statePrimary, moodPalette.lead, HexViolet),
                    start = Offset(baseCenter.x - outerR, baseCenter.y - outerR),
                    end = Offset(baseCenter.x + outerR, baseCenter.y + outerR),
                )
                val ring2Brush = Brush.linearGradient(
                    colors = listOf(HexViolet, moodPalette.mid, stateAccent),
                    start = Offset(baseCenter.x + outerR, baseCenter.y - outerR),
                    end = Offset(baseCenter.x - outerR, baseCenter.y + outerR),
                )
                val latticeBrush = Brush.verticalGradient(
                    colors = listOf(stateAccent, statePrimary, HexViolet),
                    startY = baseCenter.y - hexR,
                    endY = baseCenter.y + hexR,
                )
                val coreColor = if (coreState == HexCoreState.ERROR) statePrimary else HexIce
                val coreGlowBrush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = HEXCORE_BLOOM_ALPHA_CAP),
                        statePrimary.copy(alpha = HEXCORE_BLOOM_ALPHA_CAP * 0.65f),
                        Color.Transparent,
                    ),
                    center = baseCenter,
                    radius = innerHexR * 0.72f,
                )

                val ring1Stroke = Stroke(width = (d * 0.024f).coerceAtLeast(1.2f), join = StrokeJoin.Round)
                val ring2Stroke = Stroke(width = (d * 0.018f).coerceAtLeast(1f), join = StrokeJoin.Round)
                val spokeWidth = (d * 0.018f).coerceAtLeast(1f)
                val crossWidth = spokeWidth * 0.8f
                val outerHexStroke = Stroke(width = (d * 0.032f).coerceAtLeast(1.5f), join = StrokeJoin.Round)
                val innerHexStroke = Stroke(width = (d * 0.020f).coerceAtLeast(1f), join = StrokeJoin.Round)
                val nodeR = (d * 0.028f).coerceAtLeast(1.4f)
                val coreDotR = (d * 0.055f).coerceAtLeast(2.2f)

                onDrawBehind {
                    val spinDeg = spinState?.value ?: 0f
                    val wavePhase = waveState?.value ?: 0f
                    val floatPhase = floatState?.value ?: 0f
                    val liveLevel = level?.invoke()?.coerceIn(0f, 1f) ?: 0f
                    val bobY = if (reduced) 0f else sin(floatPhase) * d * 0.028f

                    if (agslShader != null && agslBrush != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        agslShader.setFloatUniform("uResolution", this.size.width, this.size.height)
                        agslShader.setFloatUniform("uTime", wavePhase)
                        agslShader.setFloatUniform("uPrimary", statePrimary.red, statePrimary.green, statePrimary.blue)
                        agslShader.setFloatUniform("uAccent", stateAccent.red, stateAccent.green, stateAccent.blue)
                        agslShader.setFloatUniform("uLevel", liveLevel)
                        agslShader.setFloatUniform("uBloomCap", HEXCORE_BLOOM_ALPHA_CAP)
                        drawCircle(brush = agslBrush, radius = outerR, center = baseCenter)
                    } else {
                        drawCircle(brush = wellBrush, radius = outerR, center = baseCenter)
                        drawCircle(brush = fallbackBloomBrush, radius = outerR * 0.95f, center = baseCenter)
                    }

                    val outerWaveAmp = when {
                        reduced -> 0f
                        level != null -> d * (0.006f + 0.046f * liveLevel)
                        coreState == HexCoreState.ERROR || coreState == HexCoreState.TOOL_RUNNING -> d * 0.026f
                        coreState == HexCoreState.IDLE -> d * 0.010f
                        else -> d * 0.018f
                    }
                    val innerWaveAmp = outerWaveAmp * 0.72f

                    populateWaveformRing(ring1Path, baseCenter, outerR * 0.92f, outerWaveAmp, harmonics = 6, phase = wavePhase)
                    populateWaveformRing(ring2Path, baseCenter, outerR * 0.74f, innerWaveAmp, harmonics = 4, phase = -wavePhase * 1.3f)

                    val outerRad = (spinDeg * PI / 180.0).toFloat()
                    val innerRad = ((-spinDeg * 0.65f + 30f) * PI / 180.0).toFloat()
                    populateHexVertices(outerVerts, baseCenter, hexR, outerRad)
                    populateHexVertices(innerVerts, baseCenter, innerHexR, innerRad)
                    populatePolygonPath(outerHexPath, outerVerts)
                    populatePolygonPath(innerHexPath, innerVerts)

                    withTransform({ translate(top = bobY) }) {
                        drawPath(path = ring1Path, brush = ring1Brush, alpha = 0.85f, style = ring1Stroke)
                        drawPath(path = ring2Path, brush = ring2Brush, alpha = 0.65f, style = ring2Stroke)

                        for (i in 0 until 6) {
                            val vx = outerVerts[i * 2]
                            val vy = outerVerts[i * 2 + 1]
                            val nextIdx = ((i + 2) % 6) * 2
                            drawLine(
                                brush = latticeBrush,
                                start = baseCenter,
                                end = Offset(vx, vy),
                                strokeWidth = spokeWidth,
                                alpha = 0.65f,
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                color = statePrimary.copy(alpha = 0.45f),
                                start = Offset(vx, vy),
                                end = Offset(outerVerts[nextIdx], outerVerts[nextIdx + 1]),
                                strokeWidth = crossWidth,
                                cap = StrokeCap.Round,
                            )
                        }

                        drawPath(path = outerHexPath, brush = latticeBrush, style = outerHexStroke)
                        drawPath(path = innerHexPath, color = HexIce.copy(alpha = 0.85f), style = innerHexStroke)

                        for (i in 0 until 6) {
                            drawCircle(
                                color = stateAccent,
                                radius = nodeR,
                                center = Offset(outerVerts[i * 2], outerVerts[i * 2 + 1]),
                            )
                        }

                        drawCircle(brush = coreGlowBrush, radius = innerHexR * 0.72f, center = baseCenter)
                        drawCircle(color = coreColor, radius = coreDotR, center = baseCenter)
                    }

                    drawStatusDot(pose)
                }
            },
    )
}

private fun populateHexVertices(out: FloatArray, center: Offset, radius: Float, angleOffsetRad: Float) {
    for (i in 0 until 6) {
        val a = angleOffsetRad + (i * PI / 3.0).toFloat()
        out[i * 2] = center.x + radius * cos(a)
        out[i * 2 + 1] = center.y + radius * sin(a)
    }
}

private fun populatePolygonPath(path: Path, vertices: FloatArray) {
    path.rewind()
    path.moveTo(vertices[0], vertices[1])
    for (i in 1 until 6) {
        path.lineTo(vertices[i * 2], vertices[i * 2 + 1])
    }
    path.close()
}

private fun populateWaveformRing(
    path: Path,
    center: Offset,
    baseRadius: Float,
    amplitude: Float,
    harmonics: Int,
    phase: Float,
    steps: Int = 48,
) {
    path.rewind()
    for (i in 0 until steps) {
        val theta = (2.0 * PI * i / steps).toFloat()
        val r = baseRadius + amplitude * sin(harmonics * theta + phase)
        val x = center.x + r * cos(theta)
        val y = center.y + r * sin(theta)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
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
