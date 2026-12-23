package dev.lattice.edge.selftest

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lattice.edge.BuildConfig
import kotlinx.coroutines.launch

/**
 * Debug-only Compose screen for executing registered [DebugSelfTestCase] checks on-device
 * and copying a single structured JSON receipt to the Android clipboard.
 */
@Composable
fun DebugSelfTestScreen(
    registry: DebugSelfTestRegistry,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cases = remember(registry) { registry.cases() }
    val resultsById = remember(registry) { mutableStateMapOf<String, DebugSelfTestResult>() }
    var running by remember { mutableStateOf(false) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    val orderedResults = cases.mapNotNull { resultsById[it.id] }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Debug Self-Tester",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "${BuildConfig.APPLICATION_ID} · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_LABEL}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (running) return@Button
                        running = true
                        statusNotice = "Running ${cases.size} checks..."
                        resultsById.clear()
                        scope.launch {
                            try {
                                val finalResults = registry.runAll { partial ->
                                    resultsById[partial.id] = partial
                                }
                                statusNotice = DebugSelfTestReceiptFormatter.summaryLine(finalResults)
                            } finally {
                                running = false
                            }
                        }
                    },
                    enabled = !running && cases.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (running) "Running..." else "Run All")
                }

                OutlinedButton(
                    onClick = {
                        val receipt = DebugSelfTestReceiptFormatter.toJson(
                            results = orderedResults,
                            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            buildLabel = BuildConfig.BUILD_LABEL,
                            applicationId = BuildConfig.APPLICATION_ID,
                        )
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("lattice-edge-selftest-receipt", receipt))
                        statusNotice = "Copied receipt (${receipt.toByteArray(Charsets.UTF_8).size} B)."
                    },
                    enabled = orderedResults.isNotEmpty() && !running,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Copy Receipt")
                }
            }

            if (statusNotice != null) {
                Text(
                    text = statusNotice.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(cases, key = { it.id }) { testCase ->
                    DebugSelfTestRow(
                        testCase = testCase,
                        result = resultsById[testCase.id],
                    )
                }
            }
        }
    }
}

@Composable
private fun DebugSelfTestRow(
    testCase: DebugSelfTestCase,
    result: DebugSelfTestResult?,
) {
    val statusLabel = result?.status?.name ?: "IDLE"
    val statusColor = when (result?.status) {
        DebugSelfTestStatus.PASS -> MaterialTheme.colorScheme.secondary
        DebugSelfTestStatus.FAIL -> MaterialTheme.colorScheme.error
        DebugSelfTestStatus.SKIP -> MaterialTheme.colorScheme.tertiary
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = testCase.id,
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (result != null) "$statusLabel · ${result.elapsedMs}ms" else statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = statusColor,
                )
            }
            Text(
                text = "${testCase.title}  [${testCase.prRef} · ${testCase.area}]",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (result != null) {
                Text(
                    text = result.evidence,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                result.snapshot?.let { snap ->
                    Text(
                        text = "snapshot: ${snap.label} (${snap.byteCount} B, ${snap.mimeType})",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}
