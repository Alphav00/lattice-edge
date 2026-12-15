package dev.lattice.edge.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.HexCoreTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * CHI-95 primary baseline mark: the Lattice Core geometric hexagon with inner lattice ring and
 * central node, rendered with tokenized HexCore & Launcher Gold colors.
 */
@Composable
fun LatticeCoreMark(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = HexCoreTokens.launcherGold,
    coreTint: Color = HexCoreTokens.cyan,
    label: String? = null,
) {
    val sem = if (label != null) Modifier.semantics { contentDescription = label } else Modifier
    Canvas(modifier.size(size).then(sem)) {
        val d = this.size.minDimension
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val outerR = d * 0.42f
        val innerR = d * 0.25f

        val outerHex = hexPath(c, outerR)
        val innerHex = hexPath(c, innerR, angleOffsetRad = (PI / 6.0).toFloat())

        drawPath(
            path = outerHex,
            color = tint,
            style = Stroke(width = (d * 0.09f).coerceAtLeast(1.5f), join = StrokeJoin.Round),
        )
        drawPath(
            path = innerHex,
            color = tint.copy(alpha = 0.78f),
            style = Stroke(width = (d * 0.055f).coerceAtLeast(1f), join = StrokeJoin.Round),
        )
        drawCircle(
            color = coreTint,
            radius = (d * 0.11f).coerceAtLeast(2f),
            center = c,
        )
    }
}

/**
 * CHI-95 secondary Status telemetry motif: the Waveform Hex mark pairing a hexagonal frame
 * with an active 5-bar harmonic telemetry waveform.
 */
@Composable
fun WaveformHexMark(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = HexCoreTokens.cyan,
    accent: Color = HexCoreTokens.violet,
    label: String? = null,
) {
    val sem = if (label != null) Modifier.semantics { contentDescription = label } else Modifier
    Canvas(modifier.size(size).then(sem)) {
        val d = this.size.minDimension
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val outerR = d * 0.43f

        drawPath(
            path = hexPath(c, outerR),
            color = tint,
            style = Stroke(width = (d * 0.08f).coerceAtLeast(1.4f), join = StrokeJoin.Round),
        )

        val barStroke = (d * 0.075f).coerceAtLeast(1.2f)
        val heights = floatArrayOf(0.14f, 0.26f, 0.36f, 0.26f, 0.14f)
        val spacing = d * 0.11f
        val startX = c.x - spacing * 2f
        for (i in heights.indices) {
            val x = startX + i * spacing
            val halfH = d * heights[i] * 0.5f
            drawLine(
                color = if (i == 2) accent else tint,
                start = Offset(x, c.y - halfH),
                end = Offset(x, c.y + halfH),
                strokeWidth = barStroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun hexPath(
    center: Offset,
    radius: Float,
    angleOffsetRad: Float = (-PI / 2.0).toFloat(),
): Path = Path().apply {
    for (i in 0 until 6) {
        val a = angleOffsetRad + (i * PI / 3.0).toFloat()
        val x = center.x + radius * cos(a)
        val y = center.y + radius * sin(a)
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}
