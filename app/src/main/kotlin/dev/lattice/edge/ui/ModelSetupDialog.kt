package dev.lattice.edge.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.RectangleShape
import dev.lattice.edge.ui.theme.InstrumentSpacing

/** Shows the first-run model setup walkthrough only when no local model is installed and not dismissed. */
internal fun shouldShowModelSetupDialog(hasModel: Boolean, dismissed: Boolean): Boolean =
    !hasModel && !dismissed

/** Simple local preference storing whether the user dismissed the first-run model setup dialog. */
internal class ModelSetupPrefs(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isDismissed(): Boolean = prefs.getBoolean(KEY_DISMISSED, false)

    fun markDismissed() {
        prefs.edit().putBoolean(KEY_DISMISSED, true).apply()
    }

    companion object {
        private const val PREFS_NAME = "model_setup_dialog"
        private const val KEY_DISMISSED = "dismissed"
    }
}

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
