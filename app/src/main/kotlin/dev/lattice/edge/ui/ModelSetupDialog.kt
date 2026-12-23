package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.RectangleShape
import dev.lattice.edge.ui.theme.InstrumentSpacing

/**
 * Shows the first-run model setup walkthrough until a local chat model exists (#458 F3).
 * [snoozedThisSession] is the "Later" snooze held in saveable UI state only; it is never written to
 * SharedPreferences, so a fresh launch re-prompts. [onSettingsTab] hides the dialog while the Open
 * Settings path is active; leaving Settings without installing a model brings the walkthrough back.
 */
internal fun shouldShowModelSetupDialog(
    hasModel: Boolean,
    snoozedThisSession: Boolean,
    onSettingsTab: Boolean,
): Boolean = !hasModel && !snoozedThisSession && !onSettingsTab

/**
 * True only when a local chat model file is present on disk (#458 F2).
 * A decision-model install ([decisionModelInstalledMb], from DecisionUi.installedMb) never counts:
 * a stale record, or a decision model with no LiteRT/GGUF chat file, must not suppress the
 * first-run walkthrough. The parameter is accepted so the contract is testable.
 */
@Suppress("UNUSED_PARAMETER")
internal fun hasLocalChatModel(
    litertFilePresent: Boolean,
    ggufFilePresent: Boolean,
    decisionModelInstalledMb: Long?,
): Boolean = litertFilePresent || ggufFilePresent

/** Minimal first-run walkthrough directing users to Settings -> Models without hardcoding external URLs. */
@Composable
internal fun ModelSetupDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        shape = RectangleShape,
        onDismissRequest = onDismiss,
        title = { Text("Set up your on-device model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                Text(
                    "Lattice Edge runs AI models directly on your phone, so you need to download a model file before chatting.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "1. Open Settings → Models.\n" +
                        "2. Use the built-in Download button or Import file picker to load a .litertlm or .gguf model.\n" +
                        "3. Once loaded, Chat, Decide, Prompts, and Runner unlock automatically on-device.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) {
                Text("Open Settings")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Later")
            }
        },
    )
}
