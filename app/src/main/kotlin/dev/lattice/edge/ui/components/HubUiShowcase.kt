package dev.lattice.edge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.InstrumentSpacing

private val showcaseTabs = listOf(
    HubTabSpec(key = "signals", label = "Signals", badge = "3"),
    HubTabSpec(key = "runtime", label = "Runtime"),
    HubTabSpec(key = "telemetry", label = "Telemetry"),
)

private val showcaseSections = listOf(
    HubAccordionSection(
        key = "router",
        title = "Router",
        subtitle = "Where the last reply went",
    ) {
        Text(
            text = "The router picked the on-device engine.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    },
    HubAccordionSection(
        key = "engines",
        title = "Engines",
        subtitle = "What is ready",
    ) {
        Text(
            text = "Nano and LiteRT-LM are ready.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    },
)

private val showcaseTabCopy = mapOf(
    "signals" to "Three signals came in from the router.",
    "runtime" to "The app is running on device.",
    "telemetry" to "The last reply took 1.2 seconds.",
)

/**
 * A gallery of the Hub UI kit: a tab strip, an accordion and a controlled expandable section.
 *
 * This is where the three pieces meet. Each one is wired the way a screen wires it, with the state
 * held by the caller and the keyboard rules taken from the shared helpers.
 */
@Composable
fun HubUiShowcase(modifier: Modifier = Modifier) {
    var selectedTab by remember { mutableStateOf(showcaseTabs.first().key) }
    var accordion by remember { mutableStateOf(HubAccordionState()) }
    var details by remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = InstrumentSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
    ) {
        GroupLabel("Tabs")
        HubTabRow(tabs = showcaseTabs, selectedKey = selectedTab, onSelect = { selectedTab = it })
        Panel(title = "Tab body", meta = selectedTab) {
            Text(
                text = showcaseTabCopy[selectedTab] ?: "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        GroupLabel("Accordion")
        HubAccordion(sections = showcaseSections, state = accordion, onStateChange = { accordion = it })
        GroupLabel("Expandable")
        HubExpandableSection(
            title = "Runtime details",
            subtitle = "Controlled by the screen",
            expanded = details,
            onExpandedChange = { details = it },
        ) {
            Text(
                text = "The body follows the state the screen holds.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
