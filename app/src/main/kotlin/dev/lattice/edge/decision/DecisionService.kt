package dev.lattice.edge.decision

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** What Settings shows about the decision model. */
data class DecisionUi(
    /** Size in MB of the installed model file; null when none is installed. */
    val installedMb: Long? = null,
    /** The last Try it result, or why it did not run; null before one. */
    val note: String? = null,
    val testing: Boolean = false,
)

/**
 * The app's one owner of the on-device decision model (the decide tool). The tool runner and the Settings
 * Try it button both go through [run], so the phone test exercises the same path an agent uses.
 */
class DecisionService(
    context: Context,
    private val modelsDir: File,
    private val scope: CoroutineScope,
) {
    private val app = context.applicationContext
    private val host = DecisionHost(
        modelFile = { DecisionModels.installed(modelsDir) },
        open = { file -> MediaPipeDecisionEngine.open(app, file) },
    )
    private var idleJob: Job? = null

    private val _state = MutableStateFlow(DecisionUi(installedMb = installedMb()))
    val state: StateFlow<DecisionUi> = _state.asStateFlow()

    /** Runs one decide call; the text is the answer JSON or one sentence saying why nothing ran. */
    suspend fun run(args: Map<String, String?>): String {
        try {
            return host.run(args)
        } finally {
            // Also after a cancelled or failed call, which can leave the engine loaded.
            idleJob?.cancel()
            idleJob = scope.launch { host.releaseWhenIdle() }
        }
    }

    /** Runs a fixed sample decision through [run] and shows the answer in Settings. */
    fun tryIt() {
        scope.launch {
            _state.value = _state.value.copy(testing = true, note = null)
            val out = run(SAMPLE)
            _state.value = _state.value.copy(testing = false, note = out)
        }
    }

    /** The model file was added, replaced or deleted: drop the loaded engine and re-read the file. */
    fun modelChanged() {
        scope.launch {
            host.release()
            refresh()
        }
    }

    fun refresh() {
        _state.value = _state.value.copy(installedMb = installedMb())
    }

    /** Deletes the installed model from this phone. */
    fun delete() {
        scope.launch {
            host.release()
            runCatching { File(DecisionModels.dir(modelsDir), DecisionModels.FILE_NAME).delete() }
            _state.value = DecisionUi(installedMb = installedMb())
        }
    }

    private fun installedMb(): Long? = DecisionModels.installed(modelsDir)?.let { it.length() / 1_000_000 }

    private companion object {
        val SAMPLE: Map<String, String?> = mapOf(
            "situation" to "I have 20 minutes before a meeting, I skipped lunch and I feel tired and hungry.",
            "options" to "eat: grab a quick snack or a sandwich now, food, lunch, hunger\n" +
                "work: keep working on the report, finish tasks, stay at the desk, no break\n" +
                "rest: close my eyes or take a short nap, sleep, relax, recharge",
        )
    }
}
