package dev.lattice.edge

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The one-time warning shown before Private or screen reading is first turned on (Chi 2026-12-19). */
enum class WarnKind(val title: String, val body: String) {
    PRIVATE(
        "Turn on Private?",
        "Private keeps the AI on your phone and leaves the chat out of memory. Lab build: web search and other online " +
            "tools are NOT blocked, and each one asks you first. Tapping Allow can send what you typed to the web. This warning shows once.",
    ),
    SCREEN(
        "Turn on screen reading?",
        "HexCore will read the text of the app in front when you ask. It stays on your phone and passwords are masked, " +
            "but anything on screen can be read. This warning shows once.",
    ),
}

class PrivacyWarning(val kind: WarnKind, val onConfirm: () -> Unit)

/** Turning Private or screen reading on goes through here so the warning shows the first time only. */
class PrivacyWarnings(private val graph: AppGraph) {
    private val _pending = MutableStateFlow<PrivacyWarning?>(null)
    val pending: StateFlow<PrivacyWarning?> = _pending

    fun requestPrivate(on: Boolean) {
        graph.appScope.launch {
            if (on && !graph.settings.snapshot().warnedPrivate) {
                _pending.value = PrivacyWarning(WarnKind.PRIVATE) {
                    graph.appScope.launch { graph.settings.setWarnedPrivate(); graph.settings.setPrivate(true) }
                }
            } else graph.settings.setPrivate(on)
        }
    }

    fun requestScreen(on: Boolean) {
        graph.appScope.launch {
            if (on && !graph.settings.snapshot().warnedScreen) {
                _pending.value = PrivacyWarning(WarnKind.SCREEN) {
                    graph.appScope.launch { graph.settings.setWarnedScreen(); graph.settings.setScreenContextEnabled(true) }
                }
            } else graph.settings.setScreenContextEnabled(on)
        }
    }

    fun dismiss() { _pending.value = null }
}

@Composable
fun PrivacyWarnHost(warnings: PrivacyWarnings) {
    val w by warnings.pending.collectAsStateWithLifecycle()
    w?.let { p ->
        AlertDialog(
            onDismissRequest = { warnings.dismiss() },
            title = { Text(p.kind.title) },
            text = { Text(p.kind.body) },
            confirmButton = { TextButton(onClick = { warnings.dismiss(); p.onConfirm() }) { Text("Turn on") } },
            dismissButton = { TextButton(onClick = { warnings.dismiss() }) { Text("Cancel") } },
        )
    }
}
