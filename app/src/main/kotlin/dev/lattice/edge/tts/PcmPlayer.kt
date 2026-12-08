package dev.lattice.edge.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Plays Chatterbox's 16-bit PCM through an [AudioTrack] (#114) with the same [attrs]
 * (USAGE_ASSISTANT) the controller requests audio focus with. One track per piece, written
 * without blocking so cancel and [stop] take effect within a few milliseconds.
 */
class AndroidPcmPlayer(private val attrs: AudioAttributes) : PcmSink {
    private val lock = Any()
    private var track: AudioTrack? = null
    @Volatile private var stopped = false

    override suspend fun play(audio: PcmAudio) = withContext<Unit>(Dispatchers.IO) {
        val mask = when (audio.channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> throw IllegalStateException("Unsupported channel count ${audio.channels}")
        }
        if (audio.sampleRate !in 4_000..192_000) throw IllegalStateException("Unsupported sample rate ${audio.sampleRate}")
        val frameBytes = 2 * audio.channels
        val pcm = audio.pcm
        val minBuf = AudioTrack.getMinBufferSize(audio.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val bufBytes = maxOf(minBuf, frameBytes * 1024) * 2
        val t = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(audio.sampleRate)
                    .setChannelMask(mask)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufBytes)
            .build()
        if (t.state != AudioTrack.STATE_INITIALIZED) {
            t.release()
            throw IllegalStateException("Audio output unavailable")
        }
        synchronized(lock) { track = t; stopped = false }
        try {
            val deadline = System.currentTimeMillis() + audio.durationMs + DRAIN_SLACK_MS
            t.play()
            // Whole frames only; a trailing odd byte is dropped.
            val total = pcm.size - pcm.size % frameBytes
            write(t, pcm, total)
            // A buffer of silence after the speech, so a short piece is pushed out of the track's
            // buffer too; then wait until the head has passed the last speech frame.
            write(t, ByteArray(bufBytes - bufBytes % frameBytes), bufBytes - bufBytes % frameBytes)
            val frames = total / frameBytes
            while (!stopped && t.playbackHeadPosition < frames && System.currentTimeMillis() < deadline) {
                ensureActive()
                delay(20)
            }
        } finally {
            synchronized(lock) { if (track === t) track = null }
            runCatching { t.pause(); t.flush() }
            runCatching { t.stop() }
            t.release()
        }
    }

    /** Writes [len] bytes without blocking, so a cancel or [stop] is seen between writes. */
    private suspend fun write(t: AudioTrack, data: ByteArray, len: Int) {
        var off = 0
        while (off < len && !stopped) {
            currentCoroutineContext().ensureActive()
            val n = t.write(data, off, minOf(WRITE_BYTES, len - off), AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) throw IllegalStateException("Audio write failed ($n)")
            if (n == 0) delay(10) else off += n
        }
    }

    override fun stop() {
        val t = synchronized(lock) { stopped = true; track } ?: return
        runCatching { t.pause(); t.flush() }
    }

    private companion object {
        const val WRITE_BYTES = 8_192
        const val DRAIN_SLACK_MS = 2_000L
    }
}
