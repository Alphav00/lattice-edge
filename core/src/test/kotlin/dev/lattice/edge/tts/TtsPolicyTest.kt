package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPolicyTest {
    private val systemOnly = setOf(TtsProvider.SYSTEM)
    private val withNeural = setOf(TtsProvider.SYSTEM, TtsProvider.NEURAL)

    @Test fun system_is_always_system() {
        for (av in listOf(systemOnly, withNeural, emptySet())) {
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.SYSTEM, av))
        }
    }

    @Test fun neural_is_used_when_selected_and_registered() {
        assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.NEURAL, withNeural))
    }

    @Test fun neural_selected_but_unavailable_falls_back_to_system() {
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.NEURAL, systemOnly))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.NEURAL, emptySet()))
    }

    @Test fun every_failure_falls_back_to_the_system_voice() {
        for (p in TtsProvider.entries) assertEquals(TtsProvider.SYSTEM, TtsRouting.fallback(p))
    }

    @Test fun choices_and_stored_names() {
        assertEquals(listOf(TtsProvider.SYSTEM, TtsProvider.NEURAL), TtsProvider.choices)
        assertEquals(TtsProvider.SYSTEM, TtsProvider.fromStored("SYSTEM"))
        assertEquals(TtsProvider.NEURAL, TtsProvider.fromStored("NEURAL"))
        // The retired Chatterbox choice reads as the default (neural, then the system voice).
        assertEquals(TtsProvider.DEFAULT, TtsProvider.fromStored("CHATTERBOX"))
        assertEquals(TtsProvider.NEURAL, TtsProvider.DEFAULT)
        assertEquals(TtsProvider.NEURAL, TtsProvider.fromStored(null))
        assertEquals(TtsProvider.SYSTEM, TtsProvider.fromStored("neural"))
        for (c in TtsProvider.choices) assertEquals(c, TtsProvider.fromStored(c.name))
    }

    @Test fun prefs_default_off_and_decode_bad_values() {
        val d = TtsPrefs.decode(null, null, null, null)
        assertEquals(TtsPrefs(), d)
        assertFalse(d.autoSpeak)
        assertEquals(TtsProvider.NEURAL, d.provider)
        assertEquals(1f, d.rate, 0f)
        assertEquals("", d.voice)
        assertEquals("", d.engine)

        val e = TtsPrefs.decode(true, "CHATTERBOX", 9f, "  en-us-x-iol-local ")
        assertTrue(e.autoSpeak)
        assertEquals(TtsProvider.DEFAULT, e.provider)
        assertEquals(TtsPrefs.MAX_RATE, e.rate, 0f)
        assertEquals("en-us-x-iol-local", e.voice)

        assertEquals("org.woheller69.ttsengine", TtsPrefs.decode(null, null, null, null, " org.woheller69.ttsengine ").engine)
        assertEquals("", TtsPrefs.decode(null, null, null, null, "   ").engine)
        assertEquals(TtsProvider.SYSTEM, TtsPrefs.decode(null, "NOPE", null, null).provider)
        assertEquals(TtsProvider.SYSTEM, TtsPrefs.decode(null, "SYSTEM", null, null).provider)
        // With no model the default still speaks with the system voice.
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsPrefs().provider, systemOnly))
        assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsPrefs().provider, withNeural))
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
