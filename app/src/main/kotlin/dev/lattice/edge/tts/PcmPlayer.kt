package dev.lattice.edge.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import dev.lattice.edge.voice.AudioLevels
import dev.lattice.edge.voice.HubVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Plays Chatterbox's 16-bit PCM through an [AudioTrack] (#114) with the same [attrs]
 * (USAGE_ASSISTANT) the controller requests audio focus with.
 *
 * The pieces of one chunk share a track while their format (sample rate, channels) stays the same,
 * so there is no gap between them: a piece that is not the last is written and returned from while
 * its end is still buffered. Only after the last piece (or on [finish]) is trailing silence written
 * and the track drained. A format change drains and replaces the track. Writes never block, so
 * cancel and [stop] take effect within a few milliseconds, and the track is released on every path.
 */
class AndroidPcmPlayer(private val attrs: AudioAttributes) : PcmSink {
    private class Open(val track: AudioTrack, val sampleRate: Int, val channels: Int, val bufBytes: Int) {
        val frameBytes = 2 * channels
        /** Speech frames written since play() started. */
        var frames = 0L
    }

    private val lock = Any()
    private var open: Open? = null
    /** True while play()/finish() uses [open]; [stop] then leaves the release to that call. */
    private var busy = false
    /** Set by [stop]; cleared only by [begin], once per chunk, so a stop is never lost mid-chunk. */
    @Volatile private var stopped = false

    override fun begin() {
        stopped = false
    }

    override suspend fun play(audio: PcmAudio, last: Boolean) = withContext<Unit>(Dispatchers.IO) {
        val mask = when (audio.channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> throw IllegalStateException("Unsupported channel count ${audio.channels}")
        }
        if (audio.sampleRate !in 4_000..192_000) throw IllegalStateException("Unsupported sample rate ${audio.sampleRate}")
        claim()
        try {
            var o = synchronized(lock) { open }
            if (stopped) {
                // Stopped since this chunk began (between pieces, or during a format-change drain):
                // play nothing and keep no output open.
                o?.let { release(it) }
                return@withContext
            }
            if (o != null && (o.sampleRate != audio.sampleRate || o.channels != audio.channels)) {
                // A new format needs a new track; what is queued on the old one is heard first.
                drain(o)
                release(o)
                o = null
                // A stop() during the drain ends the chunk here; no new track is opened.
                if (stopped) return@withContext
            }
            if (o == null) {
                o = create(audio.sampleRate, audio.channels, mask)
                synchronized(lock) { open = o }
                o.track.play()
            }
            val pcm = audio.pcm
            // Whole frames only; a trailing odd byte is dropped.
            val total = pcm.size - pcm.size % o.frameBytes
            write(o.track, pcm, total)
            o.frames += total / o.frameBytes
            // Between pieces the next sentence is still being made: the Hub ring goes quiet, not frozen.
            if (!last) AudioLevels.setSpeaker(0f)
            if (last || stopped) {
                if (!stopped) drain(o)
                release(o)
            }
        } catch (e: Throwable) {
            synchronized(lock) { open }?.let { release(it) }
            throw e
        } finally {
            unclaim()
        }
    }

    override suspend fun finish() = withContext<Unit>(Dispatchers.IO) {
        claim()
        try {
            val o = synchronized(lock) { open } ?: return@withContext
            try {
                if (!stopped) drain(o)
            } finally {
                release(o)
            }
        } finally {
            unclaim()
        }
    }

    override fun stop() {
        val (o, idle) = synchronized(lock) {
            stopped = true
            val cur = open ?: return
            if (!busy) open = null
            cur to !busy
        }
        runCatching { o.track.pause(); o.track.flush() }
        // An idle track (between pieces, or left by a failure) is released here; a busy one by its caller.
        if (idle) releaseTrack(o.track)
    }

    private fun claim() = synchronized(lock) { busy = true }

    private fun unclaim() = synchronized(lock) { busy = false }

    private fun create(sampleRate: Int, channels: Int, mask: Int): Open {
        val frameBytes = 2 * channels
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val bufBytes = maxOf(minBuf, frameBytes * 1024) * 2
        val t = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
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
        return Open(t, sampleRate, channels, bufBytes)
    }

    /**
     * Writes a buffer of silence after the speech, so the end of a short piece is pushed out of the
     * track's buffer too, then waits until the head has passed the last speech frame.
     */
    private suspend fun drain(o: Open) {
        val silence = o.bufBytes - o.bufBytes % o.frameBytes
        write(o.track, ByteArray(silence), silence)
        val queuedMs = (o.frames - o.track.playbackHeadPosition.toLong()).coerceAtLeast(0) * 1000 / o.sampleRate
        val deadline = System.currentTimeMillis() + queuedMs + DRAIN_SLACK_MS
        while (!stopped && o.track.playbackHeadPosition.toLong() < o.frames && System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            delay(20)
        }
    }

    /** Forgets [o] and releases its track. */
    private fun release(o: Open) {
        synchronized(lock) { if (open === o) open = null }
        releaseTrack(o.track)
    }

    private fun releaseTrack(t: AudioTrack) {
        AudioLevels.setSpeaker(0f)
        runCatching { t.pause(); t.flush() }
        runCatching { t.stop() }
        runCatching { t.release() }
    }

    /** Writes [len] bytes without blocking, so a cancel or [stop] is seen between writes. */
    private suspend fun write(t: AudioTrack, data: ByteArray, len: Int) {
        var off = 0
        while (off < len && !stopped) {
            currentCoroutineContext().ensureActive()
            val n = t.write(data, off, minOf(WRITE_BYTES, len - off), AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) throw IllegalStateException("Audio write failed ($n)")
            if (n == 0) {
                delay(10)
            } else {
                // The Hub waveform follows Val's voice (level only). Writes are paced by the small track
                // buffer, so this runs at most a buffer (~100-200 ms) ahead of what is heard.
                AudioLevels.setSpeaker(HubVoice.pcmLevel(data, off, n))
                off += n
            }
        }
    }

    private companion object {
        const val WRITE_BYTES = 8_192
        const val DRAIN_SLACK_MS = 2_000L
    }
}
