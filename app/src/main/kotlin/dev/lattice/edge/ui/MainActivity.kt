package dev.lattice.edge.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.graph
import dev.lattice.edge.ui.theme.LatticeTheme
import dev.lattice.edge.service.AssistantService
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleStartExtra(intent)
        setContent {
            val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
            LatticeTheme(s.themeMode) { AppRoot(graph) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStartExtra(intent)
    }

    /** From the "Tap to start" notification or the tile: we are in the foreground, so FGS start is allowed. */
    private fun handleStartExtra(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_START_SERVICE, false) == true) {
            graph.appScope.launch { graph.settings.setServiceEnabled(true) }
            runCatching { AssistantService.start(this) }
        }
    }

    override fun onStart() {
        super.onStart()
        graph.broker.uiVisible(true)
    }

    override fun onStop() {
        graph.broker.uiVisible(false)
        super.onStop()
    }

    companion object {
        const val EXTRA_START_SERVICE = "start_service"
    }
}
