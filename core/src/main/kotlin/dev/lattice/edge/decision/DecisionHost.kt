package dev.lattice.edge.decision

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs the decide tool: reads the arguments, loads the model on first use, answers one decision at a
 * time and gives the memory back when it has been idle. The engine itself ([DecisionEngine]) is the
 * only part that touches MediaPipe, so this class is plain JVM and tested with a fake.
 *
 * Every outcome is text for the calling agent: the answer as JSON, or one sentence saying why nothing ran.
 * A failure closes the engine so the next call loads a fresh one.
 */
class DecisionHost(
    /** The installed model file, or null when none is on the phone. */
    private val modelFile: () -> File?,
    /** Opens the model (blocking); throws when it cannot load. */
    private val open: (File) -> DecisionEngine,
    private val idleMillis: Long = DEFAULT_IDLE_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private var engine: DecisionEngine? = null
    private var loadedKey: String? = null
    private var lastUsed = 0L

    suspend fun run(args: Map<String, String?>): String {
        val request = when (val parsed = DecisionArgs.parse(args)) {
            is DecisionArgs.Parsed.Ok -> parsed.request
            is DecisionArgs.Parsed.Bad -> return "Not run: ${parsed.message}"
        }
        val file = modelFile() ?: return NOT_INSTALLED
        return lock.withLock {
            withContext(Dispatchers.Default) {
                try {
                    val e = engineFor(file)
                    val answer = e.decide(request)
                    lastUsed = clock()
                    DecisionFormat.toJson(answer, DecisionArgs.warnings(request))
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    closeEngine()
                    "The decision model failed: ${t.message ?: t.javaClass.simpleName}"
                }
            }
        }
    }

    /** Closes the engine when it has not been used for the idle time; true when it did. */
    suspend fun releaseIfIdle(): Boolean = lock.withLock {
        if (engine != null && clock() - lastUsed >= idleMillis) { closeEngine(); true } else false
    }

    /** Closes the engine now (the model file changed, or memory is tight). The next call loads it again. */
    suspend fun release() = lock.withLock { closeEngine() }

    private fun engineFor(file: File): DecisionEngine {
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        engine?.let { if (loadedKey == key) return it }
        closeEngine()
        return open(file).also { engine = it; loadedKey = key }
    }

    private fun closeEngine() {
        val e = engine
        engine = null
        loadedKey = null
        if (e != null) runCatching { e.close() }
    }

    companion object {
        /** An engine unused this long is closed (the model holds a few hundred MB). */
        const val DEFAULT_IDLE_MILLIS = 120_000L

        const val NOT_INSTALLED =
            "Not run: the on-device decision model is not installed. Ask the user to add it in Settings, under Decision model."
    }
}
