package dev.lattice.edge.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.service.AssistantService
import dev.lattice.edge.ui.theme.Halo
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun StatusScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by AssistantService.running.collectAsStateWithLifecycle()
    val decision by graph.router.lastDecision.collectAsStateWithLifecycle()
    val gemmaState by graph.gemma.state.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    var engines by remember { mutableStateOf<Map<EngineId, Boolean>>(emptyMap()) }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(refresh) {
        engines = mapOf(
            EngineId.NANO to graph.nano.available(),
            EngineId.GEMMA to graph.gemma.available(),
            EngineId.OWUI to (graph.network.isOnline() && graph.owui.available()),
        )
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Always-on service", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(checked = running, onCheckedChange = { on ->
                scope.launch { graph.settings.setServiceEnabled(on) }
                if (on) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    runCatching { AssistantService.start(ctx) }
                } else {
                    AssistantService.stop(ctx)
                }
            })
        }
        EngineChip(if (running) "service: running" else "service: standby", if (running) Halo.EMERALD else Halo.AMBER)

        HorizontalDivider()
        Text("Engines", style = MaterialTheme.typography.titleMedium)
        EngineId.entries.forEach { e ->
            val ok = engines[e]
            val state = when (ok) { null -> "checking"; true -> "available"; false -> "unavailable" }
            val halo = when (ok) { null -> Halo.AMBER; false -> Halo.CORAL; true -> if (e.local) Halo.EMERALD else Halo.CYAN }
            EngineChip("${e.label}: $state", halo)
        }
        Text("Gemma engine: $gemmaState", style = MaterialTheme.typography.bodySmall)
        Text("Network: " + if (graph.network.isOnline()) "online" else "offline", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { graph.owui.invalidateHealth(); refresh++ }) { Text("Refresh") }

        HorizontalDivider()
        Text("Last route decision", style = MaterialTheme.typography.titleMedium)
        val d = decision
        if (d == null) {
            Text("None yet")
        } else {
            Text("Order: " + d.order.joinToString(" > ") { it.label })
            Text("Reason: ${d.reason}")
            Text("Tools needed: ${d.needsTools}")
            Text("At: " + DateFormat.getTimeInstance().format(Date(d.atMillis)), style = MaterialTheme.typography.bodySmall)
        }
    }
}
