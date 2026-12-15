package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.CodeStyle

/**
 * Body of the write-tool confirmation dialog (ConfirmationBroker request with a heading):
 * the server and tool ("Lattice portal → transfer__upload") and the arguments as sent.
 * When the request has no target label, the plain summary is shown instead.
 */
@Composable
fun WriteToolConfirmContent(
    targetLabel: String?,
    argumentsText: String?,
    summary: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier) {
        if (targetLabel != null) {
            Text(targetLabel, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            if (!argumentsText.isNullOrBlank()) {
                Text(argumentsText, style = CodeStyle, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        } else {
            Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}
