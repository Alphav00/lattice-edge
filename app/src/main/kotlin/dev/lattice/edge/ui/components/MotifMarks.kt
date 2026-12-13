package dev.lattice.edge.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.SignalKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val MotifWellColor = Color(0xFF0B111A)
private val MotifHexOutline = Color(0xFF444D5E)
private val MotifViolet = Color(0xFF8B5CF6)
private const val MOTIF_BLOOM_CAP = 0.26f

/**
 * Compact isometric Lattice Core motif mark for Hub and Settings headers.
 * Honors [rememberReducedMotion] and [LocalInspectionMode] with 0% idle CPU and
 * hoists all [Brush], [Stroke], [Path], and vertex buffers inside [drawWithCache].
 */
@Composable
fun LatticeCoreMark(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    val reduced = rememberReducedMotion() || LocalInspectionMode.current
    val pulseState: State<Float>? = if (reduced) {
        null
    } else {
        val transition = rememberInfiniteTransition(label = "latticeCoreMark")
        transition.animateFloat(
            initialValue = 0.14f,
            targetValue = MOTIF_BLOOM_CAP,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "coreBloom",
        )
    }

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "Lattice Core mark" }
            .drawWithCache {
                val d = this.size.minDimension
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val outerR = d * 0.44f
                val innerR = outerR * 0.52f

                val wellBrush = Brush.radialGradient(
                    colors = listOf(AeroPalette.panelBottom, MotifWellColor),
                    center = center,
                    radius = outerR * 1.1f,
                )
                val edgeBrush = Brush.linearGradient(
                    colors = listOf(AeroPalette.aqua, MotifViolet, AeroPalette.violet),
                    start = Offset(center.x - outerR, center.y - outerR),
                    end = Offset(center.x + outerR, center.y + outerR),
                )
                val bloomBrush = Brush.radialGradient(
                    colors = listOf(AeroPalette.aqua.copy(alpha = MOTIF_BLOOM_CAP), Color.Transparent),
                    center = center,
                    radius = outerR,
                )

                val outerStroke = Stroke(width = (d * 0.055f).coerceAtLeast(1.5f), join = StrokeJoin.Round)
                val ribStroke = Stroke(width = (d * 0.038f).coerceAtLeast(1.1f), cap = StrokeCap.Round)
                val innerStroke = Stroke(width = (d * 0.042f).coerceAtLeast(1.2f), join = StrokeJoin.Round)

                val outerVerts = FloatArray(12)
                val innerVerts = FloatArray(12)
                val outerPath = Path()
                val innerPath = Path()

                for (i in 0 until 6) {
                    val angle = (-PI / 2.0 + i * PI / 3.0).toFloat()
                    val ox = center.x + outerR * cos(angle)
                    val oy = center.y + outerR * sin(angle)
                    outerVerts[i * 2] = ox
                    outerVerts[i * 2 + 1] = oy
                    if (i == 0) outerPath.moveTo(ox, oy) else outerPath.lineTo(ox, oy)

                    val ix = center.x + innerR * cos(angle)
                    val iy = center.y + innerR * sin(angle)
                    innerVerts[i * 2] = ix
                    innerVerts[i * 2 + 1] = iy
                    if (i == 0) innerPath.moveTo(ix, iy) else innerPath.lineTo(ix, iy)
                }
                outerPath.close()
                innerPath.close()

                val nodeRadius = (d * 0.075f).coerceAtLeast(2f)

                onDrawBehind {
                    drawCircle(brush = wellBrush, radius = outerR * 1.06f, center = center)
                    val bloomAlpha = ((pulseState?.value ?: 0.18f) / MOTIF_BLOOM_CAP).coerceIn(0f, 1f)
                    drawCircle(brush = bloomBrush, radius = outerR, center = center, alpha = bloomAlpha)

                    drawPath(path = outerPath, brush = edgeBrush, style = outerStroke)
                    for (i in 0 until 6 step 2) {
                        drawLine(
                            brush = edgeBrush,
                            start = center,
                            end = Offset(outerVerts[i * 2], outerVerts[i * 2 + 1]),
                            strokeWidth = ribStroke.width,
                            cap = StrokeCap.Round,
                            alpha = 0.78f,
                        )
                    }
                    drawPath(path = innerPath, color = AeroPalette.aqua.copy(alpha = 0.85f), style = innerStroke)
                    drawCircle(color = AeroPalette.ice, radius = nodeRadius, center = center)
                }
            },
    )
}

/**
 * Compact oscilloscope-inside-hexagon telemetry motif mark for Status header.
 * Honors [rememberReducedMotion] and [LocalInspectionMode] with 0% idle CPU and
 * hoists all [Brush], [Stroke], and [Path] allocations inside [drawWithCache].
 */
@Composable
fun WaveformHexMark(
    modifier: Modifier = Modifier,
    signal: SignalKind = SignalKind.LOCAL,
    size: Dp = 32.dp,
) {
    val reduced = rememberReducedMotion() || LocalInspectionMode.current
    val phaseState: State<Float>? = if (reduced) {
        null
    } else {
        val transition = rememberInfiniteTransition(label = "waveformHexMark")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wavePhase",
        )
    }

    val signalLabel = when (signal) {
        SignalKind.LOCAL -> "local"
        SignalKind.REMOTE -> "remote"
        SignalKind.CAUTION -> "caution"
        SignalKind.FAULT -> "fault"
    }

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "Waveform hex mark, $signalLabel signal" }
            .drawWithCache {
                val d = this.size.minDimension
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val r = d * 0.43f

                val (leadColor, tailColor) = when (signal) {
                    SignalKind.LOCAL -> Color(0xFF34D399) to Color(0xFF38BDF8)
                    SignalKind.REMOTE -> Color(0xFF38BDF8) to Color(0xFF818CF8)
                    SignalKind.CAUTION -> Color(0xFFF59E0B) to Color(0xFFFBBF24)
                    SignalKind.FAULT -> Color(0xFFF43F5E) to Color(0xFFFB7185)
                }

                val traceBrush = Brush.linearGradient(
                    colors = listOf(leadColor, tailColor),
                    start = Offset(center.x - r, center.y),
                    end = Offset(center.x + r, center.y),
                )
                val hexStroke = Stroke(width = (d * 0.055f).coerceAtLeast(1.4f), join = StrokeJoin.Round)
                val traceStroke = Stroke(
                    width = (d * 0.058f).coerceAtLeast(1.4f),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )

                val hexPath = Path().apply {
                    for (i in 0 until 6) {
                        val a = (-PI / 2.0 + i * PI / 3.0).toFloat()
                        val x = center.x + r * cos(a)
                        val y = center.y + r * sin(a)
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }
                val wavePath = Path()
                val startX = center.x - r * 0.62f
                val spanX = r * 1.24f
                val ampY = r * 0.34f
                val steps = 16

                onDrawBehind {
                    drawPath(path = hexPath, color = MotifHexOutline, style = hexStroke)
                    val phase = phaseState?.value ?: 0f
                    wavePath.rewind()
                    for (i in 0..steps) {
                        val t = i.toFloat() / steps
                        val x = startX + spanX * t
                        val envelope = sin(t * PI).toFloat()
                        val y = center.y + sin(t * 4f * PI.toFloat() + phase) * ampY * envelope
                        if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                    }
                    drawPath(path = wavePath, brush = traceBrush, style = traceStroke)
                }
            },
    )
}
