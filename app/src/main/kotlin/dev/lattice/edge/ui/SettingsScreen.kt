package dev.lattice.edge.ui

import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.Backend
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.download.ModelDownloadWorker
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val saved by graph.secrets.saved.collectAsStateWithLifecycle(initialValue = emptySet())

    // OWUI fields. Secret fields start empty and are never pre-filled with stored values.
    var baseUrl by remember(settings.owuiBaseUrl) { mutableStateOf(settings.owuiBaseUrl) }
    var cfId by remember { mutableStateOf("") }
    var cfSecret by remember { mutableStateOf("") }
    var owuiKey by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<String?>(null) }

    var modelUrl by remember(settings.modelUrl) { mutableStateOf(settings.modelUrl) }
    val downloads by WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.UNIQUE)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val importStatus by graph.importer.status.collectAsStateWithLifecycle()
    val gemmaState by graph.gemma.state.collectAsStateWithLifecycle()
    var modelInfo by remember { mutableStateOf("") }
    var nanoStatus by remember { mutableStateOf("checking...") }
    var batteryExempt by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { graph.importer.import(it) }
    }

    LaunchedEffect(downloads, importStatus, gemmaState) {
        val f = graph.gemma.modelFile
        modelInfo = if (f.isFile) "Model file: ${f.length() / 1_000_000} MB" else "No model file yet"
    }
    LaunchedEffect(Unit) {
        nanoStatus = graph.nano.status().name
        batteryExempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Section("Open WebUI (through Cloudflare Access)")
        OutlinedTextField(
            baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(),
            label = { Text("Base URL") },
            placeholder = { Text(AppSettings.DEFAULT_OWUI_BASE_URL) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        SecretField("CF-Access-Client-Id", cfId, SecretKey.CF_CLIENT_ID in saved) { cfId = it }
        SecretField("CF-Access-Client-Secret", cfSecret, SecretKey.CF_CLIENT_SECRET in saved) { cfSecret = it }
        SecretField("OWUI API key", owuiKey, SecretKey.OWUI_API_KEY in saved) { owuiKey = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    graph.settings.setOwuiBaseUrl(baseUrl)
                    if (cfId.isNotBlank()) graph.secrets.put(SecretKey.CF_CLIENT_ID, cfId.trim())
                    if (cfSecret.isNotBlank()) graph.secrets.put(SecretKey.CF_CLIENT_SECRET, cfSecret.trim())
                    if (owuiKey.isNotBlank()) graph.secrets.put(SecretKey.OWUI_API_KEY, owuiKey.trim())
                    cfId = ""; cfSecret = ""; owuiKey = ""
                    graph.owui.invalidateHealth()
                    testResult = "Saved"
                }
            }) { Text("Save") }
            OutlinedButton(onClick = {
                scope.launch {
                    testResult = "Testing..."
                    val r = graph.owui.testConnection()
                    testResult = (r.httpCode?.let { "HTTP $it: " } ?: "") + r.message
                }
            }) { Text("Test connection") }
        }
        testResult?.let { Text(it) }
        Text(
            "Default OWUI model: " + settings.owuiModel.ifBlank { "none (pick one in Chat's model menu)" },
            style = MaterialTheme.typography.bodySmall,
        )

        HorizontalDivider()
        Section("Gemma 4 E2B (on-device, LiteRT-LM)")
        Text(modelInfo)
        Text("Engine: $gemmaState", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            modelUrl, { modelUrl = it }, Modifier.fillMaxWidth(),
            label = { Text("Model URL (.litertlm, https)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        val running = downloads.firstOrNull { !it.state.isFinished }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = running == null && modelUrl.startsWith("https://"), onClick = {
                scope.launch { graph.settings.setModelUrl(modelUrl) }
                ModelDownloadWorker.enqueue(ctx, modelUrl.trim())
            }) { Text("Download") }
            if (running != null) OutlinedButton(onClick = { ModelDownloadWorker.cancel(ctx) }) { Text("Cancel") }
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Import file") }
        }
        downloads.firstOrNull()?.let { Text(describe(it), style = MaterialTheme.typography.bodySmall) }
        importStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        Text("Backend")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Backend.entries.forEach { b ->
                RadioButton(selected = settings.backend == b, onClick = { scope.launch { graph.settings.setBackend(b) } })
                Text(b.name)
            }
        }
        OutlinedButton(onClick = { scope.launch { graph.gemma.warmUp() } }) { Text("Load model now") }

        HorizontalDivider()
        Section("Gemini Nano (AICore, ML Kit Prompt API beta)")
        Text("Status: $nanoStatus")
        OutlinedButton(onClick = {
            scope.launch { graph.nano.download().collect { nanoStatus = it } }
        }) { Text("Download / update Gemini Nano") }

        HorizontalDivider()
        Section("Tools")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("On-device tools enabled", Modifier.weight(1f))
            Switch(settings.toolsEnabled, { v -> scope.launch { graph.settings.setToolsEnabled(v) } })
        }

        HorizontalDivider()
        Section("Theme")
        Row(verticalAlignment = Alignment.CenterVertically) {
            ThemeMode.entries.forEach { m ->
                RadioButton(selected = settings.themeMode == m, onClick = { scope.launch { graph.settings.setThemeMode(m) } })
                Text(when (m) { ThemeMode.SYSTEM -> "System"; ThemeMode.OBSIDIAN -> "Obsidian"; ThemeMode.PLAZA -> "Plaza" })
            }
        }

        HorizontalDivider()
        Section("Battery")
        Text(if (batteryExempt) "Battery optimization: exempt" else "Battery optimization: on (Android may stop the assistant)")
        OutlinedButton(onClick = {
            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }) { Text("Open battery optimization settings") }
    }
}

@Composable
private fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleMedium)

@Composable
private fun SecretField(label: String, value: String, isSaved: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(if (isSaved) "saved (type to replace)" else "not set") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

private fun describe(w: WorkInfo): String {
    val done = w.progress.getLong(ModelDownloadWorker.KEY_DONE, -1)
    val total = w.progress.getLong(ModelDownloadWorker.KEY_TOTAL, -1)
    return when (w.state) {
        WorkInfo.State.RUNNING -> if (done >= 0) "Downloading ${done / 1_000_000} MB" + (if (total > 0) " / ${total / 1_000_000} MB (${done * 100 / total}%)" else "") else "Downloading..."
        WorkInfo.State.ENQUEUED -> "Waiting for network..."
        WorkInfo.State.SUCCEEDED -> "Download complete"
        WorkInfo.State.FAILED -> "Download failed: " + (w.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: "unknown")
        WorkInfo.State.CANCELLED -> "Download cancelled"
        else -> w.state.name
    }
}
