package dev.lattice.edge.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.InstrumentSpacing
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import dev.lattice.edge.ui.theme.pressFeedback

/**
 * The header of a section that opens and closes: the title, an optional second line and a
 * chevron. It is a toggle button, so a screen reader says "Expanded" or "Collapsed" and Enter or
 * Space opens and closes it.
 *
 * Presentational only: live data must pass through the private-mode gate before it reaches here.
 */
@Composable
internal fun HubSectionHeader(
    title: String,
    subtitle: String?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    stateLabel: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = HubUiTokens.minTouchTarget)
            .pressFeedback(interaction)
            .toggleable(
                interactionSource = interaction,
                indication = null,
                value = expanded,
                role = Role.Button,
                onValueChange = onExpandedChange,
            )
            .semantics { stateDescription = stateLabel ?: if (expanded) "Expanded" else "Collapsed" }
            .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HubChevron(expanded = expanded, tint = cs.onSurfaceVariant)
    }
}

/**
 * The body of a section: it appears and disappears with a short animation, and it does not move
 * at all when the system asks for reduced motion.
 */
@Composable
internal fun HubSectionBody(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = rememberReducedMotion()
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(animationSpec = hubSizeSpec(reduced)) +
            fadeIn(animationSpec = hubFadeSpec(reduced)),
        exit = shrinkVertically(animationSpec = hubSizeSpec(reduced, closing = true)) +
            fadeOut(animationSpec = hubFadeSpec(reduced, closing = true)),
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

/** The chevron of a section header: a small triangle that turns when the section opens. */
@Composable
internal fun HubChevron(expanded: Boolean, tint: Color) {
    val reduced = rememberReducedMotion()
    val turn by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = if (reduced) 0 else HubUiTokens.EXPAND_DURATION_MS),
        label = "hubChevron",
    )
    Canvas(Modifier.size(20.dp).graphicsLayer { rotationZ = turn }) {
        val path = Path().apply {
            moveTo(size.width * 0.2f, size.height * 0.42f)
            lineTo(size.width * 0.8f, size.height * 0.42f)
            lineTo(size.width * 0.5f, size.height * 0.72f)
            close()
        }
        drawPath(path, tint)
    }
}
