package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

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

/** One piece of synthesized audio: mono float samples in [-1, 1] at [sampleRateHz]. */
class NeuralChunk(val samples: FloatArray, val sampleRateHz: Int)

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

    /** No model file in models/tts/. */
    data object Missing : NeuralStatus { override val label = "No neural voice model" }
    /** A model is there and is loaded on first use. */
    data class NotLoaded(val model: NeuralTtsModel) : NeuralStatus { override val label = "${model.label}, not loaded" }
    data class Loading(val load: NeuralLoad) : NeuralStatus { override val label = "Loading ${load.label}" }
    data class Ready(val load: NeuralLoad) : NeuralStatus { override val label = "Ready: ${load.label}" }
    /** Loading or speaking failed; routing uses the system voice until the model files change. */
    data class Failed(val reason: String) : NeuralStatus { override val label = "Failed: $reason" }
}

/** Thrown when the neural voice cannot speak, so SpeechPlayer hands the chunk to the system voice. */
class NeuralSpeechException(message: String, cause: Throwable? = null) : Exception(message, cause)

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
 * D3: any failure (no model, a native load error, a failed create or synthesis) throws a
 * [NeuralSpeechException], so SpeechPlayer hands the chunk to the system voice, and makes [available]
 * false until the model files change, so routing picks the system voice from then on.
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
    @Volatile private var engine: NeuralEngine? = null
    private var loadedSignature: String? = null
    private var loadedRate = 1f
    /** The model signature that failed; while it is current the voice is not available. */
    @Volatile private var failedFor: String? = null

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
        if (engine != null) return
        val present = NeuralTtsModels.present(ttsDir())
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
        lock.withLock {
            val e = ensureEngine(TtsPrefs.clampRate(opts.rate))
            sink.begin()
            try {
                e.synthesize(text).flowOn(io).collect { chunk ->
                    if (chunk.samples.isNotEmpty()) {
                        if (chunk.sampleRateHz <= 0) throw IllegalStateException("Bad sample rate ${chunk.sampleRateHz}")
                        sink.play(PcmAudio(Pcm16.fromFloat(chunk.samples), chunk.sampleRateHz, 1), last = false)
                    }
                }
                sink.finish()
            } catch (c: CancellationException) {
                runCatching { e.cancel() }
                sink.stop()
                throw c
            } catch (t: Throwable) {
                runCatching { e.cancel() }
                sink.stop()
                val sig = loadedOrCurrentSignature()
                closeEngine()
                fail(sig, "speech failed: ${t.javaClass.simpleName}")
                throw NeuralSpeechException("Neural voice failed", t)
            }
        }
    }

    override fun stop() {
        runCatching { engine?.cancel() }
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
        if (failedFor == sig) throw NeuralSpeechException("Neural voice failed to load")
        engine?.let { if (loadedSignature == sig && loadedRate == wantRate) return it }
        closeEngine()
        var last: Throwable? = null
        for (step in NeuralTtsModels.plan(present)) {
            _status.value = NeuralStatus.Loading(step)
            val created = try {
                // Not cancellable: a native create cannot be interrupted, and an engine created
                // after a cancel must still be kept (and later closed), never leaked.
                withContext(io + NonCancellable) { open(step, wantRate) }
            } catch (t: Throwable) {
                last = t
                continue
            }
            engine = created
            loadedSignature = sig
            loadedRate = wantRate
            _status.value = NeuralStatus.Ready(step)
            return created
        }
        fail(sig, "load failed: ${last?.javaClass?.simpleName ?: "no load step"}")
        throw NeuralSpeechException("Neural voice failed to load", last)
    }

    private fun loadedOrCurrentSignature(): String =
        loadedSignature ?: NeuralTtsModels.signature(NeuralTtsModels.present(ttsDir()))

    private fun fail(signature: String, reason: String) {
        failedFor = signature
        _status.value = NeuralStatus.Failed(reason)
    }

    private fun closeEngine() {
        val e = engine ?: return
        engine = null
        loadedSignature = null
        runCatching { e.close() }
    }
}
