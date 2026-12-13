package dev.lattice.edge.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubVoiceTest {
    private fun pause(
        granted: Boolean = true, enabled: Boolean = true, visible: Boolean = true, inCall: Boolean = false,
        recognizer: Boolean = true, failed: Boolean = false, speaking: Boolean = false, busy: Boolean = false,
    ) = HubVoice.pause(granted, enabled, visible, inCall, recognizer, failed, speaking, busy)

    @Test fun listens_only_when_nothing_stops_it() {
        assertNull(pause())
        assertEquals(HubVoice.Pause.NO_PERMISSION, pause(granted = false, enabled = false, visible = false))
        assertEquals(HubVoice.Pause.MUTED, pause(enabled = false, visible = false))
        assertEquals(HubVoice.Pause.NOT_VISIBLE, pause(visible = false, inCall = true))
        assertEquals(HubVoice.Pause.IN_CALL, pause(inCall = true, speaking = true))
        assertEquals(HubVoice.Pause.NO_RECOGNIZER, pause(recognizer = false, failed = true))
        assertEquals(HubVoice.Pause.RECOGNIZER_FAILED, pause(failed = true, speaking = true))
        assertEquals(HubVoice.Pause.SPEAKING, pause(speaking = true, busy = true))
        assertEquals(HubVoice.Pause.BUSY, pause(busy = true))
    }

    @Test fun drops_blank_and_one_character_results() {
        assertNull(HubVoice.accept(null))
        assertNull(HubVoice.accept("   "))
        assertNull(HubVoice.accept("a"))
        assertNull(HubVoice.accept(" . "))
        assertEquals("hi", HubVoice.accept(" hi "))
        assertEquals("what is the time", HubVoice.accept("what  is\nthe time"))
        assertEquals(HubVoice.MAX_CHARS, HubVoice.accept("ab".repeat(5_000))!!.length)
    }

    @Test fun mic_level_maps_recognizer_db_to_zero_one() {
        assertEquals(0f, HubVoice.micLevel(-2f), 0f)
        assertEquals(0.5f, HubVoice.micLevel(5f), 1e-6f)
        assertEquals(1f, HubVoice.micLevel(12f), 0f)
        assertEquals(0f, HubVoice.micLevel(Float.NaN), 0f)
    }

    @Test fun pcm_level_is_zero_for_silence_and_one_at_full_scale() {
        assertEquals(0f, HubVoice.pcmLevel(ByteArray(0)), 0f)
        assertEquals(0f, HubVoice.pcmLevel(ByteArray(400)), 0f)
        val full = ByteArray(400) { i -> if (i % 2 == 0) 0xFF.toByte() else 0x7F }
        assertEquals(1f, HubVoice.pcmLevel(full), 1e-3f)
        // -20 dBFS: 3277 = 0x0CCD.
        val quiet = ByteArray(400) { i -> if (i % 2 == 0) 0xCD.toByte() else 0x0C }
        assertEquals(40f / 60f, HubVoice.pcmLevel(quiet), 0.01f)
        // Slice bounds: out-of-range offsets and odd lengths never throw.
        assertEquals(0f, HubVoice.pcmLevel(full, off = 500, len = 10), 0f)
        val odd = HubVoice.pcmLevel(full, off = 1, len = 3)
        assertTrue(odd in 0f..1f)
    }

    @Test fun system_voice_gets_a_pulse_real_audio_wins() {
        assertEquals(0.3f, HubVoice.shown(mic = 0.3f, speaker = 0f, speaking = false, pulsePhase = 0f), 0f)
        assertEquals(0.8f, HubVoice.shown(mic = 0f, speaker = 0.8f, speaking = true, pulsePhase = 0f), 0f)
        val pulse = HubVoice.shown(mic = 0f, speaker = 0f, speaking = true, pulsePhase = 0f)
        assertTrue(pulse in 0.09f..0.41f)
    }

    @Test fun backoff_doubles_to_a_cap() {
        assertEquals(0L, HubVoice.backoffMs(0))
        assertEquals(250L, HubVoice.backoffMs(1))
        assertEquals(500L, HubVoice.backoffMs(2))
        assertEquals(HubVoice.MAX_BACKOFF_MS, HubVoice.backoffMs(40))
    }

    @Test fun vals_own_reply_heard_back_is_an_echo() {
        val reply = "The weather today is sunny with a high of 21 degrees. Bring sunglasses."
        // Shorter than ECHO_RUN: too short to judge here (the tail stops it).
        assertFalse(HubVoice.isEcho("bring sunglasses", reply))
        assertTrue(HubVoice.isEcho("with a high of 21 degrees bring sunglasses", reply))
        // The recognizer mishears a word or two: still an echo.
        assertTrue(HubVoice.isEcho("with a high of 21 degrees bring sun glasses", reply))
    }

    @Test fun a_real_question_is_not_an_echo() {
        val reply = "The weather today is sunny with a high of 21 degrees."
        assertFalse(HubVoice.isEcho("what about tomorrow in Paris", reply))
        assertFalse(HubVoice.isEcho("is it sunny tomorrow too", reply))
        assertFalse(HubVoice.isEcho("thanks", reply))
        // Every word is in the reply, but not as Val said it: a real question, kept.
        assertFalse(HubVoice.isEcho("is the weather today sunny", reply))
        assertFalse(HubVoice.isEcho("what is the weather today", null))
        assertFalse(HubVoice.isEcho(null, reply))
    }

    @Test fun the_tail_is_a_short_pause_and_speaking_pauses_the_mic() {
        assertTrue(HubVoice.ECHO_TAIL_MS in 300L..1_500L)
        assertEquals(HubVoice.Pause.SPEAKING, HubVoice.pause(true, true, true, false, true, false, speaking = true, busy = false))
    }
}
