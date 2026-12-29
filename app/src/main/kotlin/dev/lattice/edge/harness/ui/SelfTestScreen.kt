package dev.lattice.edge.harness.ui

import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.util.Locale
import dev.lattice.edge.harness.BenchmarkStage
import dev.lattice.edge.harness.BenchmarkUiState
import dev.lattice.edge.harness.RunnerSelfChecks
import dev.lattice.edge.harness.SelfCheckResult
import dev.lattice.edge.notify.SecretaryLoop
import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.ui.theme.rememberThermalPolicy
import java.io.File
import dev.lattice.edge.ui.theme.InstrumentShapes
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing

/**
 * Self-test certification screen with 1-tap full battery trigger, live progress gauge,
 * completion chime/vibration, and Android Share Sheet JSON export.
 *
 * Uses [InstrumentSpacing], [InstrumentSize], and [InstrumentShapes] strictly (zero raw `.dp`).
 */
@Composable
fun SelfTestScreen(
    state: BenchmarkUiState,
    onRunFullBattery: () -> Unit,
    onCancelBattery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    LaunchedEffect(state.completedAtMs) {
        if (state.completedAtMs > 0L && state.stage == BenchmarkStage.COMPLETE) {
            playCompletionFeedback(context)
        }
    }

    val stageList = listOf(
        BenchmarkStage.STAGE_1_THERMAL_BASELINE,
        BenchmarkStage.STAGE_2_FRAME_METRICS,
        BenchmarkStage.STAGE_3_LITERT_SOAK,
        BenchmarkStage.STAGE_4_RECEIPT_SIGN,
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(InstrumentSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
            Text(
                text = "Autonomous Benchmark Harness",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Offline 4-stage battery · zero ADB · Keystore ECDSA signed",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = InstrumentShapes.medium,
            tonalElevation = InstrumentSize.stroke,
            border = BorderStroke(InstrumentSize.hairline, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.stage.label,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "${(state.progress * 100f).toInt()}%",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                    )
                }
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(InstrumentSpacing.sm),
                )
                Text(
                    text = state.statusLine,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
        ) {
            Button(
                onClick = onRunFullBattery,
                enabled = !state.running,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = InstrumentSpacing.minTouchTarget),
                shape = InstrumentShapes.small,
            ) {
                Text(text = "Run Full Certification Battery")
            }
            if (state.running) {
                OutlinedButton(
                    onClick = onCancelBattery,
                    modifier = Modifier.heightIn(min = InstrumentSpacing.minTouchTarget),
                    shape = InstrumentShapes.small,
                ) {
                    Text(text = "Stop")
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = InstrumentShapes.small,
            border = BorderStroke(InstrumentSize.hairline, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
            ) {
                Text(
                    text = "Telemetry Snapshot",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
                Text(
                    text = "Thermal: current=${state.thermalSummary.current.name} peak=${state.thermalSummary.peak.name} transitions=${state.thermalSummary.transitionCount}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
                Text(
                    text = "Frames: n=${state.frameMetrics.sampleCount} p99=${state.frameMetrics.p99Us}us jitter=${"%.1f".format(Locale.US, state.frameMetrics.vsyncJitterUs)}us dropped=${state.frameMetrics.droppedFrames}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
                Text(
                    text = "Mode: ${state.activeMode}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
            stageList.forEach { stage ->
                val done = state.stage == BenchmarkStage.COMPLETE || state.stage.index > stage.index
                val active = state.running && state.stage == stage
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = InstrumentShapes.small,
                    border = BorderStroke(InstrumentSize.hairline, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${stage.index}. ${stage.label}",
                            fontSize = 13.sp,
                        )
                        Text(
                            text = when {
                                done -> "DONE"
                                active -> "RUN"
                                else -> "WAIT"
                            },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        state.signedReceipt?.let { receipt ->
            Spacer(modifier = Modifier.height(InstrumentSpacing.xs))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = InstrumentShapes.small,
                border = BorderStroke(InstrumentSize.hairline, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(InstrumentSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                ) {
                    Text(
                        text = "Signed Receipt (HOLD · S4_AUDITOR)",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "sha256=${receipt.payloadSha256} hw=${receipt.hardwareBacked}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    )
                    OutlinedButton(
                        onClick = { shareReceiptJson(context, receipt.envelopeJson) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = InstrumentSpacing.minTouchTarget),
                        shape = InstrumentShapes.small,
                    ) {
                        Text(text = "Export Signed Receipt (Share Sheet)")
                    }
                }
            }
        }

        val thermalPolicy: ThermalPolicy = rememberThermalPolicy()
        var quickChecks by remember { mutableStateOf<List<SelfCheckResult>>(emptyList()) }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = InstrumentShapes.medium,
            tonalElevation = InstrumentSize.stroke,
            border = BorderStroke(InstrumentSize.hairline, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(InstrumentSpacing.md),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
            ) {
                Text(
                    text = "Quick Regression Checks (No ADB)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Embedder, Secretary, G2/ZP-06, and Idle Thermal · synthetic checks plainly labeled",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        quickChecks = RunnerSelfChecks.runAll(
                            modelsDir = File(context.filesDir, "models"),
                            secretaryModeLabel = SecretaryLoop.mode.name,
                            hasLiveModel = false,
                            thermalPolicy = thermalPolicy,
                            powerSaveMode = pm?.isPowerSaveMode == true,
                            wakeLockHeld = false,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = InstrumentSpacing.minTouchTarget),
                    shape = InstrumentShapes.small,
                ) {
                    Text(text = "Run Quick Self-Checks")
                }
                quickChecks.forEach { item ->
                    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs)) {
                        Text(
                            text = "${item.title}: ${item.status.name} [${item.modeLabel}]",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = item.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}


/**
 * Primary dock-tab regression test suite (replaces Horus debug tab; reachable without ADB).
 * Every check is individually runnable with its own result state. Uses strictly Instrument* tokens.
 */
@Composable
fun SelfTestSuiteScreen() {
    val context = LocalContext.current
    val thermalPolicy: ThermalPolicy = rememberThermalPolicy()
    var results by remember { mutableStateOf<Map<String, SelfCheckResult>>(emptyMap()) }
    val scroll = rememberScrollState()

    fun runOne(res: SelfCheckResult) {
        results = results + (res.id to res)
    }

    fun pmPowerSave(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isPowerSaveMode == true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(scroll)
            .padding(InstrumentSpacing.md),
        verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
    ) {
        Text(
            text = "Regression Test Suite (No ADB)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "Run each check independently. Synthetic and fallback checks are plainly labeled and never count as live Pixel proof.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val entries = listOf(
            Triple("embedder_presence", "1. Embedder presence (BM25 fallback)", {
                RunnerSelfChecks.checkEmbedderPresence(File(context.filesDir, "models"))
            }),
            Triple("secretary_pipeline", "2. Secretary pipeline (synthetic seam)", {
                RunnerSelfChecks.checkSecretaryPipeline(
                    secretaryModeLabel = SecretaryLoop.mode.name,
                    hasLiveModel = false,
                    liveNotificationProofVerified = false,
                )
            }),
            Triple("placeholder_strip", "3. Placeholder strip (G2 / ZP-06)", {
                RunnerSelfChecks.checkPlaceholderStrip()
            }),
            Triple("idle_thermal", "4. Idle thermal & Battery Saver gate", {
                RunnerSelfChecks.checkIdleThermal(
                    thermalPolicy = thermalPolicy,
                    powerSaveMode = pmPowerSave(),
                    wakeLockHeld = false,
                )
            }),
        )

        entries.forEach { (id, label, runner) ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = InstrumentShapes.medium,
                tonalElevation = InstrumentSize.stroke,
                border = BorderStroke(InstrumentSize.hairline, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(InstrumentSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
                ) {
                    OutlinedButton(
                        onClick = { runOne(runner()) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = InstrumentSpacing.minTouchTarget),
                        shape = InstrumentShapes.small,
                    ) {
                        Text(text = "Run: $label")
                    }
                    val item = results[id]
                    if (item != null) {
                        Text(
                            text = "${item.status.name} [${item.modeLabel}]",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = item.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = "NOT RUN",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun playCompletionFeedback(context: Context) {
    runCatching {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        RingtoneManager.getRingtone(context, uri)?.play()
    }
    runCatching {
        val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        vibratorManager.defaultVibrator.vibrate(
            VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE)
        )
    }
}

private fun shareReceiptJson(context: Context, envelopeJson: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_SUBJECT, "Lattice Edge Benchmark Receipt (v2.2)")
        putExtra(Intent.EXTRA_TEXT, envelopeJson)
    }
    val chooser = Intent.createChooser(sendIntent, "Export Benchmark Receipt")
    context.startActivity(chooser)
}
