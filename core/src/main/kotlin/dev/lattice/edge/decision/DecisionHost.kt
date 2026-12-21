package dev.lattice.edge.decision

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    /** Milliseconds on a monotonic clock; only differences are used, so a wall-clock change cannot matter. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    /** Told the raw cause when a photo could not be judged; the screen shows only [PHOTO_UNSUPPORTED]. */
    private val onPhotoError: (Throwable) -> Unit = {},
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
                    DecisionFormat.toJson(answer, DecisionArgs.warnings(request))
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    closeEngine()
                    "The decision model failed: ${t.message ?: t.javaClass.simpleName}"
                } finally {
                    // Counts a cancelled call too: whatever is still loaded was last used now.
                    if (engine != null) lastUsed = clock()
                }
            }
        }
    }

    /** What one Decide screen run ends with: the answer and how long the model took, or why nothing ran. */
    sealed interface ScreenRun {
        data class Done(val answer: DecisionAnswer, val millis: Long) : ScreenRun
        data class Failed(val message: String) : ScreenRun
    }

    /**
     * Runs one request from the Decide screen through the same engine, lock and idle release as [run]. With
     * [photo] (JPEG bytes) the photo is judged with the situation as text beside it.
     */
    suspend fun decide(request: DecisionRequest, photo: ByteArray? = null): ScreenRun {
        val file = modelFile() ?: return ScreenRun.Failed(SCREEN_NOT_INSTALLED)
        return lock.withLock {
            withContext(Dispatchers.Default) {
                try {
                    val e = try {
                        engineFor(file)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        closeEngine()
                        return@withContext ScreenRun.Failed("The decision model failed to load: ${t.message ?: t.javaClass.simpleName}")
                    }
                    val start = clock()
                    if (photo != null) {
                        // Any failure of the image call (a text-only model, an unreadable answer) leaves the
                        // engine loaded: text decisions still work. The raw cause goes to the log only.
                        try {
                            ScreenRun.Done(e.decidePhoto(photo, request), (clock() - start).coerceAtLeast(0L))
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            onPhotoError(t)
                            ScreenRun.Failed(PHOTO_UNSUPPORTED)
                        }
                    } else {
                        try {
                            ScreenRun.Done(e.decide(request), (clock() - start).coerceAtLeast(0L))
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            closeEngine()
                            ScreenRun.Failed("The decision model failed: ${t.message ?: t.javaClass.simpleName}")
                        }
                    }
                } finally {
                    if (engine != null) lastUsed = clock()
                }
            }
        }
    }

    /** Closes the engine when it has not been used for the idle time; true when it did. */
    suspend fun releaseIfIdle(): Boolean = lock.withLock {
        if (engine != null && idleLeft() <= 0) { closeEngine(); true } else false
    }

    /**
     * Waits until the loaded engine has been idle for the idle time, closes it and returns; returns at
     * once when nothing is loaded. Call it after every run, including a cancelled or failed one, and
     * cancel the previous wait first. Use of the engine in the meantime moves the deadline, so it
     * loops instead of trusting one timer.
     */
    suspend fun releaseWhenIdle() {
        while (true) {
            val wait = lock.withLock {
                if (engine == null) return
                val left = idleLeft()
                if (left <= 0) { closeEngine(); return }
                left
            }
            delay(wait)
        }
    }

    /** Milliseconds until the engine counts as idle. A clock that went backwards restarts the idle time. */
    private fun idleLeft(): Long {
        val now = clock()
        if (now < lastUsed) lastUsed = now
        return idleMillis - (now - lastUsed)
    }

    private val idleArm = Any()
    private var idleJob: Job? = null

    /**
     * Starts the one idle wait ([releaseWhenIdle]) in [scope], cancelling the previous one, so at most one
     * waiter runs (#266 item 7: the waiter lived in the app as an unsynchronised var).
     */
    fun armIdleRelease(scope: CoroutineScope) {
        synchronized(idleArm) {
            idleJob?.cancel()
            idleJob = scope.launch { releaseWhenIdle() }
        }
    }

    /**
     * [run], then the idle wait is armed whatever happened: a failed or cancelled call can leave the
     * engine loaded, and only the wait gives that memory back (#266 item 5).
     */
    suspend fun runThenArm(args: Map<String, String?>, scope: CoroutineScope): String {
        try {
            return run(args)
        } finally {
            armIdleRelease(scope)
        }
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

        const val SCREEN_NOT_INSTALLED =
            "The decision model is not on this phone yet. Get it in Settings, under Decision model."

        const val PHOTO_UNSUPPORTED =
            "This decision model could not judge the photo. It may not read photos; text decisions still work."

        const val NOT_INSTALLED =
            "Not run: the on-device decision model is not installed. Ask the user to add it in Settings, under Decision model."
    }
}
