package dev.lattice.edge.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import dev.lattice.edge.avatar.physics.HexLaunch
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.lerp
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.lattice.edge.avatar.physics.TesseractAttractor
import dev.lattice.edge.avatar.physics.FramePacer
import dev.lattice.edge.avatar.physics.TesseractAttractor
import dev.lattice.edge.avatar.physics.TesseractAvatarState
import dev.lattice.edge.avatar.physics.TesseractFlight
import dev.lattice.edge.ui.components.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.isActive


/**
 * Hex's home on screen: the Hub's core reports its centre and radius here (root coordinates) while
 * it is shown, and bumps [arrivals] each time the Hub opens. The tesseract overlay starts every
 * visit inside the core, then flies out (see [HexLaunch]).
 */
@Stable
class HexAnchor {
    var center by mutableStateOf<Offset?>(null)
    var radius by mutableFloatStateOf(0f)
    /** True while the Hub's core is on screen. */
    var active by mutableStateOf(false)
    /** Counts Hub openings; a change restarts the launch from the core. */
    var arrivals by mutableIntStateOf(0)
        private set

    fun arrive() { active = true; arrivals++ }
    fun leave() { active = false }
}

/** The app frame's [HexAnchor]; the Hub's core writes it, the Hex overlay reads it. */
val LocalHexAnchor = staticCompositionLocalOf { HexAnchor() }

/**
 * Hex, the app's background layer in every theme (Chi 2026-12-18): the tesseract flies behind the
 * content and the dock, so it never covers text or controls. It is decorative: no pointer input, no semantics, and it never
 * blocks a tap. The 4D frame comes from the shared [TesseractAvatarState]; the screen position comes
 * from [TesseractFlight].
 *
 * Its colours are the theme's own Hex ([themeHexPalette]) unless Hex Lab sets them. It pauses with the lifecycle, and under
 * Reduced motion it stops flying: one still emblem stays in the upper-right, with no trails. The
 * animation details stay inside the canvas, so only this layer redraws.
 */
@Composable
fun InfernalTesseractOverlay(
    modifier: Modifier = Modifier,
    anchor: HexAnchor = LocalHexAnchor.current,
    /** Hex Lab's preview: Hex fills its orb at full size instead of the app's capped emblem size. */
    fillHome: Boolean = false,
) {
    // Hex Lab: colours, spin, trail, drift and glow pulse for this theme; nothing chosen = the theme's own Hex.
    val style = LocalHexStyle.current
    val base = themeHexPalette()
    val palette = remember(style, base) { HexPalette.of(style, base) }
    val pace by rememberUpdatedState(style)
    val reduced = rememberReducedMotion() || LocalInspectionMode.current
    // Longer comet trails (Chi 2026-12-17: "a little bit more trailing").
    val state = remember(style.trailLength) { TesseractAvatarState(trailLength = style.trailLength) }
    val flight = remember { TesseractFlight() }
    // Seconds since the Hub last opened; the launch from the core runs on this clock.
    val launch = remember { doubleArrayOf(0.0) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(anchor.arrivals) { launch[0] = 0.0 }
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

    // H4: Battery Saver and SEVERE+ thermal states hold Hex on its current frame without jumping.
    // Ambient background rendering is gated down from 120Hz to 20-24Hz via FramePacer.
    val powerSave = rememberPowerSaveMode()
    val thermal = rememberThermalPolicy()
    val pacer = remember { FramePacer() }
    val ambientTargetHz = TesseractAttractor.targetHzFor(
        isActiveBurst = false,
        ambientThermalHz = thermal.ambientTargetHz,
        activeThermalHz = thermal.activeTargetHz,
    )
    val thermallyPaused = thermal.pauseAmbientAnimations || ambientTargetHz <= 0
    LaunchedEffect(reduced, resumed, powerSave, thermallyPaused, ambientTargetHz, state) {
        state.reducedMotion = reduced
        state.paused = !resumed || powerSave || thermallyPaused
        pacer.reset()
        if (reduced) {
            // Freeze one valid static frame (the arrays start empty; restart fills them).
            state.restart()
            return@LaunchedEffect
        }
        if (!resumed || powerSave || thermallyPaused) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (isActive) {
            withFrameNanos { now ->
                val rawDt = ((now - last) / 1_000_000_000.0).coerceIn(0.001, 0.05)
                last = now
                val dt = pacer.shouldStep(rawDt, ambientTargetHz)
                if (dt > 0.0) {
                    state.advance(dt * pace.spin)
                    flight.advance(dt * pace.driftPace)
                    launch[0] += dt
                    tick++
                }
            }
        }
    }

    Canvas(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .clearAndSetSemantics { }
            .graphicsLayer { alpha = if (reduced) 0.35f else 0.65f },
    ) {
        // Reading tick here invalidates the draw phase each frame without recomposing the rest
        // of the screen. The glint phase follows the same flight clock.
        val now = if (reduced) 0.0 else flight.timeSeconds
        val phase = if (reduced) 0f else ((now / 5.2) * 2.0 * PI * pace.pulsePace).toFloat()
        val home = anchor.center?.takeIf { anchor.active || !reduced }?.let { HexHome(it - origin, anchor.radius) }
        drawInfernalOverlay(state, flight, now, phase, tick, reduced, home, if (reduced) 0.0 else launch[0], palette, pace.pulsePace, fillHome = fillHome)
    }
}

private fun DrawScope.drawInfernalOverlay(
    state: TesseractAvatarState,
    flight: TesseractFlight,
    time: Double,
    glintPhase: Float,
    tick: Int,
    reduced: Boolean,
    home: HexHome?,
    launchSeconds: Double,
    p: HexPalette,
    pulsePace: Float,
    /** Hex Lab's preview: Hex fills its orb instead of keeping the small in-app size at home. */
    fillHome: Boolean = false,
) {
    val minSide = size.minDimension
    val baseR = minSide * 0.13f
    // At home Hex fits inside the core (a little inside its rim); on the path it takes its flight size.
    val homeR = home?.let { if (fillHome) it.radius * 0.62f else (it.radius * 0.62f).coerceAtMost(baseR) }
    val away = if (home == null) 1f else HexLaunch.away(launchSeconds)
    val emblemR = when {
        reduced && homeR != null -> homeR
        reduced -> minSide * 0.085f
        homeR != null -> lerpF(homeR, baseR * flight.scaleAt(time), away)
        else -> baseR * flight.scaleAt(time)
    }
    // Where Hex is [back] seconds ago: the flight path, blended from home while it leaves the core.
    val at: (Double) -> Offset = { back ->
        val path = flightCenter(flight, time - back, emblemR)
        if (home == null) path else lerp(home.center, path, HexLaunch.away(launchSeconds - back))
    }
    val center = when {
        reduced && home != null -> home.center
        reduced -> Offset(size.width * 0.78f, size.height * 0.24f)
        else -> at(0.0)
    }
    val bloom = if (reduced) minOf(0.10f, TesseractAvatarState.BLOOM_CAP) else TesseractAvatarState.BLOOM_CAP

    if (!reduced) {
        drawFlightTrail(at, emblemR, p)
        // Small embers shed along the wake.
        for (i in 1..EMBERS) {
            val spot = at(i * 0.11)
            val fade = (1f - i / (EMBERS + 1f))
            drawCircle(
                color = if (i % 2 == 0) p.trailHot else p.ember,
                radius = (emblemR * 0.035f * fade).coerceAtLeast(1.2f),
                center = spot + Offset(sin(glintPhase + i * 1.7f) * emblemR * 0.16f, cos(glintPhase * 0.8f + i) * emblemR * 0.12f),
                alpha = 0.42f * fade,
            )
        }
    }

    drawInfernalHorizon(center, emblemR, bloom, reduced, tick, p, pulsePace)
    drawInfernalLattice(state, center, emblemR, bloom, reduced, p)

    // Lensing glint: faint arcs that breathe with the shared overlay phase.
    if (!reduced) {
        val r = emblemR * (1.06f + 0.03f * sin(glintPhase))
        drawArc(
            color = p.spark.copy(alpha = minOf(bloom, 0.16f)),
            startAngle = 200f + glintPhase * 57.2958f,
            sweepAngle = 92f,
            useCenter = false,
            topLeft = Offset(center.x - r, center.y - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = (emblemR * 0.012f).coerceAtLeast(1f), cap = StrokeCap.Round),
        )
    }
}

private fun DrawScope.flightCenter(flight: TesseractFlight, t: Double, emblemR: Float): Offset {
    val margin = emblemR * 1.15f
    val spanX = (size.width - margin * 2f).coerceAtLeast(0f)
    val spanY = (size.height - margin * 2f).coerceAtLeast(0f)
    return Offset(
        margin + flight.xAt(t).toFloat() * spanX,
        margin + flight.yAt(t).toFloat() * spanY,
    )
}

/** Hex's home: the Hub core's centre and radius in this overlay's pixels. */
private class HexHome(val center: Offset, val radius: Float)

/** Embers shed along the wake (was 5). */
private const val EMBERS = 9

/** Samples in the flight trail and the seconds between them: about 3 s of wake (was 22 x 0.07 s). */
private const val TRAIL_STEPS = 44
private const val TRAIL_STEP_SECONDS = 0.07

private fun lerpF(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun DrawScope.drawFlightTrail(at: (Double) -> Offset, emblemR: Float, p: HexPalette) {
    val steps = TRAIL_STEPS
    val stepSeconds = TRAIL_STEP_SECONDS
    var previous = at(steps * stepSeconds)
    for (i in steps - 1 downTo 0) {
        val next = at(i * stepSeconds)
        val fresh = 1f - i / steps.toFloat()
        val glowWidth = (emblemR * 0.20f * fresh).coerceAtLeast(1f)
        drawLine(
            color = p.trailHalo.copy(alpha = 0.11f * fresh),
            start = previous,
            end = next,
            strokeWidth = glowWidth * 2.2f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = lerp(p.blood, p.trailHot, fresh).copy(alpha = 0.30f * fresh * fresh),
            start = previous,
            end = next,
            strokeWidth = glowWidth * 0.45f,
            cap = StrokeCap.Round,
        )
        previous = next
    }
}

private fun DrawScope.drawInfernalLattice(
    state: TesseractAvatarState,
    center: Offset,
    emblemR: Float,
    bloom: Float,
    reduced: Boolean,
    p: HexPalette,
) {
    val edges = TesseractAttractor.EDGES
    val lineScale = (emblemR / 130f).coerceIn(0.75f, 1.6f)

    // Edges: dim lattice far away, plasma on high-tension edges.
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
            val color = lerp(p.edges, p.core, 0.35f + 0.45f * tension)
            drawLine(
                color = color.copy(alpha = 0.22f + 0.58f * tension),
                start = Offset(x1, y1),
                end = Offset(x2, y2),
                strokeWidth = (if (tension > 0.45f) 2.0f else 1.2f) * lineScale,
                cap = StrokeCap.Round,
            )
        } else {
            val color = lerp(p.back, lerp(p.edges, p.ring, 0.25f), 0.35f + 0.55f * depth)
            drawLine(
                color = color.copy(alpha = 0.12f + 0.20f * depth),
                start = Offset(x1, y1),
                end = Offset(x2, y2),
                strokeWidth = (emblemR * 0.006f).coerceAtLeast(1f),
            )
        }
    }

    // Comet trails around each body, sampled by TesseractAvatarState at 30 Hz.
    if (!reduced) {
        for (i in 0 until TesseractAvatarState.NODE_COUNT) {
            val n = state.trailCount[i]
            if (n < 2) continue
            val speedNorm = ((state.nodeSpeed[i] - 0.12f) / 0.95f).coerceIn(0f, 1f)
            val gain = 0.30f + 0.70f * speedNorm
            val base = if (i < TesseractAvatarState.NODE_COUNT / 2) p.blood else p.edges
            for (t in 1 until n) {
                val frac = t / (n - 1).toFloat()
                val color = infernalDepthColor(base, state.trailDepth[i][t], p)
                drawLine(
                    color = color.copy(alpha = 0.90f * frac.pow(1.35f) * gain),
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
    for (i in order) {
        val depth = state.nodeDepth[i]
        val px = center.x + state.nodeX[i] * emblemR
        val py = center.y - state.nodeY[i] * emblemR
        val radius = emblemR * (0.050f + 0.055f * depth)
        val base = if (i < TesseractAvatarState.NODE_COUNT / 2) p.blood else p.edges
        val color = infernalDepthColor(base, depth, p)
        drawCircle(
            color = color.copy(alpha = bloom * (0.20f + 0.24f * depth)),
            radius = radius * 3.1f,
            center = Offset(px, py),
        )
        drawCircle(
            color = color.copy(alpha = 0.82f + 0.16f * depth),
            radius = radius,
            center = Offset(px, py),
        )
        drawCircle(
            color = p.core.copy(alpha = 0.42f + 0.48f * depth),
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
            color = lerp(p.edges, p.spark, 0.5f).copy(alpha = minOf(bloom, 0.24f * intensity)),
            startAngle = startDeg,
            sweepAngle = sweepDeg,
            useCenter = false,
            topLeft = Offset(center.x - emblemR, center.y - emblemR),
            size = Size(emblemR * 2f, emblemR * 2f),
            style = Stroke(width = 7f * lineScale, cap = StrokeCap.Round),
        )
        drawArc(
            color = lerp(p.edges, p.hot, 0.45f).copy(alpha = 0.95f * intensity),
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
 * Event Horizon void in infernal colours: a black disc, a sulfur-hot ring and lip, two turning
 * blood arcs, and dim lensing arcs. The halo stays under the shared bloom cap.
 */
private fun DrawScope.drawInfernalHorizon(
    center: Offset,
    emblemR: Float,
    bloom: Float,
    reduced: Boolean,
    tick: Int,
    p: HexPalette,
    pulsePace: Float,
) {
    // tick is read here so the Canvas draw phase invalidates once per animation frame.
    val clock = if (reduced) 0f else tick * (1f / 60f) * pulsePace
    val breathe = if (reduced) 1f else 1f + 0.045f * sin(clock * 1.7f)
    val hr = emblemR * 0.38f * breathe

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                p.hole.copy(alpha = 0.78f),
                p.hole.copy(alpha = 0.50f),
                Color.Transparent,
            ),
            center = center,
            radius = hr * 1.60f,
        ),
        radius = hr * 1.60f,
        center = center,
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                p.blood.copy(alpha = minOf(0.08f, bloom * 0.30f)),
                p.edges.copy(alpha = minOf(0.05f, bloom * 0.18f)),
                Color.Transparent,
            ),
            center = center,
            radius = hr * 1.75f,
        ),
        radius = hr * 1.75f,
        center = center,
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(p.hole, p.holeMid, p.holeRim),
            center = center,
            radius = hr,
        ),
        radius = hr,
        center = center,
    )

    drawCircle(
        color = p.ring.copy(alpha = minOf(0.52f, bloom * 1.80f)),
        radius = hr,
        center = center,
        style = Stroke(width = (emblemR * 0.020f).coerceAtLeast(2.0f)),
    )
    drawCircle(
        color = p.hot.copy(alpha = minOf(0.74f, bloom * 2.70f)),
        radius = hr * 0.985f,
        center = center,
        style = Stroke(width = (emblemR * 0.009f).coerceAtLeast(1.2f)),
    )
    val arcWidth = (emblemR * 0.028f).coerceAtLeast(2.2f)
    val spin = clock * 0.6f * 180f / PI.toFloat()
    drawArc(
        color = p.blood.copy(alpha = minOf(0.42f, bloom * 1.60f)),
        startAngle = spin,
        sweepAngle = 243f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.02f, center.y - hr * 1.02f),
        size = Size(hr * 2.04f, hr * 2.04f),
        style = Stroke(width = arcWidth, cap = StrokeCap.Round),
    )
    drawArc(
        color = p.blood.copy(alpha = minOf(0.42f, bloom * 1.60f)),
        startAngle = spin + 279f,
        sweepAngle = 72f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.02f, center.y - hr * 1.02f),
        size = Size(hr * 2.04f, hr * 2.04f),
        style = Stroke(width = arcWidth, cap = StrokeCap.Round),
    )
    drawArc(
        color = p.hot.copy(alpha = minOf(0.16f, bloom * 0.60f)),
        startAngle = 189f,
        sweepAngle = 162f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.22f, center.y - hr * 1.22f),
        size = Size(hr * 2.44f, hr * 2.44f),
        style = Stroke(width = (emblemR * 0.006f).coerceAtLeast(0.8f)),
    )
    drawArc(
        color = p.edges.copy(alpha = minOf(0.11f, bloom * 0.42f)),
        startAngle = 207f,
        sweepAngle = 126f,
        useCenter = false,
        topLeft = Offset(center.x - hr * 1.30f, center.y - hr * 1.30f),
        size = Size(hr * 2.60f, hr * 2.60f),
        style = Stroke(width = (emblemR * 0.005f).coerceAtLeast(0.8f)),
    )
}

private fun infernalDepthColor(base: Color, depth: Float, p: HexPalette): Color {
    val d = depth.coerceIn(0f, 1f)
    return if (d < 0.5f) {
        lerp(lerp(base, p.back, 0.55f), base, d / 0.5f)
    } else {
        lerp(base, p.hot, 0.50f * (d - 0.5f) / 0.5f)
    }
}
