package dev.lattice.edge.overlay

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.lattice.edge.ui.theme.rememberPowerSaveMode
import dev.lattice.edge.ui.theme.rememberThermalPolicy
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.avatar.physics.FramePacer
import dev.lattice.edge.avatar.physics.TesseractAttractor
import dev.lattice.edge.avatar.physics.TesseractAvatarState
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.palette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.random.Random
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.isActive

private val HexDeepGunmetal = Color(0xFF0B111A)
private val HexGunmetal = Color(0xFF111927)
private val HexCyan = AeroPalette.aqua
private val HexViolet = AeroPalette.violet
private val HexIce = AeroPalette.ice
private val HexBack = Color(0xFF312E81)
private val HexHot = Color(0xFFE0FAFF)

/**
 * The procedural Lattice HexCore avatar, now driven by the shared [TesseractAttractor].
 *
 * The 16 bodies, the 32 hypercube edges and the fixed 1/120 s step come from the same pure-Kotlin
 * model as the HTML testbed. This composable only adds the display layer: the lens, depth, trails,
 * rim arcs and the mood palette. It pauses when the lifecycle is not RESUMED and freezes under
 * Reduced motion, as the module requires.
 */
@Composable
internal fun TesseractHexCoreAvatar(
    name: String,
    pose: AvatarPose,
    mood: InstrumentMood,
    size: Dp,
    modifier: Modifier = Modifier,
    level: (() -> Float)? = null,
    showStatusDot: Boolean = true,
) {
    val reduced = rememberReducedMotion() || LocalInspectionMode.current
    val moodPalette = mood.palette()
    val state = remember { TesseractAvatarState() }
    // Per-edge shimmer phase, fixed at start so the bend does not jump between frames.
    val edgeShimmer = remember { FloatArray(TesseractAvatarState.EDGE_COUNT) { Random.nextFloat() } }
    var tick by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The rim wave's phase (one turn per 3.4 s) advances in the same frame loop as the bodies (H4): it was an
    // infinite transition read in composition, which recomposed this avatar every frame and kept running
    // while the avatar was paused. Read only in the draw phase below.
    val wave = remember { floatArrayOf(0f) }
    val pacer = remember { FramePacer() }
    val powerSave = rememberPowerSaveMode()
    val thermal = rememberThermalPolicy()
    val isActiveBurst = pose != AvatarPose.IDLE && pose != AvatarPose.STANDBY && pose != AvatarPose.ERROR
    val targetHz = TesseractAttractor.targetHzFor(isActiveBurst, thermal.ambientTargetHz, thermal.activeTargetHz)
    val shouldPause = reduced || !resumed || powerSave || (thermal.pauseAmbientAnimations && !isActiveBurst) || targetHz <= 0
    LaunchedEffect(shouldPause, targetHz, isActiveBurst) {
        state.reducedMotion = reduced
        state.paused = shouldPause
        pacer.reset()
        if (shouldPause) return@LaunchedEffect

        // The first frame only sets the clock. A long pause never replays: the effect restarts
        // with a fresh clock when the avatar comes back.
        var last = withFrameNanos { it }
        val pace = if (isActiveBurst) 1.0 else TesseractAttractor.IDLE_PACE
        while (isActive) {
            withFrameNanos { now ->
                val rawDt = ((now - last) / 1_000_000_000.0).coerceIn(0.001, 0.05)
                last = now
                val dt = pacer.shouldStep(rawDt, targetHz)
                if (dt > 0.0) {
                    state.advance(dt, pace)
                    wave[0] = ((wave[0] + dt * WAVE_RAD_PER_S) % TWO_PI).toFloat()
                    tick++
                }
            }
        }
    }

    Canvas(
        modifier
            .size(size)
            .semantics { contentDescription = "$name, ${pose.label}" },
    ) {
        drawTesseractAvatar(
            state = state,
            pose = pose,
            mood = mood,
            moodLead = moodPalette.lead,
            moodMid = moodPalette.mid,
            wavePhase = if (reduced) 0f else wave[0],
            reduced = reduced,
            level = level?.invoke(),
            tick = tick,
            edgeShimmer = edgeShimmer,
        )
        if (showStatusDot) drawStatusDot(pose)
    }
}

/**
 * The well behind the rings (Chi 2026-12-19): dark, but still see-through. The core is 90%, the inner circle
 * keeps at least [WELL_INNER], and the outer shell [WELL_OUTER], with a smooth fall between them.
 */
internal const val WELL_CORE = 0.90f
internal const val WELL_INNER = 0.70f
internal const val WELL_OUTER = 0.40f
private const val CORE_END = 0.16f
private const val SHOULDER_END = 0.30f
private const val INNER_END = 0.60f

/** Well opacity at [fraction] of the outer radius (0 = centre, 1 = rim). */
internal fun wellAlpha(fraction: Float): Float {
    val f = fraction.coerceIn(0f, 1f)
    return when {
        f <= CORE_END -> WELL_CORE
        f <= SHOULDER_END -> {
            val t = (f - CORE_END) / (SHOULDER_END - CORE_END)
            WELL_CORE + (WELL_INNER - WELL_CORE) * (t * t * (3f - 2f * t))
        }
        f <= INNER_END -> WELL_INNER
        else -> WELL_INNER + (WELL_OUTER - WELL_INNER) * ((f - INNER_END) / (1f - INNER_END))
    }
}

private val WELL_STOPS = floatArrayOf(0f, CORE_END, 0.23f, SHOULDER_END, 0.45f, INNER_END, 0.8f, 1f)

private fun DrawScope.drawTesseractAvatar(
    state: TesseractAvatarState,
    pose: AvatarPose,
    mood: InstrumentMood,
    moodLead: Color,
    moodMid: Color,
    wavePhase: Float,
    reduced: Boolean,
    level: Float?,
    tick: Int,
    edgeShimmer: FloatArray,
) {
    val d = size.minDimension
    val center = Offset(size.width / 2f, size.height / 2f)
    val outerR = d * 0.46f
    val emblemR = d * 0.31f

    // Well: solid core, at least 70% in the inner circle, 40% at the outer shell (Chi 2026-12-19: the 30% well
    // was too see-through).
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = WELL_STOPS.map { st ->
                st to (if (st <= CORE_END) HexDeepGunmetal else HexGunmetal).copy(alpha = wellAlpha(st))
            }.toTypedArray(),
            center = center,
            radius = outerR,
        ),
        radius = outerR,
        center = center,
    )

    // Concentric cyan-to-violet waveform rings driven by InstrumentMood and the live level.
    val ringBrush = Brush.linearGradient(
        colors = listOf(HexCyan, moodLead, HexViolet),
        start = Offset(center.x - outerR, center.y - outerR),
        end = Offset(center.x + outerR, center.y + outerR),
    )
    val outerWaveAmp = when {
        reduced -> 0f
        level != null -> d * (0.006f + 0.046f * level.coerceIn(0f, 1f))
        mood == InstrumentMood.FAULT || mood == InstrumentMood.VFX_CHARGE -> d * 0.026f
        mood == InstrumentMood.CALM -> d * 0.010f
        else -> d * 0.018f
    }
    val ring1 = buildWaveformRing(center, outerR * 0.92f, outerWaveAmp, harmonics = 6, phase = wavePhase)
    val ring2 = buildWaveformRing(center, outerR * 0.74f, outerWaveAmp * 0.72f, harmonics = 4, phase = -wavePhase * 1.3f)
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

    // Containment ring at the emblem radius.
    drawCircle(
        color = HexIce.copy(alpha = 0.18f),
        radius = emblemR,
        center = center,
        style = Stroke(width = (d * 0.004f).coerceAtLeast(1f)),
    )

    val bloom = if (reduced) minOf(0.12f, TesseractAvatarState.BLOOM_CAP) else TesseractAvatarState.BLOOM_CAP

    // Event Horizon void, behind the lattice: a black singularity, a hot ring and a dim halo.
    // Same look as the HTML testbed (out/hexcore-tesseract-testbed.html).
    drawEventHorizon(center, emblemR, moodLead, moodMid, bloom, reduced, tick)
    val edgeBase = lerp(HexCyan, HexViolet, 0.5f)
    val nodeCore = if (pose == AvatarPose.ERROR) Color(pose.dot) else HexIce
    val lineScale = (d / 580f).coerceAtLeast(0.8f)
    val edges = TesseractAttractor.EDGES

    // Edges: faint lattice, plasma on high-tension edges.
    for (e in 0 until TesseractAvatarState.EDGE_COUNT) {
        val a = edges[e * 2]
        val b = edges[e * 2 + 1]
        val tension = state.edgeTension[e]
        val depth = 0.5f * (state.nodeDepth[a] + state.nodeDepth[b])
        val x1 = center.x + state.nodeX[a] * emblemR
        val y1 = center.y - state.nodeY[a] * emblemR
        val x2 = center.x + state.nodeX[b] * emblemR
        val y2 = center.y - state.nodeY[b] * emblemR
        if (tension > 0.20f) {
            val color = lerp(edgeBase, nodeCore, 0.35f + 0.45f * tension)
            drawLine(
                color = color.copy(alpha = 0.22f + 0.58f * tension),
                start = Offset(x1, y1),
                end = Offset(x2, y2),
                strokeWidth = (if (tension > 0.45f) 2.0f else 1.2f) * lineScale,
                cap = StrokeCap.Round,
            )
        } else {
            val color = lerp(HexBack, lerp(edgeBase, HexIce, 0.25f), 0.35f + 0.55f * depth)
            drawLine(
                color = color.copy(alpha = 0.10f + 0.17f * depth),
                start = Offset(x1, y1),
                end = Offset(x2, y2),
                strokeWidth = (d * 0.002f).coerceAtLeast(1f),
            )
        }
        // Heat shimmer on every near edge, as in the HTML testbed: it follows depth, not tension.
        if (!reduced && depth > 0.45f) {
            val heat = (depth - 0.45f) / 0.55f
            drawHeatShimmer(x1, y1, x2, y2, heat, bloom, edgeShimmer[e], lineScale)
        }
    }

    // Comet trails, sampled at 30 Hz of simulated time.
    if (!reduced) {
        for (i in 0 until TesseractAvatarState.NODE_COUNT) {
            val n = state.trailCount[i]
            if (n < 2) continue
            val speedNorm = ((state.nodeSpeed[i] - 0.12f) / 0.95f).coerceIn(0f, 1f)
            val gain = 0.30f + 0.70f * speedNorm
            val base = if (i < TesseractAvatarState.NODE_COUNT / 2) moodMid else moodLead
            for (t in 1 until n) {
                val frac = t / (n - 1).toFloat()
                val color = depthColor(base, state.trailDepth[i][t])
                drawLine(
                    color = color.copy(alpha = 0.92f * frac.pow(1.35f) * gain),
                    start = Offset(
                        center.x + state.trailX[i][t - 1] * emblemR,
                        center.y - state.trailY[i][t - 1] * emblemR,
                    ),
                    end = Offset(
                        center.x + state.trailX[i][t] * emblemR,
                        center.y - state.trailY[i][t] * emblemR,
                    ),
                    strokeWidth = (if (frac > 0.66f) 2.0f else 1.0f) * lineScale,
                    cap = StrokeCap.Round,
                )
            }
        }
    }

    // Nodes, far to near (painter's algorithm).
    val order = (0 until TesseractAvatarState.NODE_COUNT).sortedBy { state.nodeDepth[it] }
    val jitterX = if (pose == AvatarPose.ERROR && !reduced) sin(tick * 2.3f) * d * 0.008f else 0f
    val jitterY = if (pose == AvatarPose.ERROR && !reduced) cos(tick * 1.9f) * d * 0.008f else 0f
    for (i in order) {
        val depth = state.nodeDepth[i]
        val px = center.x + state.nodeX[i] * emblemR + jitterX
        val py = center.y - state.nodeY[i] * emblemR + jitterY
        val radius = d * (0.016f + 0.020f * depth)
        val base = if (i < TesseractAvatarState.NODE_COUNT / 2) moodMid else moodLead
        val color = depthColor(base, depth)
        drawCircle(
            color = color.copy(alpha = bloom * (0.18f + 0.22f * depth)),
            radius = radius * 3.2f,
            center = Offset(px, py),
        )
        drawCircle(
            color = color.copy(alpha = 0.80f + 0.18f * depth),
            radius = radius,
            center = Offset(px, py),
        )
        drawCircle(
            color = nodeCore.copy(alpha = 0.40f + 0.50f * depth),
            radius = radius * 0.42f,
            center = Offset(px, py),
        )
    }

    // Frame-graze resonance arcs on the containment ring.
    for (i in 0 until state.rimCount) {
        val intensity = state.rimIntensity[i]
        val half = ((9.0f + 19.0f * intensity) * PI.toFloat()) / 180f
        val startDeg = (state.rimAngle[i] - half) * 180f / PI.toFloat()
        val sweepDeg = half * 2f * 180f / PI.toFloat()
        drawArc(
            color = lerp(moodLead, moodMid, 0.5f).copy(alpha = minOf(bloom, 0.24f * intensity)),
            startAngle = startDeg,
            sweepAngle = sweepDeg,
            useCenter = false,
            topLeft = Offset(center.x - emblemR, center.y - emblemR),
            size = Size(emblemR * 2f, emblemR * 2f),
            style = Stroke(width = 7f * lineScale, cap = StrokeCap.Round),
        )
        drawArc(
            color = lerp(moodLead, nodeCore, 0.45f).copy(alpha = 0.95f * intensity),
            startAngle = startDeg,
            sweepAngle = sweepDeg,
            useCenter = false,
            topLeft = Offset(center.x - emblemR, center.y - emblemR),
            size = Size(emblemR * 2f, emblemR * 2f),
            style = Stroke(width = (if (intensity > 0.55f) 3.0f else 2.0f) * lineScale, cap = StrokeCap.Round),
        )
    }
}

/**
 * One faint bent line over a near edge, like hot air over a road.
 *
 * Cheap: one path with three segments and no allocation beyond the path. The alpha stays under
 * [bloom] and fades with depth, so only the nearest edges shimmer.
 */
private fun DrawScope.drawHeatShimmer(
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    heat: Float,
    bloom: Float,
    phase: Float,
    lineScale: Float,
) {
    val dx = x2 - x1
    val dy = y2 - y1
    val len = kotlin.math.hypot(dx, dy)
    if (len < 1e-3f) return
    val nx = -dy / len
    val ny = dx / len
    val amp = 1.9f * heat * lineScale
    val wobble = sin(phase * 6.283f + heat * 3.1f)
    val path = Path()
    path.moveTo(x1, y1)
    path.lineTo(x1 + dx * 0.33f + nx * amp * wobble, y1 + dy * 0.33f + ny * amp * wobble)
    path.lineTo(x1 + dx * 0.66f - nx * amp * wobble, y1 + dy * 0.66f - ny * amp * wobble)
    path.lineTo(x2, y2)
    drawPath(
        path = path,
        color = HexHot.copy(alpha = minOf(0.30f, bloom * heat * 0.9f)),
        style = Stroke(width = (1.2f * lineScale).coerceAtLeast(1f), cap = StrokeCap.Round),
    )
}

/**
 * Event Horizon void for the HexCore emblem.
 *
 * A black disc with a thin white-hot lip, a hot ring and two turning arcs, plus a dim lensed
 * halo. Every alpha stays under [bloom]. The disc breathes slowly; under Reduced motion it is
 * still. Values mirror the HTML testbed so the app and the testbed show the same look.
 */
private fun DrawScope.drawEventHorizon(
    center: Offset,
    emblemR: Float,
    moodLead: Color,
    moodMid: Color,
    bloom: Float,
    reduced: Boolean,
    tick: Int,
) {
    val time = if (reduced) 0f else tick * (1f / 60f)
    val breathe = if (reduced) 1f else 1f + 0.045f * sin(time * 1.7f)
    val hr = emblemR * 0.38f * breathe

    // Light-swallow: the void eats the light around it, so the hot lip reads on the gunmetal well.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.55f),
                Color.Black.copy(alpha = 0.30f),
                Color.Transparent,
            ),
            center = center,
            radius = hr * 1.60f,
        ),
        radius = hr * 1.60f,
        center = center,
    )

    // Lensed halo: dim light bent around the rim of the void.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                moodMid.copy(alpha = minOf(0.08f, bloom * 0.30f)),
                moodLead.copy(alpha = minOf(0.05f, bloom * 0.18f)),
                Color.Transparent,
            ),
            center = center,
            radius = hr * 1.75f,
        ),
        radius = hr * 1.75f,
        center = center,
    )

    // Absolute void: no light leaves it.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.Black, Color(0xFF020103), Color(0xFF060204)),
            center = center,
            radius = hr,
        ),
        radius = hr,
        center = center,
    )

    // Accretion ring: hot main line, white-hot inner lip, then two turning arcs.
    // The ring is a solid stroke, not bloom, so it may pass the bloom cap; the halo above stays under it.
    drawCircle(
        color = HexHot.copy(alpha = minOf(0.45f, bloom * 1.70f)),
        radius = hr,
        center = center,
        style = Stroke(width = (emblemR * 0.020f).coerceAtLeast(2.2f)),
    )
    drawCircle(
        color = Color(0xFFFFF8EC).copy(alpha = minOf(0.70f, bloom * 2.70f)),
        radius = hr * 0.985f,
        center = center,
        style = Stroke(width = (emblemR * 0.009f).coerceAtLeast(1.2f)),
    )
    val arcWidth = (emblemR * 0.028f).coerceAtLeast(2.4f)
    val spin = time * 0.6f * 180f / PI.toFloat()
    drawArc(
        color = moodMid.copy(alpha = minOf(0.42f, bloom * 1.60f)),
        startAngle = spin,
        sweepAngle = 243f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.02f, center.y - hr * 1.02f),
        size = Size(hr * 2.04f, hr * 2.04f),
        style = Stroke(width = arcWidth, cap = StrokeCap.Round),
    )
    drawArc(
        color = moodMid.copy(alpha = minOf(0.42f, bloom * 1.60f)),
        startAngle = spin + 279f,
        sweepAngle = 72f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.02f, center.y - hr * 1.02f),
        size = Size(hr * 2.04f, hr * 2.04f),
        style = Stroke(width = arcWidth, cap = StrokeCap.Round),
    )

    // Lensing arcs: light from behind the void bends over its rim.
    drawArc(
        color = HexHot.copy(alpha = minOf(0.16f, bloom * 0.60f)),
        startAngle = 189f,
        sweepAngle = 162f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.22f, center.y - hr * 1.22f),
        size = Size(hr * 2.44f, hr * 2.44f),
        style = Stroke(width = (emblemR * 0.006f).coerceAtLeast(0.8f)),
    )
    drawArc(
        color = moodMid.copy(alpha = minOf(0.11f, bloom * 0.42f)),
        startAngle = 207f,
        sweepAngle = 126f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.30f, center.y - hr * 1.30f),
        size = Size(hr * 2.60f, hr * 2.60f),
        style = Stroke(width = (emblemR * 0.005f).coerceAtLeast(0.8f)),
    )
}

private fun depthColor(base: Color, depth: Float): Color {
    val d = depth.coerceIn(0f, 1f)
    return if (d < 0.5f) {
        lerp(lerp(base, HexBack, 0.55f), base, d / 0.5f)
    } else {
        lerp(base, HexHot, 0.50f * (d - 0.5f) / 0.5f)
    }
}

private fun buildWaveformRing(
    center: Offset,
    baseRadius: Float,
    amplitude: Float,
    harmonics: Int,
    phase: Float,
): Path {
    val path = Path()
    val steps = 96
    for (i in 0..steps) {
        val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
        val r = baseRadius + amplitude * sin(harmonics * theta + phase)
        val x = center.x + r * cos(theta)
        val y = center.y + r * sin(theta)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

private const val TWO_PI = 2.0 * PI

/** The rim wave: one full turn every 3.4 s, as the old LinearEasing tween(3400) did. */
private const val WAVE_RAD_PER_S = TWO_PI / 3.4
