package com.lattice.edge.qa

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import dev.lattice.edge.LatticeApp
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What `adb shell am instrument -e ...` can pass:
 *
 * ```
 * adb shell am instrument -w \
 *   -e qa_config /sdcard/Android/data/dev.lattice.edge/files/qa_sprint_config.json \
 *   -e qa_adapter litert \
 *   -e qa_webhook https://example.invalid/qa \
 *   -e qa_webhook_token_file /sdcard/Android/data/dev.lattice.edge/files/qa_webhook_token.txt \
 *   -e qa_sprint_id nightly-2026-12-16 \
 *   -e qa_golden_echo true \
 *   -e class com.lattice.edge.qa.LatticeSprintTest \
 *   com.lattice.edge.qa/com.lattice.edge.qa.LatticeTestRunner
 * ```
 *
 * Every argument is optional: without them the sprint runs the config shipped in the test APK. The
 * token is never written into an artifact.
 *
 * Two paths matter here. The instrumentation runs inside the app's process, so it reads files as the
 * app does: the app's own external files folder is reachable, while `/data/local/tmp` can be closed
 * to the app by SELinux. The token belongs in a file for the same reason it does not belong on a
 * command line: `-e qa_webhook_token` is visible in the host's shell history and, briefly, in the
 * device's process list. `qa_webhook_token_file` reads it from a file the app can read instead.
 */
data class QaRunnerOptions(
    val configSource: String = DEFAULT_CONFIG_ASSET,
    val adapter: String? = null,
    val webhookUrl: String? = null,
    val webhookToken: String? = null,
    /** A file on the device that holds the webhook token; preferred over [webhookToken]. */
    val webhookTokenFile: String? = null,
    val sprintId: String? = null,
    val goldenEcho: Boolean = false,
) {
    companion object {
        const val ARG_CONFIG = "qa_config"
        const val ARG_ADAPTER = "qa_adapter"
        const val ARG_WEBHOOK = "qa_webhook"
        const val ARG_WEBHOOK_TOKEN = "qa_webhook_token"
        const val ARG_WEBHOOK_TOKEN_FILE = "qa_webhook_token_file"
        const val ARG_SPRINT_ID = "qa_sprint_id"
        const val ARG_GOLDEN_ECHO = "qa_golden_echo"
        const val DEFAULT_CONFIG_ASSET = "qa_sprint_config.json"

        fun from(bundle: Bundle?): QaRunnerOptions = QaRunnerOptions(
            configSource = bundle?.getString(ARG_CONFIG)?.takeIf { it.isNotBlank() } ?: DEFAULT_CONFIG_ASSET,
            adapter = bundle?.getString(ARG_ADAPTER)?.takeIf { it.isNotBlank() },
            webhookUrl = bundle?.getString(ARG_WEBHOOK)?.takeIf { it.isNotBlank() },
            webhookToken = bundle?.getString(ARG_WEBHOOK_TOKEN)?.takeIf { it.isNotBlank() },
            webhookTokenFile = bundle?.getString(ARG_WEBHOOK_TOKEN_FILE)?.takeIf { it.isNotBlank() },
            sprintId = bundle?.getString(ARG_SPRINT_ID)?.takeIf { it.isNotBlank() },
            goldenEcho = bundle?.getString(ARG_GOLDEN_ECHO)?.toBoolean() == true,
        )
    }
}

/** What the runner hands to the sprint: the parsed config and the hooks that started early. */
class QaSession(
    val options: QaRunnerOptions,
    val config: QaSprintConfig,
    val stability: SystemStabilityHook,
)

/**
 * The instrumentation entry point. It parses the config and installs the crash hook before any test
 * runs, so a crash during set-up is still counted; [LatticeSprintTest] then runs the sprint.
 */
class LatticeTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val targetContext = instrumentation.targetContext
        val options = QaRunnerOptions.from(arguments)
        val config = QaConfigLoader.load(testContext, options.configSource)
        val stability = SystemStabilityHook(
            context = targetContext,
            sampling = config.sampling,
            appPackage = targetContext.packageName,
            onFatalCrash = { type -> writeCrashMarker(targetContext, type) },
        )
        stability.installCrashHandler()
        // A crash of an earlier run left a marker behind, because that run never wrote a report.
        val pending = stability.collectPendingCrashMarkers(targetContext)
        if (pending > 0) Log.w(TAG, "qa harness found $pending unreported crash marker(s) of an earlier run")
        session = QaSession(options, config, stability)
        Log.i(TAG, "qa harness ready: adapter=${options.adapter ?: config.deviceProfile.adapter}")
    }

    companion object {
        private const val TAG = "LatticeQa"

        @Volatile
        var session: QaSession? = null
            private set

        /** Evidence a crash leaves behind, written before the process is allowed to die. */
        internal fun writeCrashMarker(context: Context, exceptionType: String) {
            try {
                val dir = QaArtifacts.directory(context)
                val now = System.currentTimeMillis()
                QaArtifacts.writeAtomically(
                    File(dir, "${SystemStabilityHook.CRASH_MARKER_PREFIX}$now${SystemStabilityHook.CRASH_MARKER_SUFFIX}"),
                    QaJson.encode(CrashMarker(atEpochMs = now, exceptionType = exceptionType)),
                )
            } catch (_: Throwable) {
                // The process is already dying; a marker that cannot be written must not mask the crash.
            }
        }
    }
}

/**
 * The headless path: arguments in, one sprint out. Any host that can reach the app's process can
 * call this; the JUnit entry below does.
 */
object LatticeQaCli {
    private const val TAG = "LatticeQa"

    suspend fun run(session: QaSession): QaSprintOutcome {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val targetContext = instrumentation.targetContext
        val graph = (targetContext.applicationContext as LatticeApp).graph
        val config = if (session.options.goldenEcho) {
            session.config.copy(goldenSet = session.config.goldenSet.copy(echoOutputsToLogcat = true))
        } else {
            session.config
        }
        val adapter: ModelAdapter = when (val name = session.options.adapter ?: config.deviceProfile.adapter) {
            QaAdapter.LITERT -> LiteRTAdapter(graph)
            QaAdapter.LLAMACPP -> LlamaCppAdapter(graph)
            else -> throw QaConfigException("unknown adapter '$name'")
        }
        // A run that died leaves the sprint's sampling settings pinned; the marker is what undoes them.
        val settingsRecovered = QaSettingsRestore.restore(targetContext, graph.settings)
        if (settingsRecovered) Log.i(TAG, "restored the sampling settings of an earlier QA run")
        val webhookUrl = session.options.webhookUrl ?: config.dispatch.webhookUrl
        webhookUrl?.let { url ->
            QaWebhook.problem(url)?.let { problem -> throw QaConfigException("the webhook URL $problem") }
        }
        val dispatcher = QaReportDispatcher(
            context = targetContext,
            webhookUrl = webhookUrl,
            authToken = session.options.webhookToken ?: readTokenFile(targetContext, session.options.webhookTokenFile),
            timeoutMs = config.dispatch.timeoutMs,
        )
        return QaSprint(
            context = targetContext,
            testContext = testContext,
            config = config,
            sprintId = session.options.sprintId ?: config.sprintId ?: "sprint-${System.currentTimeMillis()}",
            adapter = adapter,
            stability = session.stability,
            fixedOptions = QaFixedOptions(graph, targetContext),
            dispatcher = dispatcher,
            settingsRecovered = settingsRecovered,
        ).run()
    }

    /** The webhook token from a file on the device, so it never has to travel on a command line. */
    private fun readTokenFile(context: Context, path: String?): String? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.isFile) throw QaConfigException("the webhook token file is not there: $path")
        return file.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }
}

/** The AndroidJUnitRunner path: one sprint per instrumentation run, failing the test on any breach. */
@RunWith(AndroidJUnit4::class)
class LatticeSprintTest {
    @Test
    fun qaSprint() = runBlocking {
        val session = LatticeTestRunner.session
            ?: throw AssertionError("LatticeTestRunner did not start the harness; run this with com.lattice.edge.qa.LatticeTestRunner")
        val outcome = LatticeQaCli.run(session)
        val report = outcome.report
        Log.i(
            "LatticeQa",
            "verdict=${report.verdict} evidence=${outcome.receipt.artifactPath} webhook=${outcome.receipt.webhookStatus}",
        )
        if (report.verdict != "PASS") {
            val failures = report.gates.filter { it.critical && (it.breached || !it.evaluable) }
            throw AssertionError(
                buildString {
                    append("QA sprint ${report.sprintId} failed")
                    report.abortReason?.let { append(": ").append(it) }
                    if (failures.isNotEmpty()) {
                        append("; ")
                        append(
                            failures.joinToString("; ") { gate ->
                                "${gate.metric} ${gate.op.symbol} ${gate.limit} (observed ${gate.observed?.toString() ?: "not evaluable"})"
                            },
                        )
                    }
                    append("; evidence ${outcome.receipt.artifactPath}")
                },
            )
        }
    }
}
