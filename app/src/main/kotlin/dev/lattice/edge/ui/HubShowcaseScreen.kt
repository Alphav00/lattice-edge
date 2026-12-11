package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.lattice.edge.ui.components.HubUiShowcase
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.ScreenHeader

/**
 * The Hub UI kit on a screen of its own.
 *
 * The tab strip, the accordion and the expandable section sit together here, so the keyboard rules
 * and the screen reader behaviour can be tried without leaving the app.
 */
@Composable
fun HubShowcaseScreen(onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(title = "Hub UI", subtitle = "Tabs, accordions and expandable sections") {
                PillButton(text = "Close", onClick = onClose)
            }
            HubUiShowcase(Modifier.fillMaxWidth())
        }
    }
}
