package dev.lattice.edge.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.pressFeedback
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn

/** One tab of a [HubTabRow]. */
data class HubTabSpec(
    val key: String,
    val label: String,
    /** A short count or state shown under the label. */
    val badge: String? = null,
)

/**
 * The tab strip of the Hub.
 *
 * The strip is a selectable group and every tab is a tab for a screen reader, so TalkBack reads
 * "tab, 2 of 4, selected". The arrow keys walk along the strip and wrap around its ends, Home and
 * End jump to the first and the last tab, and the focus follows the selection. The caller owns the
 * selection: [selectedKey] is the tab that is open and [onSelect] asks for a different one.
 *
 * Presentational only: live data must pass through the private-mode gate before it reaches here.
 */
@Composable
fun HubTabRow(
    tabs: List<HubTabSpec>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isNotEmpty()) {
        val selectedIndex = HubTabSelection.normalize(tabs.indexOfFirst { it.key == selectedKey }, tabs.size)
        val requesters = remember(tabs.size) { List(tabs.size) { FocusRequester() } }
        // AUD-009: the strip fades at an edge with more tabs beyond it and keeps the open tab in view.
        val scroll = rememberScrollState()
        val spans = rememberStripSpans()
        ScrollSelectedIntoView(scroll, spans, selectedIndex)
        Row(
            modifier
                .horizontalScrollFade(scroll)
                .horizontalScroll(scroll)
                .selectableGroup()
                .semantics { isTraversalGroup = true }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    val direction = when (event.key) {
                        Key.DirectionRight, Key.DirectionDown -> HubTabDirection.NEXT
                        Key.DirectionLeft, Key.DirectionUp -> HubTabDirection.PREVIOUS
                        Key.MoveHome -> HubTabDirection.FIRST
                        Key.MoveEnd -> HubTabDirection.LAST
                        else -> return@onKeyEvent false
                    }
                    val next = HubTabSelection.indexAfter(direction, selectedIndex, tabs.size)
                    if (next == selectedIndex) return@onKeyEvent false
                    onSelect(tabs[next].key)
                    requesters.getOrNull(next)?.requestFocus()
                    true
                },
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, tab ->
                Box(Modifier.stripSpan(spans, index)) {
                    HubTabItem(
                        spec = tab,
                        selected = index == selectedIndex,
                        index = index,
                        count = tabs.size,
                        requester = requesters.getOrNull(index),
                        onSelect = { onSelect(tab.key) },
                    )
                }
            }
        }
    }
}

/** One tab of the strip: a label, an optional badge and the border that marks the open tab. */
@Composable
private fun HubTabItem(
    spec: HubTabSpec,
    selected: Boolean,
    index: Int,
    count: Int,
    requester: FocusRequester?,
    onSelect: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = if (isAero()) AeroTileShape else MaterialTheme.shapes.small
    val interaction = remember { MutableInteractionSource() }
    val reduced = rememberReducedMotion()
    val fill by animateColorAsState(
        targetValue = if (selected) cs.primaryContainer else Color.Transparent,
        animationSpec = if (reduced) snap() else tween(durationMillis = HubUiTokens.SELECT_DURATION_MS),
        label = "hubTabFill",
    )
    Column(
        Modifier
            .heightIn(min = HubUiTokens.minTouchTarget)
            .widthIn(min = HubUiTokens.minTouchTarget)
            .pressFeedback(interaction)
            .clip(shape)
            .background(fill)
            .then(if (selected) Modifier.border(2.dp, cs.primary, shape) else Modifier)
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .selectable(selected, interaction, null, role = Role.Tab) { onSelect() }
            .semantics { stateDescription = HubTabSelection.position(index, count) }
            .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = spec.label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        spec.badge?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
