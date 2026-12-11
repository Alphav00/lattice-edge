package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPolicyTest {
    private val both = setOf(TtsProvider.SYSTEM, TtsProvider.CHATTERBOX)
    private val systemOnly = setOf(TtsProvider.SYSTEM)
    private val withNeural = setOf(TtsProvider.SYSTEM, TtsProvider.NEURAL)
    private val all = TtsProvider.entries.toSet()
    private val modes = listOf(false to false, false to true, true to false, true to true)

    @Test fun system_is_always_system() {
        for ((p, o) in modes) for (av in listOf(both, withNeural, all)) {
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.SYSTEM, p, o, av))
        }
    }

    @Test fun neural_is_used_when_selected_and_registered_in_every_mode() {
        // #125 D3: the neural voice runs on the phone, so private mode and offline do not block it.
        for ((p, o) in modes) {
            assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.NEURAL, p, o, withNeural))
            assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.NEURAL, p, o, all))
        }
    }

    @Test fun neural_selected_but_unavailable_falls_back_to_system() {
        for ((p, o) in modes) for (av in listOf(systemOnly, both, emptySet())) {
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.NEURAL, p, o, av))
        }
    }

    @Test fun chatterbox_speaks_only_when_chosen_registered_online_and_public() {
        for (av in listOf(both, all)) {
            assertEquals(TtsProvider.CHATTERBOX, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = false, online = true, available = av))
        }
        // Private mode keeps text on the phone, and offline there is no server to reach.
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = true, online = true, available = both))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = false, online = false, available = both))
        // Chatterbox not registered (no client built): the system voice.
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, privateMode = false, online = true, available = systemOnly))
    }

    @Test fun blocked_or_missing_chatterbox_falls_to_the_neural_voice_then_the_system_voice() {
        // #125 D3 order: remote, then neural, then system.
        for ((p, o) in modes) {
            if (!p && o) continue // the one mode where Chatterbox speaks
            assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.CHATTERBOX, p, o, all))
            assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.CHATTERBOX, p, o, withNeural))
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, p, o, both))
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, p, o, systemOnly))
        }
        // Not registered but online and public: still the neural voice, not the system voice, when it can speak.
        assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.CHATTERBOX, false, true, withNeural))
    }

    @Test fun an_on_device_only_reply_never_gets_a_remote_voice() {
        // Chi's standing rule: a reply to a screen or image turn stays on the phone, whatever else is set.
        for ((p, o) in modes) for (pref in TtsProvider.entries) for (av in listOf(both, all, systemOnly, withNeural, emptySet())) {
            val chosen = TtsRouting.select(pref, p, o, av, onDeviceOnly = true)
            assertFalse("$pref private=$p online=$o available=$av -> $chosen", chosen.remote)
        }
        // The open case that would otherwise speak with Chatterbox goes to the neural voice, else the system voice.
        assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.CHATTERBOX, false, true, all, onDeviceOnly = true))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.CHATTERBOX, false, true, both, onDeviceOnly = true))
        // The default is not on-device only, so existing callers are unchanged.
        assertEquals(TtsProvider.CHATTERBOX, TtsRouting.select(TtsProvider.CHATTERBOX, false, true, both))
    }

    @Test fun on_device_only_leaves_the_on_device_voices_alone() {
        for ((p, o) in modes) for (flag in listOf(false, true)) {
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.SYSTEM, p, o, all, flag))
            assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsProvider.NEURAL, p, o, all, flag))
            assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsProvider.NEURAL, p, o, systemOnly, flag))
        }
    }

    @Test fun fallback_after_a_failure_is_neural_after_remote_else_system() {
        assertEquals(TtsProvider.NEURAL, TtsRouting.fallback(TtsProvider.CHATTERBOX, all))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.fallback(TtsProvider.CHATTERBOX, both))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.fallback(TtsProvider.NEURAL, all))
        assertEquals(TtsProvider.SYSTEM, TtsRouting.fallback(TtsProvider.SYSTEM, all))
    }

    @Test fun choices_and_stored_names() {
        assertEquals(listOf(TtsProvider.SYSTEM, TtsProvider.NEURAL, TtsProvider.CHATTERBOX), TtsProvider.choices)
        assertTrue(TtsProvider.CHATTERBOX.remote)
        assertFalse(TtsProvider.NEURAL.remote)
        assertEquals(TtsProvider.SYSTEM, TtsProvider.fromStored("SYSTEM"))
        assertEquals(TtsProvider.NEURAL, TtsProvider.fromStored("NEURAL"))
        // A saved Chatterbox choice is kept (#125 D3 had read it as the neural voice).
        assertEquals(TtsProvider.CHATTERBOX, TtsProvider.fromStored("CHATTERBOX"))
        // #125 D2/D3: nothing saved is the neural voice (routing falls back to the system voice).
        assertEquals(TtsProvider.NEURAL, TtsProvider.DEFAULT)
        assertEquals(TtsProvider.NEURAL, TtsProvider.fromStored(null))
        assertEquals(TtsProvider.SYSTEM, TtsProvider.fromStored("neural"))
        for (c in TtsProvider.choices) assertEquals(c, TtsProvider.fromStored(c.name))
    }

    @Test fun prefs_default_off_and_decode_bad_values() {
        val d = TtsPrefs.decode(null, null, null, null)
        assertEquals(TtsPrefs(), d)
        assertFalse(d.autoSpeak) // D1
        assertEquals(TtsProvider.NEURAL, d.provider) // #125 D2/D3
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
        // An explicit system choice is kept.
        assertEquals(TtsProvider.SYSTEM, TtsPrefs.decode(null, "SYSTEM", null, null).provider)
        // With no model the default still speaks with the system voice.
        assertEquals(TtsProvider.SYSTEM, TtsRouting.select(TtsPrefs().provider, false, true, setOf(TtsProvider.SYSTEM)))
        assertEquals(TtsProvider.NEURAL, TtsRouting.select(TtsPrefs().provider, false, true, setOf(TtsProvider.SYSTEM, TtsProvider.NEURAL)))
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
