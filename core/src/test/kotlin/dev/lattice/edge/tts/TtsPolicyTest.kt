package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPolicyTest {
    private val both = setOf(TtsProvider.SYSTEM, TtsProvider.CHATTERBOX)
    private val systemOnly = setOf(TtsProvider.SYSTEM)

    @Test fun system_is_always_system() {
        for (p in listOf(true, false)) for (o in listOf(true, false)) {
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.SYSTEM, p, o, both))
        }
    }

    @Test fun remote_only_when_online_public_and_registered() {
        assertEquals(TtsProvider.CHATTERBOX, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = false, online = true, available = both))
        // D3: private mode keeps text on the phone; the local voice still speaks.
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = true, online = true, available = both))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = false, online = false, available = both))
        // Chatterbox not registered (no client built): fall back.
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = false, online = true, available = systemOnly))
    }

    @Test fun prefs_default_off_and_decode_bad_values() {
        val d = TtsPrefs.decode(null, null, null, null)
        assertEquals(TtsPrefs(), d)
        assertFalse(d.autoSpeak) // D1
        assertEquals(TtsProvider.SYSTEM, d.provider)
        assertEquals(1f, d.rate, 0f)
        assertEquals("", d.voice)
        assertEquals("", d.engine)

        val e = TtsPrefs.decode(true, "CHATTERBOX", 9f, "  en-us-x-iol-local ")
        assertTrue(e.autoSpeak)
        assertEquals(TtsProvider.CHATTERBOX, e.provider)
        assertEquals(TtsPrefs.MAX_RATE, e.rate, 0f)
        assertEquals("en-us-x-iol-local", e.voice)
        assertEquals("", e.engine)

        assertEquals("org.woheller69.ttsengine", TtsPrefs.decode(null, null, null, null, " org.woheller69.ttsengine ").engine)
        assertEquals("", TtsPrefs.decode(null, null, null, null, "   ").engine)

        assertEquals(TtsProvider.SYSTEM, TtsPrefs.decode(null, "NOPE", null, null).provider)
        assertEquals(TtsPrefs.MIN_RATE, TtsPrefs.decode(null, null, 0.1f, null).rate, 0f)
        assertEquals(1f, TtsPrefs.decode(null, null, Float.NaN, null).rate, 0f)
        assertEquals(SpeechOptions(1.5f, "v"), TtsPrefs(rate = 1.5f, voice = "v").options)
        assertEquals(0.5f, SpeechOptions(rate = 0f).clamped().rate, 0f)
    }

    @Test fun engine_choice_uses_saved_engine_only_when_installed() {
        val installed = listOf("com.google.android.tts", "org.woheller69.ttsengine")
        assertEquals(TtsEngineChoice("", false), TtsEngineChoice.resolve("", installed))
        assertEquals(TtsEngineChoice("", false), TtsEngineChoice.resolve(null, installed))
        assertEquals(TtsEngineChoice("", false), TtsEngineChoice.resolve("  ", emptyList()))
        assertEquals(TtsEngineChoice("org.woheller69.ttsengine", false), TtsEngineChoice.resolve(" org.woheller69.ttsengine", installed))
        // Uninstalled: the system default, flagged so Settings and Status can say so.
        assertEquals(TtsEngineChoice("", true), TtsEngineChoice.resolve("com.example.gone", installed))
        assertEquals(TtsEngineChoice("", true), TtsEngineChoice.resolve("org.woheller69.ttsengine", emptyList()))
    }

    @Test fun same_engine_reads_blank_as_the_system_default() {
        val google = "com.google.android.tts"
        assertTrue(TtsEngineChoice.sameEngine("", " ", google))
        assertTrue(TtsEngineChoice.sameEngine("", google, google))
        assertTrue(TtsEngineChoice.sameEngine(" $google", null, google))
        assertFalse(TtsEngineChoice.sameEngine("", "org.woheller69.ttsengine", google))
        // Default unknown: "" only matches "".
        assertTrue(TtsEngineChoice.sameEngine(null, ""))
        assertFalse(TtsEngineChoice.sameEngine("", google))
    }

    @Test fun playback_state_activity() {
        assertTrue(PlaybackState.Speaking("a").isActive("a"))
        assertTrue(PlaybackState.Preparing("a").isActive("a"))
        assertFalse(PlaybackState.Speaking("a").isActive("b"))
        assertFalse(PlaybackState.Error("a", "x").isActive("a"))
        assertFalse(PlaybackState.Idle.busy)
        assertTrue(PlaybackState.Preparing("a").busy)
    }
}
