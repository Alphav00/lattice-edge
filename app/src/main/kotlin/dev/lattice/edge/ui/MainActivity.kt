package dev.lattice.edge.ui

import dev.lattice.edge.data.HexStyle
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.graph
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import dev.lattice.edge.service.AssistantService
import dev.lattice.edge.voice.AppPresence
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var incomingSavePromptText by mutableStateOf<String?>(null)
    private var editPromptId by mutableStateOf<String?>(null)
    private var editMacroId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
            LatticeEdgeTheme(s.themeMode, hexStyle = s.hexStyles[s.themeMode.canonical()] ?: HexStyle.DEFAULT) {
                dev.lattice.edge.PrivacyWarnHost(graph.privacyWarnings)
                AppRoot(
                    graph = graph,
                    incomingSavePromptText = incomingSavePromptText,
                    onConsumeIncomingSavePrompt = { incomingSavePromptText = null },
                    editPromptId = editPromptId,
                    editMacroId = editMacroId,
                    onConsumeEditRequest = { editPromptId = null; editMacroId = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Handles service start extras plus PROCESS_TEXT / SEND text-to-prompt-library intents. */
    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_START_SERVICE, false)) {
            graph.appScope.launch { graph.settings.setServiceEnabled(true) }
            runCatching { AssistantService.start(this) }
        }
        intent.getStringExtra(EXTRA_EDIT_PROMPT_ID)?.let { editPromptId = it }
        intent.getStringExtra(EXTRA_EDIT_MACRO_ID)?.let { editMacroId = it }
        val text = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND -> if (intent.type == "text/plain") intent.getStringExtra(Intent.EXTRA_TEXT) else null
            else -> null
        }?.trim()
        if (!text.isNullOrEmpty()) {
            incomingSavePromptText = text
        }
    }

    override fun onStart() {
        super.onStart()
        graph.broker.uiVisible(true)
        // The floating bubble steps aside while the app is open: Val is docked in the Hub's core here.
        AppPresence.onStart()
    }

    override fun onStop() {
        graph.broker.uiVisible(false)
        AppPresence.onStop(isChangingConfigurations)
        super.onStop()
    }

    companion object {
        const val EXTRA_START_SERVICE = "start_service"
        /** Saved prompt id to open in the Prompt Library editor (sent by the keyboard drawer). */
        const val EXTRA_EDIT_PROMPT_ID = "edit_prompt_id"
        /** Custom macro id to open in the Prompt Library editor (sent by the keyboard drawer). */
        const val EXTRA_EDIT_MACRO_ID = "edit_macro_id"
    }
}
