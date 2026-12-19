package dev.lattice.edge.overlay

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.PowerManager
import dev.lattice.edge.avatar.CompanionSound
import dev.lattice.edge.avatar.CompanionSounds
import dev.lattice.edge.voice.AudioLevels
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Thin Android shell for [CompanionSounds]. Preloads all synthesised PCM buffers once so the
 * overlay frame budget never sees an allocation, uses [AudioAttributes.USAGE_ASSISTANCE_SONIFICATION]
 * (following system/notification volume, never the media stream) with no audio focus request and no
 * new permissions, and delegates every silence rule to [CompanionSounds.canPlay].
 */
class CompanionSoundPlayer(ctx: Context) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val notifications = ctx.getSystemService(NotificationManager::class.java)
    private val power = ctx.getSystemService(PowerManager::class.java)

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        // Notification-event usage follows the notification volume you hear chimes at; the sonification stream was
        // silent on the Pixel (Chi 2026-12-19: earcons have never worked).
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val format: AudioFormat = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(CompanionSounds.SAMPLE_RATE_HZ)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()

    private val buffers: Map<CompanionSound, ByteArray> = CompanionSounds.preloadAll()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "companion-earcon").apply { isDaemon = true }
    }
    private val activeTrack = AtomicReference<AudioTrack?>(null)

    fun playIfAllowed(
        sound: CompanionSound,
        enabled: Boolean,
        overlayShowing: Boolean,
        overlayHidden: Boolean,
        speechPlaying: Boolean,
    ) {
        val allowed = CompanionSounds.canPlay(
            enabled = enabled,
            // Vibrate still plays soft earcons; only Silent mutes them.
            ringerNormal = audio?.ringerMode != AudioManager.RINGER_MODE_SILENT,
            dndOn = isDndOn(),
            inCall = ScreenGuard.inCall.value || isCallMode(audio?.mode),
            overlayShowing = overlayShowing,
            overlayHidden = overlayHidden,
            powerSave = false,
            speechPlaying = speechPlaying,
            // The Hub listens most of the time; blocking on it meant earcons almost never played.
            micListening = false,
        )
        android.util.Log.i("earcon", "sound=$sound allowed=$allowed enabled=$enabled showing=$overlayShowing hidden=$overlayHidden speech=$speechPlaying ringer=${audio?.ringerMode} dnd=${isDndOn()}")
        if (!allowed) return
        val pcm = buffers[sound] ?: return
        val durationMs = CompanionSounds.durationMs(sound).toLong()
        executor.execute { playStatic(pcm, durationMs) }
    }

    /** Stops any earcon and ends the player's thread; the player is not used again after this. */
    fun release() {
        stop()
        executor.shutdown()
    }

    fun stop() {
        activeTrack.getAndSet(null)?.let { t ->
            runCatching { t.pause(); t.flush() }
            runCatching { t.stop() }
            runCatching { t.release() }
        }
    }

    private fun playStatic(pcm: ByteArray, durationMs: Long) {
        stop()
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size)
                .build()
        }.getOrNull() ?: return

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return
        }
        activeTrack.set(track)
        runCatching {
            val written = track.write(pcm, 0, pcm.size)
            if (written > 0) {
                track.play()
                Thread.sleep(durationMs + TAIL_MS)
            }
        }
        if (activeTrack.compareAndSet(track, null)) {
            runCatching { track.pause(); track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        } else {
            runCatching { track.release() }
        }
    }

    private fun isDndOn(): Boolean {
        val filter = notifications?.currentInterruptionFilter ?: return false
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    private fun isCallMode(mode: Int?): Boolean =
        mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE

    private companion object {
        const val TAIL_MS = 40L
    }
}
