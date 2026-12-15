package dev.lattice.edge.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Shared overflow treatment for horizontally scrolled strips (AUD-009 Status tabs, AUD-010 Horus tabs,
 * AUD-011 keyboard toolbar). Apply [horizontalScrollFade] before `horizontalScroll(state)` so it fades
 * the viewport edge on each side that still has content to scroll to; that fade is the affordance.
 */
fun Modifier.horizontalScrollFade(state: ScrollState, fade: Dp = 24.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = fade.toPx().coerceAtMost(size.width / 2)
            if (state.canScrollBackward) {
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = w),
                    size = Size(w, size.height),
                    blendMode = BlendMode.DstIn,
                )
            }
            if (state.canScrollForward) {
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
                    topLeft = Offset(size.width - w, 0f),
                    size = Size(w, size.height),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

/** Each item's start x and width inside the strip's content, keyed by index. */
typealias StripSpans = SnapshotStateMap<Int, Pair<Int, Int>>

@Composable
fun rememberStripSpans(): StripSpans = remember { mutableStateMapOf() }

/** Records where item [index] sits in the (unscrolled) strip content. */
fun Modifier.stripSpan(spans: StripSpans, index: Int): Modifier =
    onGloballyPositioned { spans[index] = it.positionInParent().x.roundToInt() to it.size.width }

/** Scrolls the strip so item [selected] is fully visible whenever the selection or the viewport changes. */
@Composable
fun ScrollSelectedIntoView(state: ScrollState, spans: StripSpans, selected: Int) {
    val span = spans[selected]
    LaunchedEffect(selected, span, state.viewportSize) {
        val (x, w) = span ?: return@LaunchedEffect
        val viewport = state.viewportSize
        if (viewport <= 0) return@LaunchedEffect
        val target = when {
            x < state.value -> x
            x + w > state.value + viewport -> x + w - viewport
            else -> return@LaunchedEffect
        }
        state.animateScrollTo(target)
    }
}
