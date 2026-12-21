package com.lattice.edge.qa

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** One streamed piece of a reply. Thinking text is timed like a token but is not the answer. */
data class QaToken(val text: String, val thinking: Boolean = false)

/** What the adapter could say about its runtime once the model is loaded. */
data class AdapterInfo(
    val id: String,
    /** The backend the app is configured to run on, such as gpu, npu or cpu. */
    val delegateBackend: String,
    /** False when the runtime keeps its own sampler, so the sprint's seed and temperature are unused. */
    val samplerApplied: Boolean,
    val samplerNote: String? = null,
    /** The model file's name only, never a path. */
    val modelFile: String? = null,
    val contextTokens: Int? = null,
)

/**
 * One on-device runtime the sprint can measure. Implementations wrap a real engine of the app; the
 * runner never talks to a model directly.
 */
interface ModelAdapter {
    val id: String

    /** Reads the runtime's facts. Call it after [prepare]. */
    suspend fun describe(): AdapterInfo

    /** Loads the model. Throws [QaHarnessException] when the runtime cannot serve the sprint. */
    suspend fun prepare()

    /**
     * Streams one reply for [prompt]. Cold: nothing runs until the flow is collected, and the
     * collector's own clock is what the telemetry hook reads.
     */
    fun generate(prompt: String, systemPrompt: String?): Flow<QaToken>

    /** The runtime's own token count for [text], or null when it has no tokenizer to answer with. */
    fun countTokens(text: String): Int?

    /** Frees the model again. */
    suspend fun release()
}

/** The streaming half every [ChatEngine] of the app shares, so both adapters time the same way. */
abstract class ChatEngineAdapter(protected val engine: ChatEngine) : ModelAdapter {

    override fun generate(prompt: String, systemPrompt: String?): Flow<QaToken> = flow {
        val history = buildList {
            // A SYSTEM message replaces the app's identity line, which keeps runs comparable.
            if (!systemPrompt.isNullOrBlank()) add(ChatMsg(Role.SYSTEM, systemPrompt))
            add(ChatMsg(Role.USER, prompt))
        }
        // No tools and no conversation id: every iteration is a one-off turn on a fresh conversation.
        engine.stream(history, emptyList()).collect { event ->
            when (event) {
                is ChatEvent.Token -> emit(QaToken(event.text, thinking = false))
                is ChatEvent.Thinking -> emit(QaToken(event.text, thinking = true))
                is ChatEvent.Error -> throw QaHarnessException("$id stream failed: ${event.message}", event.cause)
                else -> Unit
            }
        }
    }

    override fun countTokens(text: String): Int? = engine.countTokens(text)
}

/**
 * Runs a block with the sprint's sampling options applied to the app's own engines, then puts the
 * user's settings back. The engines read their options from the app's settings cache, so this is the
 * only way a fixed seed reaches them; [awaitApplied] waits until the cache really holds the values.
 *
 * The user's own values are saved to a restore marker before they are overwritten, because a run that
 * dies never reaches the [finally] below. The next run reads that marker and undoes the change.
 */
class QaFixedOptions(
    private val graph: AppGraph,
    private val context: Context,
) {

    suspend fun <T> withOptions(options: GenerationOptions, block: suspend () -> T): T {
        val settings = graph.settings
        val before = settings.snapshot()
        val session = before.currentSessionId
        val previousChat = before.chatGenOptions[session]
        val wanted = options.clamped()
        // The marker goes first: a crash between here and the restore must still leave a way back.
        // A marker from an earlier run is kept as it is - it still holds the user's own values.
        val wroteMarker = QaSettingsRestore.read(context) == null
        if (wroteMarker) {
            val saved = QaSettingsRestore.write(
                context,
                QaSettingsRestoreMarker(
                    sessionId = session,
                    genDefaults = before.genDefaults.encode(),
                    chatOptions = previousChat?.encode(),
                    writtenAtEpochMs = System.currentTimeMillis(),
                ),
            )
            if (!saved) {
                // Without the marker a crash would leave the user's own settings pinned, and
                // nothing would know how to put them back. So the sprint does not start.
                throw QaHarnessException(
                    "the sprint cannot pin the sampling options: the restore marker could not be written, " +
                        "so a crash would leave the user's settings changed",
                )
            }
        }
        try {
            // Inside the try: if the second write throws after the first one landed, the finally still
            // puts the first one back.
            settings.setGenDefaults(wanted)
            // A per-chat override wins field by field, so the current chat is pinned too (session 0 included).
            settings.setChatGenOptions(session, wanted)
            awaitApplied(wanted)
            return block()
        } finally {
            // A cancelled sprint must still put the user's settings back, so the restore cannot be cancelled.
            withContext(NonCancellable) {
                restore(settings, session, before.genDefaults, previousChat, wroteMarker)
            }
        }
    }

    private suspend fun restore(
        settings: SettingsRepository,
        session: Long,
        defaults: GenerationOptions,
        chat: GenerationOptions?,
        dropMarker: Boolean,
    ) {
        val restored = try {
            settings.setGenDefaults(defaults)
            settings.setChatGenOptions(session, chat)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not put the sampling settings back; the marker is kept for the next run", e)
            false
        }
        // A failed write keeps the marker, so the next run restores the user's own values.
        if (dropMarker && restored) QaSettingsRestore.clear(context)
    }

    private suspend fun awaitApplied(wanted: GenerationOptions) {
        val deadline = SystemClock.elapsedRealtime() + APPLY_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (graph.currentGenOptions() == wanted) return
            delay(APPLY_POLL_MS)
        }
        throw QaHarnessException("the app did not pick up the sprint's sampling options within $APPLY_TIMEOUT_MS ms")
    }

    private companion object {
        const val TAG = "LatticeQa"
        const val APPLY_TIMEOUT_MS = 10_000L
        const val APPLY_POLL_MS = 25L
    }
}
