package dev.lattice.edge.defense

import android.content.Context
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionDisabledException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import dev.lattice.edge.graph
import dev.lattice.edge.ime.ImeController
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.NeverAiEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The result of one strike-back call. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class StrikeResult(
    /** True when the app applied the action. */
    val applied: Boolean,
    /** One short sentence that says what the app did. */
    val outcome: String,
)

/**
 * The system-agent surface of the reverse red team (docs/REVERSE_RED_TEAM.md).
 *
 * Each call is one local denial from [DefenseCenter]. The calls are off until the user turns on
 * "Strike-back functions for system agents" in Settings > Consent; until then every call throws
 * [AppFunctionDisabledException]. Nothing here reads field text, a secret or a message.
 *
 * Android binds this service only on Android 16 or later, and only with
 * `android.permission.BIND_APP_FUNCTION_SERVICE`.
 */
@RequiresApi(36)
@AppFunctionServiceEntryPoint(
    serviceName = "DefenseAppFunctionService",
    appFunctionXmlFileName = "defense_app_function_service",
)
abstract class DefenseAppFunctions : AppFunctionService() {

    private val appContext: Context get() = applicationContext
    private val graph get() = appContext.graph
    private val dao by lazy { ImeDatabase.get(appContext).dao() }
    private val cloudPrefs by lazy {
        appContext.getSharedPreferences(ImeController.CLOUD_PREFS, Context.MODE_PRIVATE)
    }

    /** The one gate: off until the user turns it on. Every call checks it before any action. */
    private suspend fun requireOptIn() {
        if (!graph.settings.snapshot().appFunctionsEnabled) {
            throw AppFunctionDisabledException(
                "Strike-back functions are off. Turn them on in Lattice Edge, Settings, Consent.",
            )
        }
    }

    private fun center() = DefenseCenter(
        // The keyboard watches the table, so an open one refuses the new block from the next field.
        blockHost = { pkg -> dao.addNeverAi(NeverAiEntity(pkg)) },
        closeCloud = {
            // The live keyboard also updates its own chips and stops an open cloud run.
            if (!DefenseBridge.closeCloud()) {
                cloudPrefs.edit().putBoolean(ImeController.CLOUD_EVERYWHERE, false).apply()
            }
        },
        stopRun = { DefenseBridge.stopRun() },
        log = { code -> graph.debugLog.add("defense", detail = "appfn:" + code) },
    )

    /**
     * Blocks one app from every AI run.
     *
     * The app is added to the never-AI list, so the keyboard refuses its fields and its screen
     * text from the next field on.
     *
     * @param hostPackage The package name of the app to block, for example "com.example.app".
     * @return Whether the app is blocked, and one short sentence for the agent.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun blockAppFromAi(hostPackage: String): StrikeResult {
        requireOptIn()
        val pkg = AgentRequest.packageName(hostPackage)
            ?: throw AppFunctionInvalidArgumentException("A package name looks like com.example.app.")
        return withContext(Dispatchers.IO) {
            // The CLOUD_LEAK plan is the one that blocks a host.
            val applied = Strike.BlockHost(pkg) in center().strike(
                Threat.CLOUD_LEAK, host = pkg, running = false, cloudOpen = false,
            )
            StrikeResult(
                applied = applied,
                outcome = if (applied) "$pkg is blocked from AI." else "Could not block $pkg.",
            )
        }
    }

    /**
     * Turns off "Allow cloud everywhere".
     *
     * After this call, a keyboard run reaches Open WebUI only when an app has its own rule, and
     * Private mode still wins over every rule. A cloud run that is open is stopped.
     *
     * @return Whether cloud access is off, and one short sentence for the agent.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun closeCloudAccess(): StrikeResult {
        requireOptIn()
        return withContext(Dispatchers.Main.immediate) {
            val applied = Strike.CloseCloud in center().strike(Threat.CLOUD_LEAK, running = false, cloudOpen = true)
            StrikeResult(
                applied = applied,
                outcome = "Cloud access is off. Each app needs its own rule now.",
            )
        }
    }

    /**
     * Stops the AI run that the keyboard shows now.
     *
     * @return Whether a run was stopped. When the keyboard is closed there is nothing to stop.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun stopCurrentRun(): StrikeResult {
        requireOptIn()
        return withContext(Dispatchers.Main.immediate) {
            val running = DefenseBridge.isRunning()
            val applied = Strike.StopRun in center().strike(Threat.TOOL_ABUSE, running = running, cloudOpen = false)
            StrikeResult(
                applied = applied,
                outcome = if (running) "Stopped the current run." else "The keyboard has no run to stop.",
            )
        }
    }
}
