package dev.lattice.edge.ui.components
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ui.theme.CelImpactStyle
import dev.lattice.edge.ui.theme.InstrumentSans
import dev.lattice.edge.ui.theme.LocalInstrumentColors

/**
 * Visual typography presets inspired by Viewtiful Joe's cel-shaded comic aesthetic:
 * bold heavy ink outlines, hard zero-blur comic drop shadows, and kinetic tilt.
 */
enum class CelTextPreset(
    val fontSize: TextUnit,
    val lineHeight: TextUnit,
    val letterSpacing: TextUnit,
    val strokeWidth: Dp,
    val shadowOffset: Dp,
    val defaultTiltDeg: Float,
) {
    /** Hero banner headline — high-impact cel-shaded display title. */
    HERO(
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-1.2).sp,
        strokeWidth = 3.5.dp,
        shadowOffset = 3.dp,
        defaultTiltDeg = -2.2f,
    ),
    /** Card / section punch title — crisp outline with subtle tilt. */
    IMPACT(
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.6).sp,
        strokeWidth = 2.5.dp,
        shadowOffset = 2.dp,
        defaultTiltDeg = -1.2f,
    ),
    /** Compact action stamp / VFX badge — tight outline, level baseline. */
    STAMP(
        fontSize = 13.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.8.sp,
        strokeWidth = 1.8.dp,
        shadowOffset = 1.5.dp,
        defaultTiltDeg = 0f,
    ),
}

/**
 * Viewtiful Joe–inspired cel-shaded display text.
 *
 * Renders three layered passes:
 * 1. Hard offset comic ink shadow (zero soft blur).
 * 2. Thick cel-ink perimeter stroke ([StrokeJoin.Round]).
 * 3. High-contrast foreground fill.
 */
@Composable
fun CelDisplayText(
    text: String,
    modifier: Modifier = Modifier,
    preset: CelTextPreset = CelTextPreset.IMPACT,
    fillColor: Color = MaterialTheme.colorScheme.onSurface,
    outlineColor: Color = when {
        isColdOccult() -> ColdOccultPalette.void
        LocalInstrumentColors.current.dark -> Color(0xFF05070B)
        else -> Color(0xFF11141A)
    },
    shadowColor: Color = MaterialTheme.colorScheme.primary,
    uppercase: Boolean = true,
    tiltDegrees: Float = preset.defaultTiltDeg,
    maxLines: Int = 2,
) {
    val label = if (uppercase) text.uppercase() else text
    val strokePx = with(LocalDensity.current) { preset.strokeWidth.toPx() }
    val baseStyle = CelImpactStyle.copy(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Black,
        fontSize = preset.fontSize,
        lineHeight = preset.lineHeight,
        letterSpacing = preset.letterSpacing,
    )
    val strokeStyle: TextStyle = baseStyle.copy(
        drawStyle = Stroke(
            width = strokePx,
            miter = 4f,
            join = StrokeJoin.Round,
        ),
    )

    Box(
        modifier = modifier
            .semantics { heading() }
            .graphicsLayer { rotationZ = tiltDegrees },
    ) {
        // Pass 1: Hard comic offset shadow (no blur)
        Text(
            text = label,
            style = baseStyle,
            color = shadowColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset(x = preset.shadowOffset, y = preset.shadowOffset),
        )
        // Pass 2: Thick cel-shaded ink stroke
        Text(
            text = label,
            style = strokeStyle,
            color = outlineColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        // Pass 3: Crisp foreground fill
        Text(
            text = label,
            style = baseStyle,
            color = fillColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * High-contrast comic stamp tag pairing cel-shaded ink border with hard offset drop shadow.
 */
@Composable
fun CelStampBadge(
    text: String,
    modifier: Modifier = Modifier,
    accentColor: Color = if (isColdOccult()) ColdOccultPalette.gold else Color(0xFFFFD60A),
    inkColor: Color = if (isColdOccult()) ColdOccultPalette.void else Color(0xFF090B0E),
) {
    val shape = RoundedCornerShape(6.dp)
    Box(modifier = modifier) {
        Box(
            Modifier
                .matchParentSize()
                .offset(x = 2.dp, y = 2.dp)
                .background(inkColor, shape),
        )
        Box(
            Modifier
                .background(accentColor, shape)
                .border(2.dp, inkColor, shape)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                text = text.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = InstrumentSans,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 0.9.sp,
                ),
                color = inkColor,
                maxLines = 1,
            )
        }
    }
}
