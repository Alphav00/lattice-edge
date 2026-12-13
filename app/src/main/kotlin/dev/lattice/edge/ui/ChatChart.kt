package dev.lattice.edge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lattice.edge.markdown.ChartSpec
import dev.lattice.edge.markdown.ChartType
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Shows a number without trailing zeros: 3.0 -> "3", 4.5 -> "4.5", 12345.678 -> "12345.68". */
internal fun chartNumber(v: Double): String {
    if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) return v.toLong().toString()
    return String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" }.let { if (it == "-0") "0" else it }
}

/** One line a screen reader gets in place of the drawing: type, title and every value. */
internal fun chartDescription(spec: ChartSpec): String = buildString {
    append(spec.type.name.lowercase()).append(" chart")
    spec.title?.let { append(" ").append(it) }
    append(". ")
    for (s in spec.series) {
        append(s.name).append(": ")
        append(spec.labels.indices.joinToString(", ") { "${spec.labels[it]} ${chartNumber(s.values[it])}" })
        append(". ")
    }
}

/**
 * A reply's ```chart fence, drawn on Canvas in the app's own colours. Nothing here parses or
 * touches the reply; [spec] is already validated. Bars start at zero; a line chart scales to its
 * own min and max. The legend under the drawing lists every value, so nothing depends on colour.
 */
@Composable
internal fun ChartView(spec: ChartSpec, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val palette = remember(cs) { listOf(cs.primary, cs.tertiary, cs.secondary, cs.onSurfaceVariant, cs.primaryContainer, cs.outline) }
    val grid = cs.outlineVariant
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, cs.outlineVariant)
            .background(cs.surfaceContainer)
            .padding(10.dp)
            .semantics(mergeDescendants = true) { contentDescription = chartDescription(spec) },
    ) {
        spec.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = cs.onSurface) }
        Canvas(Modifier.fillMaxWidth().height(if (spec.type == ChartType.PIE) 160.dp else 150.dp).padding(vertical = 8.dp)) {
            when (spec.type) {
                ChartType.BAR -> drawBars(spec, palette, grid)
                ChartType.LINE -> drawLines(spec, palette, grid)
                ChartType.PIE -> drawPie(spec, palette)
            }
        }
        Legend(spec, palette)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(spec: ChartSpec, palette: List<Color>) {
    val cs = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelMedium
    if (spec.type == ChartType.PIE) {
        val values = spec.series[0].values
        val total = values.sum()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            spec.labels.forEachIndexed { i, l ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Spacer(Modifier.size(8.dp).clip(CircleShape).background(palette[i % palette.size]))
                    Text(" $l ${chartNumber(values[i])} (${Math.round(values[i] / total * 100)}%)", style = style, color = cs.onSurfaceVariant)
                }
            }
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            spec.series.forEachIndexed { i, s ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Spacer(Modifier.size(8.dp).clip(CircleShape).background(palette[i % palette.size]))
                    Text(" ${s.name}", style = style, color = cs.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            spec.labels.indices.joinToString("  ·  ") { l ->
                spec.labels[l] + " " + spec.series.joinToString("/") { chartNumber(it.values[l]) }
            },
            style = style, color = cs.onSurfaceVariant,
        )
    }
}

private fun DrawScope.drawBars(spec: ChartSpec, palette: List<Color>, grid: Color) {
    val top = max(0.0, spec.series.maxOf { it.values.max() })
    val bottom = min(0.0, spec.series.minOf { it.values.min() })
    val range = (top - bottom).takeIf { it > 0 } ?: 1.0
    val zeroY = (size.height * (top / range)).toFloat()
    drawLine(grid, Offset(0f, zeroY), Offset(size.width, zeroY), 1.dp.toPx())
    val groupW = size.width / spec.labels.size
    val barW = groupW * 0.8f / spec.series.size
    spec.series.forEachIndexed { si, s ->
        s.values.forEachIndexed { li, v ->
            val h = (size.height * (kotlin.math.abs(v) / range)).toFloat()
            val x = li * groupW + groupW * 0.1f + si * barW
            if (h > 0f) drawRect(palette[si % palette.size], Offset(x, if (v >= 0) zeroY - h else zeroY), Size(barW, max(h, 1f)))
        }
    }
}

private fun DrawScope.drawLines(spec: ChartSpec, palette: List<Color>, grid: Color) {
    val lo = spec.series.minOf { it.values.min() }
    val hi = spec.series.maxOf { it.values.max() }
    val range = (hi - lo).takeIf { it > 0 } ?: 1.0
    val n = spec.labels.size
    fun x(i: Int) = if (n == 1) size.width / 2 else size.width * i / (n - 1)
    fun y(v: Double) = (size.height * (1 - (v - lo) / range)).toFloat()
    drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
    spec.series.forEachIndexed { si, s ->
        val c = palette[si % palette.size]
        val path = Path()
        s.values.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
        drawPath(path, c, style = Stroke(width = 2.dp.toPx()))
        s.values.forEachIndexed { i, v -> drawCircle(c, 3.dp.toPx(), Offset(x(i), y(v))) }
    }
}

private fun DrawScope.drawPie(spec: ChartSpec, palette: List<Color>) {
    val values = spec.series[0].values
    val total = values.sum()
    val d = min(size.width, size.height)
    val topLeft = Offset((size.width - d) / 2, (size.height - d) / 2)
    var start = -90f
    values.forEachIndexed { i, v ->
        val sweep = (v / total * 360.0).toFloat()
        if (sweep > 0f) drawArc(palette[i % palette.size], start, sweep, useCenter = true, topLeft = topLeft, size = Size(d, d))
        start += sweep
    }
}
