package dev.lattice.edge.ime.views

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ime.Macro

/**
 * Decorative line glyph for each built-in macro tile: 24 viewport, 1.75 stroke, black, tinted at use.
 * Built once per macro on first access; [glyphFor] is an exhaustive `when`, so a new [Macro] fails to compile.
 */
internal val Macro.glyph: ImageVector get() = glyphCache.getValue(this)

private val glyphCache: Map<Macro, ImageVector> by lazy { Macro.entries.associateWith(::glyphFor) }

internal fun glyphFor(macro: Macro): ImageVector = when (macro) {
    // split block: two halves of a square with a gap
    Macro.DECONSTRUCT -> glyph("dec") {
        moveTo(4f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(4f, 19f); close()
        moveTo(14f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(14f, 19f); close()
    }
    // magnifier with tick
    Macro.AUDIT -> glyph("aud") {
        circle(10f, 10f, 6f)
        moveTo(14.5f, 14.5f); lineTo(20f, 20f)
        moveTo(7.5f, 10f); lineTo(9.5f, 12f); lineTo(12.5f, 8f)
    }
    // arrow out of box
    Macro.EXTRACT -> glyph("ext") {
        moveTo(13f, 4f); lineTo(4f, 4f); lineTo(4f, 20f); lineTo(20f, 20f); lineTo(20f, 11f)
        moveTo(11f, 13f); lineTo(20f, 4f)
        moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f)
    }
    // inward arrows
    Macro.COMPRESS -> glyph("cmp") {
        moveTo(3f, 12f); lineTo(10f, 12f); moveTo(7f, 9f); lineTo(10f, 12f); lineTo(7f, 15f)
        moveTo(21f, 12f); lineTo(14f, 12f); moveTo(17f, 9f); lineTo(14f, 12f); lineTo(17f, 15f)
    }
    // 3x3 grid
    Macro.TABLE -> glyph("tbl") {
        moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(4f, 9.33f); lineTo(20f, 9.33f); moveTo(4f, 14.67f); lineTo(20f, 14.67f)
        moveTo(9.33f, 4f); lineTo(9.33f, 20f); moveTo(14.67f, 4f); lineTo(14.67f, 20f)
    }
    // indented lines
    Macro.YAML_SPEC -> glyph("yml") {
        moveTo(4f, 6f); lineTo(14f, 6f)
        moveTo(8f, 10f); lineTo(20f, 10f)
        moveTo(8f, 14f); lineTo(18f, 14f)
        moveTo(4f, 18f); lineTo(14f, 18f)
    }
    // plus / minus
    Macro.DIFF_PATCH -> glyph("dif") {
        moveTo(4f, 8f); lineTo(12f, 8f); moveTo(8f, 4f); lineTo(8f, 12f)
        moveTo(12f, 17f); lineTo(20f, 17f)
    }
    // numbered list: digit-like ticks and lines
    Macro.RUNBOOK -> glyph("run") {
        moveTo(4f, 5f); lineTo(5f, 4f); lineTo(5f, 8f)
        moveTo(4f, 12f); lineTo(6f, 12f); lineTo(4f, 15f); lineTo(6f, 15f)
        moveTo(4f, 19f); lineTo(6f, 19f)
        moveTo(10f, 6f); lineTo(20f, 6f); moveTo(10f, 13f); lineTo(20f, 13f); moveTo(10f, 19f); lineTo(20f, 19f)
    }
    // inbox tray
    Macro.BUFFER_ONLY -> glyph("buf") {
        moveTo(4f, 13f); lineTo(6.5f, 5f); lineTo(17.5f, 5f); lineTo(20f, 13f); lineTo(20f, 19f); lineTo(4f, 19f); close()
        moveTo(4f, 13f); lineTo(9f, 13f); lineTo(10f, 15f); lineTo(14f, 15f); lineTo(15f, 13f); lineTo(20f, 13f)
    }
    // shield check
    Macro.VERIFY_COVE -> glyph("cov") {
        moveTo(12f, 3f); lineTo(19f, 6f); lineTo(19f, 11f)
        curveTo(19f, 15.5f, 16f, 19f, 12f, 21f)
        curveTo(8f, 19f, 5f, 15.5f, 5f, 11f); lineTo(5f, 6f); close()
        moveTo(9f, 12f); lineTo(11f, 14f); lineTo(15f, 10f)
    }
    // merging arrows
    Macro.SYNTHESIZE -> glyph("syn") {
        moveTo(5f, 4f); lineTo(12f, 12f); moveTo(19f, 4f); lineTo(12f, 12f)
        moveTo(12f, 12f); lineTo(12f, 20f)
        moveTo(9f, 17f); lineTo(12f, 20f); lineTo(15f, 17f)
    }
    // lock with dot
    Macro.THINK_THEN_LOCK -> glyph("thk") {
        moveTo(5f, 11f); lineTo(19f, 11f); lineTo(19f, 20f); lineTo(5f, 20f); close()
        moveTo(8f, 11f); lineTo(8f, 8f); arcTo(4f, 4f, 0f, false, true, 16f, 8f); lineTo(16f, 11f)
        circle(12f, 15.5f, 0.6f)
    }
}

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcTo(r, r, 0f, false, true, cx + r, cy)
    arcTo(r, r, 0f, false, true, cx - r, cy)
    close()
}

private fun glyph(name: String, body: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = "MacroGlyph.$name",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.75f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = body,
    ).build()
