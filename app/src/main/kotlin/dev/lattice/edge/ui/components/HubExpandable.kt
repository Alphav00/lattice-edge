package dev.lattice.edge.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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

/**
 * One section that opens and closes under its header.
 *
 * The section is controlled: the caller holds [expanded] and answers with [onExpandedChange], so
 * one state can drive the header of a panel and the body of another. The header is a toggle button
 * that says "Expanded" or "Collapsed", and the body appears with a short animation unless the
 * system asks for reduced motion.
 *
 * Presentational only: live data must pass through the private-mode gate before it reaches here.
 */
@Composable
fun HubExpandableSection(
    title: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = if (isAero()) AeroPanelShape else MaterialTheme.shapes.large
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (expanded) cs.surfaceContainer else Color.Transparent)
            .border(1.dp, if (expanded) cs.primary.copy(alpha = 0.4f) else cs.outlineVariant, shape),
    ) {
        HubSectionHeader(
            title = title,
            subtitle = subtitle,
            expanded = expanded,
            onExpandedChange = onExpandedChange,
        )
        HubSectionBody(expanded = expanded) {
            Column(Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.sm)) {
                content()
            }
        }
    }
}
