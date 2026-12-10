package dev.lattice.edge.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import dev.lattice.edge.model.EngineId
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Tactile Instrument spring physics presets (lattice-instrument v1.0.0). */
object InstrumentMotion {
    fun <T> spatialFast(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 1400f)
    fun <T> spatialDefault(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 700f)
    fun <T> effectFast(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = 3800f)
    fun <T> effectDefault(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = 1600f)
}

/** True when system animator or transition duration scale is 0, or in Preview/Paparazzi mode. */
@Composable
fun rememberReducedMotion(): Boolean {
    if (LocalInspectionMode.current) return true
    val ctx = LocalContext.current
    return remember(ctx) {
        val cr = ctx.contentResolver
        runCatching {
            Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
                Settings.Global.getFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

/** Semantic signal classification for engine, gate, and status indicators. */
enum class SignalKind { LOCAL, REMOTE, CAUTION, FAULT }

fun signalFor(engine: EngineId?, fellBack: Boolean, failed: Boolean): SignalKind = when {
    failed -> SignalKind.FAULT
    fellBack || engine == null -> SignalKind.CAUTION
    engine == EngineId.OWUI -> SignalKind.REMOTE
    else -> SignalKind.LOCAL
}

@Composable
@ReadOnlyComposable
fun SignalKind.color(): Color = LocalInstrumentColors.current.let {
    when (this) {
        SignalKind.LOCAL -> it.signalLocal
        SignalKind.REMOTE -> it.signalRemote
        SignalKind.CAUTION -> it.signalCaution
        SignalKind.FAULT -> it.signalFault
    }
}

/** Crisp 1dp semantic signal border. */
@Composable
fun Modifier.signalBorder(signal: SignalKind, shape: Shape): Modifier =
    this.border(1.dp, signal.color(), shape)

/** 2dp high-contrast primary focus ring. */
@Composable
fun Modifier.focusRing(shape: Shape): Modifier =
    this.border(2.dp, MaterialTheme.colorScheme.primary, shape)

/**
 * Press feedback: triggers 12ms ERM SegmentTick haptic click on press.
 * Pass the same [interaction] to the clickable/Button.
 *
 * A [Modifier.Node], not a composable factory: the node collects the interaction stream while it is
 * attached and fires the haptic from the press itself, with no per-call LaunchedEffect or state.
 */
fun Modifier.pressFeedback(
    interaction: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier = this then PressFeedbackElement(interaction, enabled)

private data class PressFeedbackElement(
    val interaction: MutableInteractionSource,
    val enabled: Boolean,
) : ModifierNodeElement<PressFeedbackNode>() {
    override fun create() = PressFeedbackNode(interaction, enabled)

    override fun update(node: PressFeedbackNode) {
        node.update(interaction, enabled)
    }
}

private class PressFeedbackNode(
    private var interaction: MutableInteractionSource,
    private var enabled: Boolean,
) : Modifier.Node(), CompositionLocalConsumerModifierNode {
    private var job: Job? = null

    override fun onAttach() {
        listen()
    }

    override fun onDetach() {
        // The node's coroutineScope is cancelled on detach; drop the stale handle.
        job = null
    }

    fun update(next: MutableInteractionSource, nextEnabled: Boolean) {
        enabled = nextEnabled
        if (next == interaction) return
        job?.cancel()
        interaction = next
        if (isAttached) listen()
    }

    private fun listen() {
        job = coroutineScope.launch {
            interaction.interactions.collect { event ->
                if (enabled && event is PressInteraction.Press) {
                    currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
            }
        }
    }
}

// Legacy Effects.kt compatibility wrappers retained for Wave 2-3 incremental migration.

@Deprecated("Use SignalKind")
enum class Halo { EMERALD, CYAN, AMBER, CORAL }

@Suppress("DEPRECATION")
@Deprecated("Use signalFor")
fun haloFor(engine: EngineId?, fellBack: Boolean, failed: Boolean): Halo = when (signalFor(engine, fellBack, failed)) {
    SignalKind.FAULT -> Halo.CORAL
    SignalKind.CAUTION -> Halo.AMBER
    SignalKind.REMOTE -> Halo.CYAN
    SignalKind.LOCAL -> Halo.EMERALD
}

@Suppress("DEPRECATION")
@Composable
@ReadOnlyComposable
@Deprecated("Use SignalKind.color")
fun Halo.color(): Color = when (this) {
    Halo.EMERALD -> SignalKind.LOCAL.color()
    Halo.CYAN -> SignalKind.REMOTE.color()
    Halo.AMBER -> SignalKind.CAUTION.color()
    Halo.CORAL -> SignalKind.FAULT.color()
}

@Suppress("DEPRECATION")
@Composable
@Deprecated("Use Modifier.signalBorder")
fun Modifier.halo(halo: Halo, shape: Shape): Modifier = this.border(1.dp, halo.color(), shape)

@Composable
@Deprecated("Removed in Tactile Instrument; use tonal surfaceContainer and 1dp outlineVariant")
fun Modifier.bevel(glossy: Boolean = false): Modifier = this

@Deprecated("Use InstrumentMotion.spatialFast")
val SpringBounce = CubicBezierEasing(0.2f, 0f, 0f, 1f)
