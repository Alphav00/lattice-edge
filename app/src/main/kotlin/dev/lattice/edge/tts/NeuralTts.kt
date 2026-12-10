package dev.lattice.edge.tts

import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

/**
 * The on-device neural voice engine (#125): MediaPipe Text-to-Speech (`tasks-audio` 1.3.0) running
 * a `.litertlm` voice bundle from models/tts/ in the app's own process. All the loading, fallback
 * and playback rules are in :core's [NeuralSynthesizer]; this only adapts the MediaPipe API.
 */
class MediaPipeNeuralEngine private constructor(private val tts: TextToSpeech) : NeuralEngine {
    /**
     * Streams with the model's default voice and locale. Blocking reads; NeuralSynthesizer collects it
     * on IO. Each piece carries where its last word ends in [text] (only words found at their stated
     * place count), so a failure part-way hands just the unheard rest to the system voice.
     */
    override fun synthesize(text: String): Flow<NeuralChunk> =
        tts.synthesizeStream(text).map { c ->
            val spokenTo = c.wordTimestamps.mapNotNull { w -> NeuralText.wordEnd(text, w.word, w.startChar) }.maxOrNull()
            NeuralChunk(c.samples, c.sampleRateHz, spokenTo)
        }

    override fun cancel() {
        tts.cancel()
    }

    override fun close() {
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
            // All six passed explicitly: no default voice or locale (the model's own), bucket 0.
            val options = TextToSpeechOptions(base, null, null, rate, 0, cacheDir.absolutePath)
            return MediaPipeNeuralEngine(TextToSpeech.create(options))
        }
    }
}
