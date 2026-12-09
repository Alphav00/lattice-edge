package dev.lattice.edge.spike

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Issue #125 spike, debug builds only. Loads a TTS model, synthesizes one fixed sentence and logs
 * the numbers the three gates need under the tag LatticeTtsSpike.
 *
 * Trigger: adb shell am broadcast -n dev.lattice.edge/dev.lattice.edge.spike.TtsSpikeReceiver
 *   -a dev.lattice.edge.debug.TTS_SPIKE --es model kokoro_int8_gpu_fp16.litertlm --es delegate gpu
 * Optional extras: --es voice af_heart, --es text "some words", --ei runs 2.
 * Models live in filesDir/models/tts/ (copy with run-as). Nothing here is reachable from release.
 */
class TtsSpikeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val model = intent.getStringExtra("model") ?: "kokoro_int8_gpu_fp16.litertlm"
        val delegate = intent.getStringExtra("delegate") ?: "gpu"
        val voice = intent.getStringExtra("voice") ?: ""
        val text = intent.getStringExtra("text") ?: SENTENCE
        val runs = intent.getIntExtra("runs", 2).coerceIn(1, 5)
        val pending = goAsync()
        thread(name = "tts-spike") {
            try {
                run(app, model, delegate, voice, text, runs)
            } catch (t: Throwable) {
                Log.e(TAG, "FAIL ${t.javaClass.name}: ${t.message}", t)
            } finally {
                pending.finish()
            }
        }
    }

    private fun run(ctx: Context, model: String, delegate: String, voice: String, text: String, runs: Int) {
        val file = File(ctx.filesDir, "models/tts/$model")
        require(file.isFile) { "model missing: ${file.absolutePath}" }
        val cache = File(ctx.cacheDir, "tts-kernels").apply { mkdirs() }
        Log.i(TAG, "START model=$model size=${file.length()} delegate=$delegate")
        Log.i(TAG, "NATIVE_DIR ${ctx.applicationInfo.nativeLibraryDir}: " +
            (File(ctx.applicationInfo.nativeLibraryDir).list()?.sorted()?.joinToString(" ") ?: "none"))
        mem("before_load")

        val base = BaseOptions.builder()
            .setModelAssetPath(file.absolutePath)
            .setDelegate(if (delegate.equals("gpu", true)) Delegate.GPU else Delegate.CPU)
            .build()
        val options = TextToSpeechOptions(
            baseOptions = base,
            defaultVoiceId = voice.ifEmpty { "af_heart" },
            speakingRate = 1.0f,
            cacheDirectory = cache.absolutePath,
        )
        val t0 = SystemClock.elapsedRealtime()
        val tts = TextToSpeech.create(options)
        Log.i(TAG, "LOAD_MS ${SystemClock.elapsedRealtime() - t0}")
        mem("after_load")
        Log.i(TAG, "MAPS_AFTER_LOAD ${mappedLibs()}")

        repeat(runs) { i ->
            val s0 = SystemClock.elapsedRealtime()
            val result = tts.synthesize(text, SynthesisOptions(voiceId = voice.ifEmpty { "af_heart" }))
            val ms = SystemClock.elapsedRealtime() - s0
            val samples = result.samples
            val audioSec = samples.size / SAMPLE_RATE.toDouble()
            val rtf = (ms / 1000.0) / audioSec
            Log.i(TAG, "RUN ${i + 1} synth_ms=$ms audio_s=${"%.2f".format(audioSec)} rtf=${"%.3f".format(rtf)} rate=${result.sampleRateHz}")
            Log.i(TAG, "NOISE ${noise(samples)}")
            mem("after_run_${i + 1}")
            if (i == 0) writeWav(File(ctx.cacheDir, "spike-$delegate.wav"), samples)
        }

        var first = -1L
        val s1 = SystemClock.elapsedRealtime()
        tts.synthesizeStream(text, SynthesisOptions(voiceId = voice.ifEmpty { "af_heart" }))
            .let { flow ->
                kotlinx.coroutines.runBlocking {
                    flow.collect { if (first < 0) first = SystemClock.elapsedRealtime() - s1 }
                }
            }
        Log.i(TAG, "FIRST_CHUNK_MS $first")
        mem("after_stream")
        Log.i(TAG, "MAPS_AFTER_SYNTH ${mappedLibs()}")
        tts.close()
        mem("after_close")
        Log.i(TAG, "DONE wav=${ctx.cacheDir}/spike-$delegate.wav")
    }

    private fun mem(tag: String) {
        val status = File("/proc/self/status").readLines()
        fun kb(key: String) = status.firstOrNull { it.startsWith("$key:") }
            ?.filter { it.isDigit() }?.toLongOrNull() ?: -1L
        Log.i(TAG, "MEM $tag rss_kb=${kb("VmRSS")} peak_rss_kb=${kb("VmHWM")} swap_kb=${kb("VmSwap")}")
    }

    /** Native libraries mapped into this process that matter for the GPU and clash checks. */
    private fun mappedLibs(): String = File("/proc/self/maps").readLines()
        .mapNotNull { it.substringAfterLast(' ', "").takeIf { p -> p.endsWith(".so") } }
        .map { it.substringAfterLast('/') }
        .filter { n -> KEYS.any { n.contains(it, ignoreCase = true) } }
        .distinct().sorted().joinToString(" ")

    /** Crude noise probe: peak, RMS, clipping count and the share of energy in sample-to-sample jumps. */
    private fun noise(x: FloatArray): String {
        if (x.isEmpty()) return "empty"
        var sum = 0.0
        var diff = 0.0
        var peak = 0f
        var clip = 0
        for (i in x.indices) {
            val v = x[i]
            sum += v * v
            if (abs(v) > peak) peak = abs(v)
            if (abs(v) >= 0.999f) clip++
            if (i > 0) diff += (v - x[i - 1]) * (v - x[i - 1])
        }
        val rms = sqrt(sum / x.size)
        val hf = if (sum > 0) diff / sum else 0.0
        return "peak=${"%.3f".format(peak)} rms=${"%.4f".format(rms)} clip=$clip diff_ratio=${"%.3f".format(hf)}"
    }

    private fun writeWav(f: File, x: FloatArray) {
        val data = ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in x) data.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVEfmt ".toByteArray())
        h.putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
        h.putShort(2).putShort(16).put("data".toByteArray()).putInt(data.capacity())
        RandomAccessFile(f, "rw").use { it.setLength(0); it.write(h.array()); it.write(data.array()) }
    }

    private companion object {
        const val TAG = "LatticeTtsSpike"
        const val SAMPLE_RATE = 24000
        const val SENTENCE = "The quick brown fox jumps over the lazy dog. " +
            "Today is a good day to test a small voice on a phone. Please tell me when the timer is done."
        val KEYS = listOf("mediapipe", "litert", "tensorflowlite", "tflite", "OpenCL", "GpuAccelerator", "xnnpack", "lattice")
    }
}
