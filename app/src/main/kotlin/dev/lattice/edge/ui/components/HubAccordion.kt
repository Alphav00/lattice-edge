package dev.lattice.edge.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.AeroPanelShape
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.isAero

/** One section of a [HubAccordion]. */
data class HubAccordionSection(
    val key: String,
    val title: String,
    val subtitle: String? = null,
    val content: @Composable ColumnScope.() -> Unit,
)

/**
 * A stack of sections that open and close under their headers.
 *
 * The caller owns the open sections through [state], so one state can drive several places on the
 * screen. Every header is a toggle button that says "Expanded" or "Collapsed", and a section
 * opens and closes with a short animation unless the system asks for reduced motion.
 *
 * Presentational only: live data must pass through the private-mode gate before it reaches here.
 */
@Composable
fun HubAccordion(
    sections: List<HubAccordionSection>,
    state: HubAccordionState,
    onStateChange: (HubAccordionState) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
        sections.forEach { section ->
            HubAccordionItem(
                section = section,
                expanded = state.isExpanded(section.key),
                stateLabel = state.stateDescription(section.key),
                onExpandedChange = { open ->
                    onStateChange(if (open) state.expand(section.key) else state.collapse(section.key))
                },
            )
        }
    }
}

/** One section of the accordion: a header and the body that follows it. */
@Composable
private fun HubAccordionItem(
    section: HubAccordionSection,
    expanded: Boolean,
    stateLabel: String,
    onExpandedChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = if (isAero()) AeroPanelShape else MaterialTheme.shapes.large
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (expanded) cs.surfaceContainer else Color.Transparent)
            .border(1.dp, if (expanded) cs.primary.copy(alpha = 0.4f) else cs.outlineVariant, shape),
    ) {
        HubSectionHeader(
            title = section.title,
            subtitle = section.subtitle,
            expanded = expanded,
            stateLabel = stateLabel,
            onExpandedChange = onExpandedChange,
        )
        HubSectionBody(expanded = expanded) {
            Column(Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.sm)) {
                section.content(this)
            }
        }
    }
}
