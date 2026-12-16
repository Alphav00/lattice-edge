package dev.lattice.edge.ui.theme

import android.graphics.Matrix
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lattice.edge.model.EngineId

/**
 * Chromatic mood states for the responsive Mood Ring effect.
 * Maps live inference/app state to multi-stop instrument spectrums.
 */
enum class InstrumentMood {
    /** Idle / resting instrument state — cool slate-cobalt resonance. */
    CALM,
    /** Active input / user focus — crisp primary-tertiary shimmer. */
    FOCUSED,
    /** Local on-device inference (Nano / Gemma / GGUF) — emerald-teal flow. */
    LOCAL_FLOW,
    /** Remote Open WebUI link — cyan-cobalt pulse. */
    REMOTE_LINK,
    /** Fallback or pending authorization — amber-gold caution band. */
    CAUTION,
    /** Error / hard-stop gate — crimson-coral fault band. */
    FAULT,
    /** High-energy VFX / cel-action accent — crimson-gold-cobalt triad. */
    VFX_CHARGE,
}

@Immutable
data class MoodRingPalette(
    val lead: Color,
    val mid: Color,
    val tail: Color,
    val cycleMs: Int,
)

/** Maps engine routing and streaming state to a responsive [InstrumentMood]. */
fun moodFor(
    engine: EngineId?,
    streaming: Boolean = false,
    fellBack: Boolean = false,
    failed: Boolean = false,
): InstrumentMood = when {
    failed -> InstrumentMood.FAULT
    fellBack -> InstrumentMood.CAUTION
    engine == EngineId.OWUI -> InstrumentMood.REMOTE_LINK
    engine != null && streaming -> InstrumentMood.LOCAL_FLOW
    streaming -> InstrumentMood.FOCUSED
    else -> InstrumentMood.CALM
}

@Composable
fun InstrumentMood.palette(): MoodRingPalette {
    val cs = MaterialTheme.colorScheme
    val ext = LocalInstrumentColors.current
    return when (this) {
        InstrumentMood.CALM -> MoodRingPalette(
            lead = cs.outline,
            mid = cs.primary.copy(alpha = 0.7f),
            tail = cs.outlineVariant,
            cycleMs = 6400,
        )
        InstrumentMood.FOCUSED -> MoodRingPalette(
            lead = cs.primary,
            mid = cs.tertiary,
            tail = cs.primaryContainer,
            cycleMs = 3600,
        )
        InstrumentMood.LOCAL_FLOW -> MoodRingPalette(
            lead = ext.signalLocal,
            mid = cs.tertiary,
            tail = ext.signalLocal.copy(alpha = 0.45f),
            cycleMs = 2600,
        )
        InstrumentMood.REMOTE_LINK -> MoodRingPalette(
            lead = ext.signalRemote,
            mid = cs.primary,
            tail = ext.signalRemote.copy(alpha = 0.45f),
            cycleMs = 2800,
        )
        InstrumentMood.CAUTION -> MoodRingPalette(
            lead = ext.signalCaution,
            mid = if (ext.coldOccult) ColdOccultPalette.ember else Color(0xFFF97316),
            tail = ext.signalCaution.copy(alpha = 0.5f),
            cycleMs = 2200,
        )
        InstrumentMood.FAULT -> MoodRingPalette(
            lead = ext.signalFault,
            mid = if (ext.coldOccult) ColdOccultPalette.neon else Color(0xFFEF4444),
            tail = ext.signalFault.copy(alpha = 0.45f),
            cycleMs = 1800,
        )
        InstrumentMood.VFX_CHARGE -> MoodRingPalette(
            lead = if (ext.coldOccult) ColdOccultPalette.emberHot else Color(0xFFFF2A4B),
            mid = if (ext.coldOccult) ColdOccultPalette.gold else Color(0xFFFFD60A),
            tail = cs.primary,
            cycleMs = 1600,
        )
    }
}

/**
 * Responsive Mood Ring border modifier.
 *
 * Smoothly interpolates chromatic stops via [InstrumentMotion.effectDefault] when [mood] changes,
 * and sweeps a luminous chromatic ring around [shape] while [active] is true.
 * Automatically degrades to a static high-contrast semantic outline when reduced motion is enabled
 * or in Preview / Paparazzi screenshot tests.
 */
fun Modifier.moodRing(
    mood: InstrumentMood,
    shape: Shape,
    active: Boolean = true,
    strokeWidth: Dp = 2.dp,
    intensity: Float = 1f,
): Modifier = composed {
    val target = mood.palette()
    val lead by animateColorAsState(target.lead, InstrumentMotion.effectDefault(), label = "moodLead")
    val mid by animateColorAsState(target.mid, InstrumentMotion.effectDefault(), label = "moodMid")
    val tail by animateColorAsState(target.tail, InstrumentMotion.effectDefault(), label = "moodTail")
    val reduced = rememberReducedMotion()
    val animate = active && !reduced

    // The sweep and pulse are read in the draw phase only: a frame redraws the ring, it never recomposes.
    val angle: State<Float>?
    val pulse: State<Float>?
    if (animate) {
        val transition = rememberInfiniteTransition(label = "moodRing")
        angle = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = target.cycleMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "moodSweep",
        )
        pulse = transition.animateFloat(
            initialValue = 0.72f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = target.cycleMs / 2),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "moodPulse",
        )
    } else {
        angle = null
        pulse = null
    }
    val restAlpha = if (active) 0.92f else 0.45f

    this.drawWithCache {
        val strokePx = strokeWidth.toPx()
        val stroke = Stroke(width = strokePx)
        val outline = shape.createOutline(size, layoutDirection, this)
        val center = Offset(size.width / 2f, size.height / 2f)
        // The colours turn, not the outline: the shader's matrix rotates, so a rounded box stays put.
        val shader = SweepGradientShader(center, listOf(lead, mid, tail, lead))
        val brush = ShaderBrush(shader)
        val turn = Matrix()
        onDrawWithContent {
            drawContent()
            if (angle != null && pulse != null) {
                val a = (pulse.value * intensity).coerceIn(0.15f, 1f)
                turn.setRotate(angle.value, center.x, center.y)
                shader.setLocalMatrix(turn)
                drawOutline(outline = outline, brush = brush, alpha = a, style = stroke)
            } else {
                val a = (restAlpha * intensity).coerceIn(0.15f, 1f)
                drawOutline(outline = outline, color = lead, alpha = a, style = stroke)
            }
        }
    }
}
