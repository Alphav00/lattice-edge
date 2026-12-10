package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The on-device neural voice bundles (#125 D2), in the order they are tried: Kokoro (GPU build) is
 * the default on the Pixel 10, Phonon the light option. Files keep their published names.
 */
enum class NeuralTtsModel(val fileName: String, val label: String, val gpu: Boolean) {
    KOKORO_GPU("kokoro_int8_gpu_fp16.litertlm", "Kokoro", gpu = true),
    PHONON("phonon_int8.litertlm", "Phonon", gpu = false),
}

/** Which hardware runs a neural voice. */
enum class NeuralDelegate { GPU, CPU }

/** One way to load a neural voice: this [model]'s [file] on this [delegate]. */
data class NeuralLoad(val model: NeuralTtsModel, val file: File, val delegate: NeuralDelegate) {
    val label: String get() = "${model.label} on $delegate"
}

/**
 * One piece of synthesized audio: mono float samples in [-1, 1] at [sampleRateHz]. [spokenTo] is how
 * many characters of the input text are spoken once this piece has played (the end of its last word,
 * see [NeuralText.wordEnd]); null when the engine gave no word timings for it.
 */
class NeuralChunk(val samples: FloatArray, val sampleRateHz: Int, val spokenTo: Int? = null)

/** A loaded neural voice engine. One synthesis at a time; [cancel] is safe from any thread. */
interface NeuralEngine {
    /** Streams [text] as audio. Blocking work happens in the flow; collect it off the main thread. */
    fun synthesize(text: String): Flow<NeuralChunk>

    /** Stops a synthesis in progress. */
    fun cancel()

    /** Frees the engine's native memory. */
    fun close()
}

/** What the neural voice is doing, for Status and the Debug panel. */
sealed interface NeuralStatus {
    val label: String

    /**
     * True while routing may pick the neural voice: a model is present and has not failed on every
     * load step. Matches [NeuralSynthesizer.available] without reading the folder, so the UI can use it.
     */
    val canSpeak: Boolean get() = this is NotLoaded || this is Loading || this is Ready

    /** The providers that can speak with the neural voice in this state (the system voice always can). */
    val providers: Set<TtsProvider>
        get() = if (canSpeak) setOf(TtsProvider.SYSTEM, TtsProvider.NEURAL) else setOf(TtsProvider.SYSTEM)

    /** No model file in models/tts/. */
    data object Missing : NeuralStatus { override val label = "No neural voice model" }
    /** A model is there and is loaded on first use. */
    data class NotLoaded(val model: NeuralTtsModel) : NeuralStatus { override val label = "${model.label}, not loaded" }
    data class Loading(val load: NeuralLoad) : NeuralStatus { override val label = "Loading ${load.label}" }
    data class Ready(val load: NeuralLoad) : NeuralStatus { override val label = "Ready: ${load.label}" }
    /** Loading or speaking failed; routing uses the system voice until the model files change. */
    data class Failed(val reason: String) : NeuralStatus { override val label = "Failed: $reason" }
}

/**
 * Thrown when the neural voice cannot speak, so SpeechPlayer hands the chunk to the system voice.
 * [remaining] is the part of the chunk not heard yet when that is known (the engine gave word
 * timings for the audio it played); null means the whole chunk. It is never in [message].
 */
class NeuralSpeechException(
    message: String,
    cause: Throwable? = null,
    val remaining: String? = null,
) : Exception(message, cause)

/** Pure text rules for handing a half-spoken chunk on (#125). */
object NeuralText {
    /**
     * Where [word] ends in [text] when it really starts at [startChar] (case-insensitive), else null.
     * Word timings whose word is not found at its stated place, whose [endChar] (when given) falls
     * outside [text] or before [startChar], or whose end splits a surrogate pair are not trusted.
     * Nor is a match that ends inside a longer word ("run" at the start of "running"): the next
     * character must not be a mark, nor a letter or digit continuing the word. Scripts written
     * without spaces (Han, kana, Thai and the like) end a word on any character.
     */
    fun wordEnd(text: String, word: String, startChar: Int, endChar: Int? = null): Int? {
        if (word.isEmpty() || startChar < 0 || startChar > text.length) return null
        if (endChar != null && endChar !in startChar..text.length) return null
        if (!text.regionMatches(startChar, word, 0, word.length, ignoreCase = true)) return null
        val end = startChar + word.length
        if (splitsPair(text, end) || !endsWord(text, end)) return null
        return end
    }

    /** True when [end] (> 0) is a word boundary in [text]: see [wordEnd]. */
    private fun endsWord(text: String, end: Int): Boolean {
        if (end >= text.length || end == 0) return true
        val next = text.codePointAt(end)
        if (isMark(next)) return false
        if (!Character.isLetterOrDigit(next)) return true
        val prev = text.codePointBefore(end)
        if (!Character.isLetterOrDigit(prev) && !isMark(prev)) return true
        return spaceless(prev) || spaceless(next)
    }

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
        else -> false
    }

    private val SPACELESS = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR,
    )

    /** True for a script that does not separate words with spaces. */
    private fun spaceless(cp: Int): Boolean =
        runCatching { Character.UnicodeScript.of(cp) in SPACELESS }.getOrDefault(false)

    /**
     * The part of [text] not yet heard when it has been spoken up to [spokenTo] (the end of the last
     * heard word): what follows that point, with leading whitespace and closing or separating
     * punctuation dropped (, . ; : ! ? ) ] } and closing quotes, or a hyphen joined to the heard word).
     * What can start a spoken token is kept: a sign or minus before a number ("-5"), $ or #, an
     * opening quote or bracket, a decimal point. "" when nothing but whitespace or such punctuation
     * is left; null when [spokenTo] does not fall inside [text] or splits a surrogate pair, so the
     * caller speaks the whole text again rather than lose any.
     */
    fun unspokenAfter(text: String, spokenTo: Int): String? {
        if (spokenTo !in 1..text.length || splitsPair(text, spokenTo)) return null
        var i = spokenTo
        // True until whitespace is passed: punctuation here is joined to the heard word.
        var attached = true
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val size = Character.charCount(cp)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                attached = false
                i += size
                continue
            }
            val next = if (i + size < text.length) text.codePointAt(i + size) else null
            if (!droppable(cp, attached, next)) break
            i += size
        }
        return text.substring(i).trimEnd()
    }

    /** Characters that start a spoken token even as punctuation ("#1", "@name", "/path", "%"). */
    private const val STARTERS = "#%&*@/\\\u00BF\u00A1\u00A7\u00B6\u2020\u2021"

    /**
     * True when [cp], met after the heard word ([attached]: no whitespace between), can be dropped
     * from the front of the unheard rest. [next] is the character after it, if any.
     */
    private fun droppable(cp: Int, attached: Boolean, next: Int?): Boolean {
        val content = next != null && (Character.isLetterOrDigit(next) || isMark(next))
        return when (Character.getType(cp).toByte()) {
            Character.END_PUNCTUATION -> true
            // A hyphen joining the heard word, or a dash standing alone; never a minus before content.
            Character.DASH_PUNCTUATION -> attached || !content
            Character.FINAL_QUOTE_PUNCTUATION -> attached || !content
            Character.OTHER_PUNCTUATION -> when {
                cp == '"'.code || cp == '\''.code -> attached || !content
                cp <= 0xFFFF && STARTERS.indexOf(cp.toChar()) >= 0 -> false
                // A decimal point or a separator inside a number: the number goes on.
                next != null && Character.isDigit(next) -> false
                else -> true
            }
            else -> false
        }
    }

    private fun splitsPair(text: String, at: Int): Boolean =
        at in 1 until text.length && Character.isHighSurrogate(text[at - 1]) && Character.isLowSurrogate(text[at])
}

/** Pure file rules for the neural voice models (#125). */
object NeuralTtsModels {
    /** Subfolder of the app's models/ folder that holds the neural voice files. */
    const val DIR = "tts"

    /** Smaller files are truncated downloads or not models at all. */
    const val MIN_BYTES = 1_000_000L

    fun dir(modelsDir: File): File = File(modelsDir, DIR)

    /** The bundle a file name is (case-insensitive, path dropped), or null when it is not one. */
    fun bundleFor(fileName: String?): NeuralTtsModel? {
        val name = fileName?.trim()?.substringAfterLast('/') ?: return null
        return NeuralTtsModel.entries.firstOrNull { it.fileName.equals(name, ignoreCase = true) }
    }

    /** The bundles present in [ttsDir], in [NeuralTtsModel] order (D2: Kokoro first). */
    fun present(ttsDir: File): List<Pair<NeuralTtsModel, File>> =
        NeuralTtsModel.entries.mapNotNull { m ->
            File(ttsDir, m.fileName).takeIf { it.isFile && it.length() >= MIN_BYTES }?.let { m to it }
        }

    /**
     * Every way to load what is [present], in order: a GPU build on the GPU, then on the CPU (if the
     * GPU delegate fails to create), then the next model.
     */
    fun plan(present: List<Pair<NeuralTtsModel, File>>): List<NeuralLoad> = present.flatMap { (m, f) ->
        if (m.gpu) listOf(NeuralLoad(m, f, NeuralDelegate.GPU), NeuralLoad(m, f, NeuralDelegate.CPU))
        else listOf(NeuralLoad(m, f, NeuralDelegate.CPU))
    }

    /** Identifies a set of model files; a re-import or a new file gives a new value. */
    fun signature(present: List<Pair<NeuralTtsModel, File>>): String =
        present.joinToString("|") { (m, f) -> "${m.name}:${f.length()}:${f.lastModified()}" }

    /**
     * Why an imported file cannot be a neural voice model, or null when it may be one. Only the size
     * and the first byte are checked (an HTML or JSON error page is rejected); the engine checks the rest.
     */
    fun invalidReason(length: Long, first: Int): String? = when {
        length < MIN_BYTES -> "Model file is empty or truncated ($length bytes)"
        first == '<'.code || first == '{'.code -> "File is not a neural voice model (looks like HTML/JSON)"
        else -> null
    }

    /** [invalidReason] for a file on disk. */
    fun validate(file: File): String? {
        if (!file.isFile) return "Model file not found"
        val first = runCatching { FileInputStream(file).use { it.read() } }.getOrElse { return "Cannot read model file" }
        return invalidReason(file.length(), first)
    }
}

/** Float samples to 16-bit little-endian PCM. */
object Pcm16 {
    /** Clamps each sample to [-1, 1] (NaN is silence) and scales it to a signed 16-bit value. */
    fun fromFloat(samples: FloatArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i]
            val c = if (s.isNaN()) 0f else s.coerceIn(-1f, 1f)
            val v = Math.round(c * Short.MAX_VALUE).toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }
}

/**
 * The on-device neural voice (#125) as a [SpeechSynthesizer]. The engine is created on first use
 * (off the caller's thread, through [open]), trying each [NeuralTtsModels.plan] step in turn, and
 * is kept until [release] or a change of model file or speaking rate. Audio streams into [sink]
 * as 16-bit mono PCM.
 *
 * A step whose engine fails to create, or fails on its first synthesis, is ruled out and the next
 * step is tried; a failure before any audio of the chunk was heard retries the chunk on the next
 * step at once. A synthesis failure on an engine that has already spoken a whole chunk is taken as a
 * problem with that text: the engine is kept for later replies, and SpeechPlayer speaks the rest of
 * that reply with the system voice. After [MAX_TEXT_FAILURES] such failures in a row (a success
 * resets the count) the engine is taken as broken (a lost GPU context, say): it is closed and ruled
 * out like a failed first synthesis. Any failure of the audio output ([sink]) is never counted: it
 * says nothing about the engine. D3: once every step is
 * ruled out (or there is no model), [available] is false until the model files change, so routing
 * picks the system voice. Each failure throws a [NeuralSpeechException] so SpeechPlayer hands the
 * chunk (or its unheard rest) to the system voice. A [stop] or a cancel is never counted as a failure;
 * a cancel of the caller stops the engine at once, even while it is blocked in a native read.
 * [SpeechOptions.voice] names a system voice, so the neural voice uses its model's default voice.
 */
class NeuralSynthesizer(
    private val sink: PcmSink,
    /** The models/tts/ folder. */
    private val ttsDir: () -> File,
    /** Creates the engine for one load step at a speaking rate. Blocking; may throw anything. */
    private val open: (load: NeuralLoad, rate: Float) -> NeuralEngine,
    /** The saved speaking rate, used when [prepare] loads the engine. */
    private val rate: () -> Float = { 1f },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SpeechSynthesizer {
    private val lock = Mutex()
    /** Guards [NeuralEngine.cancel] from [stop] against [NeuralEngine.close] on another thread. */
    private val engineLock = Any()
    @Volatile private var engine: NeuralEngine? = null
    private var loadedSignature: String? = null
    private var loadedRate = 1f
    /** The [NeuralTtsModels.plan] index of [engine]. */
    private var loadedStep = 0
    /** True once [engine] has spoken a whole chunk: a later synthesis failure is then the text's, not the engine's. */
    private var loadedSpoke = false
    /** Synthesis failures in a row on [engine] since it last spoke a whole chunk. */
    private var textFailures = 0
    /** Plan steps ruled out for [ruledOutFor]: a load starts at this index. */
    private var ruledOut = 0
    private var ruledOutFor: String? = null
    /** The model signature that failed on every step; while it is current the voice is not available. */
    @Volatile private var failedFor: String? = null
    /** Counts [stop] calls, so a synthesis can tell that it was stopped rather than failed. */
    @Volatile private var stops = 0L

    private val _status = MutableStateFlow<NeuralStatus>(NeuralStatus.Missing)
    val status: StateFlow<NeuralStatus> = _status.asStateFlow()

    /** True while a model file is present and has not failed. Reads the folder; cheap. */
    override fun available(): Boolean {
        val present = NeuralTtsModels.present(ttsDir())
        if (present.isEmpty()) return false
        return failedFor != NeuralTtsModels.signature(present)
    }

    /** Refreshes [status] from the folder without loading anything. */
    suspend fun refresh() {
        lock.withLock { refreshLocked() }
    }

    private fun refreshLocked() {
        val present = NeuralTtsModels.present(ttsDir())
        if (engine != null) {
            // The loaded engine still matches the files: its Ready status stands.
            if (present.isNotEmpty() && loadedSignature == NeuralTtsModels.signature(present)) return
            // The files changed (re-import, removal): drop the old engine so Status shows the new set.
            closeEngine()
        }
        val now = _status.value
        _status.value = when {
            present.isEmpty() -> NeuralStatus.Missing
            failedFor != NeuralTtsModels.signature(present) -> NeuralStatus.NotLoaded(present.first().first)
            now is NeuralStatus.Failed -> now
            else -> NeuralStatus.Failed("load failed")
        }
    }

    override suspend fun prepare() {
        lock.withLock { ensureEngine(TtsPrefs.clampRate(rate())) }
    }

    override suspend fun speak(text: String, opts: SpeechOptions) {
        if (text.isBlank()) return
        val stopsAtStart = stops
        lock.withLock {
            val wantRate = TtsPrefs.clampRate(opts.rate)
            while (true) {
                val e = ensureEngine(wantRate)
                var played = false
                var spokenTo = 0
                sink.begin()
                try {
                    cancelOnCancel(e) {
                        e.synthesize(text).flowOn(io).collect { chunk ->
                            if (chunk.samples.isNotEmpty()) {
                                output {
                                    if (chunk.sampleRateHz <= 0) throw IllegalStateException("Bad sample rate ${chunk.sampleRateHz}")
                                    sink.play(PcmAudio(Pcm16.fromFloat(chunk.samples), chunk.sampleRateHz, 1), last = false)
                                }
                                played = true
                                chunk.spokenTo?.let { if (it in 1..text.length && it > spokenTo) spokenTo = it }
                            }
                        }
                    }
                    loadedSpoke = true
                    textFailures = 0
                    output { sink.finish() }
                    return
                } catch (c: CancellationException) {
                    cancelEngine(e)
                    sink.stop()
                    throw c
                } catch (t: Throwable) {
                    cancelEngine(e)
                    // A read that throws after stop() (MediaPipe's cancel) or a cancel is not a failure.
                    if (stops != stopsAtStart || !currentCoroutineContext().isActive) {
                        sink.stop()
                        currentCoroutineContext().ensureActive()
                        throw CancellationException("Neural voice stopped")
                    }
                    val outputFailed = t is OutputFailure
                    val cause = if (t is OutputFailure) t.cause ?: t else t
                    // A synthesis failure rules the engine out when it has not yet spoken a whole chunk,
                    // or when it is the MAX_TEXT_FAILURES-th in a row. An audio output failure, or a text
                    // the working engine rejects, keeps the engine; SpeechPlayer then speaks the rest of
                    // this reply with the system voice.
                    val engineBroken = !outputFailed && (!loadedSpoke || ++textFailures >= MAX_TEXT_FAILURES)
                    if (engineBroken) {
                        val sig = loadedSignature ?: NeuralTtsModels.signature(NeuralTtsModels.present(ttsDir()))
                        val step = loadedStep
                        closeEngine()
                        ruleOut(sig, step, "speech failed: ${cause.javaClass.simpleName}")
                        if (!played) {
                            // Nothing was heard: the next step (if any) speaks the whole chunk now.
                            sink.stop()
                            if (failedFor == sig) throw NeuralSpeechException("Neural voice failed", cause)
                            continue
                        }
                    }
                    // The system voice reads the unheard rest, or the whole chunk when nothing was heard
                    // or the word timings cannot place the rest.
                    val rest = if (played && spokenTo > 0) NeuralText.unspokenAfter(text, spokenTo) else null
                    if (rest == null) {
                        sink.stop()
                    } else {
                        try {
                            sink.finish()
                        } catch (c: CancellationException) {
                            sink.stop()
                            throw c
                        } catch (_: Exception) {
                            sink.stop()
                        }
                    }
                    if (rest != null && rest.isEmpty()) return
                    val what = if (outputFailed) "Audio output failed" else "Neural voice failed"
                    throw NeuralSpeechException(what, cause, remaining = rest)
                }
            }
        }
    }

    companion object {
        /** Synthesis failures in a row after which a working engine is taken as broken. */
        const val MAX_TEXT_FAILURES = 3
    }

    /** Marks a failure of the audio output, so it is never counted against the engine. */
    private class OutputFailure(cause: Throwable) : Exception(cause.message, cause)

    /** Runs [block] (a sink call); any error but a cancel is an [OutputFailure]. */
    private suspend inline fun output(block: () -> Unit) {
        try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw OutputFailure(t)
        }
    }

    /**
     * Runs [block]; a cancel of the caller cancels [e] at once. A native read cannot be interrupted, and
     * the collection would otherwise wait for it to return before the cancel reached the engine.
     */
    private suspend fun cancelOnCancel(e: NeuralEngine, block: suspend () -> Unit) = coroutineScope {
        val done = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!done.get()) cancelEngine(e)
            }
        }
        try {
            block()
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }

    override fun stop() {
        stops++
        synchronized(engineLock) { runCatching { engine?.cancel() } }
        sink.stop()
    }

    /** Frees the engine (the voice was switched off, or memory is needed). It loads again on next use. */
    suspend fun release() {
        lock.withLock {
            closeEngine()
            refreshLocked()
        }
    }

    /** The loaded engine for the current model files and [wantRate], creating it if needed. Holds [lock]. */
    private suspend fun ensureEngine(wantRate: Float): NeuralEngine {
        val present = NeuralTtsModels.present(ttsDir())
        if (present.isEmpty()) {
            closeEngine()
            _status.value = NeuralStatus.Missing
            throw NeuralSpeechException("No neural voice model")
        }
        val sig = NeuralTtsModels.signature(present)
        if (ruledOutFor != sig) {
            ruledOutFor = sig
            ruledOut = 0
        }
        if (failedFor == sig) throw NeuralSpeechException("Neural voice failed to load")
        engine?.let { if (loadedSignature == sig && loadedRate == wantRate) return it }
        closeEngine()
        val plan = NeuralTtsModels.plan(present)
        var last: Throwable? = null
        while (ruledOut < plan.size) {
            val index = ruledOut
            val step = plan[index]
            _status.value = NeuralStatus.Loading(step)
            try {
                // Not cancellable: a native create cannot be interrupted. The engine is stored inside
                // the block, so one created while the caller is cancelled is kept (and later closed),
                // never lost when withContext then throws the cancellation.
                withContext(io + NonCancellable) { last = loadStep(sig, index, step, wantRate) }
            } catch (c: CancellationException) {
                if (engine == null && _status.value is NeuralStatus.Loading) _status.value = NeuralStatus.NotLoaded(present.first().first)
                throw c
            }
            engine?.let { return it }
        }
        throw NeuralSpeechException("Neural voice failed to load", last)
    }

    /** Creates one step's engine and keeps it; on an error rules the step out and returns the error. */
    private fun loadStep(sig: String, index: Int, step: NeuralLoad, wantRate: Float): Throwable? {
        val created = try {
            open(step, wantRate)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            ruleOut(sig, index, "load failed: ${t.javaClass.simpleName}")
            return t
        }
        engine = created
        loadedSpoke = false
        textFailures = 0
        loadedSignature = sig
        loadedRate = wantRate
        loadedStep = index
        _status.value = NeuralStatus.Ready(step)
        return null
    }

    /** Rules out plan step [index] for [sig]; with every step ruled out, the model set has failed. */
    private fun ruleOut(sig: String, index: Int, reason: String) {
        if (ruledOutFor != sig) {
            ruledOutFor = sig
            ruledOut = 0
        }
        if (index + 1 > ruledOut) ruledOut = index + 1
        val plan = NeuralTtsModels.plan(NeuralTtsModels.present(ttsDir()))
        if (ruledOut >= plan.size) {
            failedFor = sig
            _status.value = NeuralStatus.Failed(reason)
        } else {
            _status.value = NeuralStatus.NotLoaded(plan[ruledOut].model)
        }
    }

    private fun cancelEngine(e: NeuralEngine) {
        synchronized(engineLock) { runCatching { e.cancel() } }
    }

    private fun closeEngine() {
        val e = engine ?: return
        synchronized(engineLock) {
            engine = null
            loadedSpoke = false
            textFailures = 0
            loadedSignature = null
            runCatching { e.close() }
        }
    }
}
