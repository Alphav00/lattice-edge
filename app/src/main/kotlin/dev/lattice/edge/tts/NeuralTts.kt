package dev.lattice.edge.tts

import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.audio.texttospeech.TtsStream
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File

/**
 * The on-device neural voice engine (#125): MediaPipe Text-to-Speech (`tasks-audio` 1.3.0) running
 * a `.litertlm` voice bundle from models/tts/ in the app's own process. All the loading, fallback
 * and playback rules are in :core's [NeuralSynthesizer]; this only adapts the MediaPipe API.
 */
class MediaPipeNeuralEngine private constructor(private val tts: TextToSpeech) : NeuralEngine {
    /** Guards [stream] between a [cancel] on another thread and the stream's close. */
    private val streamLock = Any()
    private var stream: TtsStream? = null

    /**
     * Streams with the model's default voice and the [DEFAULT_LOCALE] locale. Blocking reads; NeuralSynthesizer collects it
     * on IO. Each utterance gets its own [TtsStream] (input finished up front, as synthesizeStream
     * does), closed when the flow ends, so a [cancel] only ever stops that stream and never carries
     * over into the next utterance. Each piece carries where its last word ends in [text] (only words
     * found at their stated place count), so a failure part-way hands just the unheard rest on.
     */
    override fun synthesize(text: String): Flow<NeuralChunk> = flow {
        val s = synchronized(streamLock) { tts.openStream(text, null, true).also { stream = it } }
        try {
            while (true) {
                val c: AudioChunk = s.readNext() ?: break
                val spokenTo = c.wordTimestamps
                    .mapNotNull { w -> NeuralText.wordEnd(text, w.word, w.startChar, w.endChar) }
                    .maxOrNull()
                emit(NeuralChunk(c.samples, c.sampleRateHz, spokenTo))
            }
        } finally {
            synchronized(streamLock) {
                if (stream === s) stream = null
                runCatching { s.close() }
            }
        }
    }

    /** Cancels the utterance in progress, if any; the engine itself is left as it is. */
    override fun cancel() {
        synchronized(streamLock) { runCatching { stream?.cancel() } }
    }

    override fun close() {
        synchronized(streamLock) {
            runCatching { stream?.close() }
            stream = null
        }
        tts.close()
    }

    companion object {
        /**
         * Creates the engine for [load] (blocking; loads the native library and the model). [rate] is
         * the speaking rate, fixed for the engine's lifetime. [cacheDir] holds MediaPipe's compiled
         * GPU programs, so later loads are faster. Throws when the library or model cannot load.
         */
        fun open(load: NeuralLoad, rate: Float, cacheDir: File): NeuralEngine {
            cacheDir.mkdirs()
            val delegate = when (load.delegate) {
                NeuralDelegate.GPU -> Delegate.GPU
                NeuralDelegate.CPU -> Delegate.CPU
            }
            val base = BaseOptions.builder()
                .setModelAssetPath(load.file.absolutePath)
                .setDelegate(delegate)
                .build()
            // All six passed explicitly: the model's own default voice, the default locale, the
            // speaking rate, bucket 0 and the cache dir.
            //
            // The locale is NOT left null on purpose: the newer Kokoro bundle needs a language, and
            // the speech library quits the whole app when none is set (fixed in PR 248).
            // MediaPipe infers the locale from the voice when it is omitted, but only once
            // the voice is known; naming the locale here makes the load deterministic.
            val options = TextToSpeechOptions(
                base,
                null,
                DEFAULT_LOCALE,
                rate,
                0,
                cacheDir.absolutePath,
            )
            return MediaPipeNeuralEngine(TextToSpeech.create(options))
        }

        /** The locale the neural voice speaks when the bundle does not name one: US English. */
        const val DEFAULT_LOCALE = "en-US"
    }
}
