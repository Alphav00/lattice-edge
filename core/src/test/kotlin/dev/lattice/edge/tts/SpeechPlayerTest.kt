package dev.lattice.edge.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechPlayerTest {
    /** Speaks instantly unless [hold] is set; fails the chunks listed in [failOn] (by text). */
    private class FakeSynth(val name: String, val failOn: Set<String> = emptySet(), val failPrepare: Boolean = false) : SpeechSynthesizer {
        val spoken = mutableListOf<String>()
        var prepared = 0
        var stops = 0
        var hold: CompletableDeferred<Unit>? = null
        override suspend fun prepare() {
            prepared++
            if (failPrepare) error("$name offline")
        }
        override suspend fun speak(text: String, opts: SpeechOptions) {
            if (text in failOn) error("$name failed")
            hold?.await()
            spoken += text
        }
        override fun stop() { stops++ }
    }

    private class CountingHooks(var allow: Boolean = true) : PlaybackHooks {
        var acquired = 0
        var released = 0
        override fun acquire(): Boolean { if (allow) acquired++; return allow }
        override fun release() { released++ }
    }

    private fun TestScope.player(vararg s: Pair<TtsProvider, SpeechSynthesizer>, hooks: PlaybackHooks = PlaybackHooks.None) =
        SpeechPlayer(backgroundScope, mapOf(*s), hooks)

    @Test fun idle_preparing_speaking_idle() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        assertEquals(PlaybackState.Idle, p.state.value)
        p.speak(SpeechRequest("m1", "Hello there. Bye."))
        assertEquals(PlaybackState.Preparing("m1"), p.state.value)
        runCurrent()
        assertEquals(PlaybackState.Speaking("m1"), p.state.value)
        sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(PlaybackState.Idle, p.state.value)
        assertEquals(listOf("Hello there. Bye."), sys.spoken)
        assertEquals(1, hooks.acquired)
        assertEquals(1, hooks.released)
    }

    @Test fun stop_silences_and_releases() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("m1", "Long reply."))
        runCurrent()
        p.stop()
        assertEquals(PlaybackState.Idle, p.state.value)
        advanceUntilIdle()
        assertEquals(PlaybackState.Idle, p.state.value)
        assertTrue(sys.stops >= 1)
        assertEquals(emptyList<String>(), sys.spoken)
        assertEquals(1, hooks.released)
    }

    @Test fun stop_by_id_only_stops_that_playback() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val p = player(TtsProvider.SYSTEM to sys)
        p.speak(SpeechRequest("chat", "Hi."))
        runCurrent()
        p.stop("overlay")
        assertEquals(PlaybackState.Speaking("chat"), p.state.value)
        p.stop("chat")
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun a_new_request_replaces_the_old_one() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("a", "First."))
        runCurrent()
        p.speak(SpeechRequest("b", "Second."))
        assertEquals(PlaybackState.Preparing("b"), p.state.value)
        runCurrent()
        assertEquals(PlaybackState.Speaking("b"), p.state.value)
        sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Second."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
        // The old playback gave focus back before the new one took it.
        assertEquals(2, hooks.acquired)
        assertEquals(2, hooks.released)
    }

    @Test fun nothing_to_say_goes_straight_back_to_idle() = runTest {
        val sys = FakeSynth("sys")
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("m", "```\ncode only\n```"))
        advanceUntilIdle()
        assertEquals(PlaybackState.Idle, p.state.value)
        assertEquals(0, hooks.acquired)
    }

    @Test fun refused_focus_is_an_error_and_nothing_plays() = runTest {
        val sys = FakeSynth("sys")
        val p = player(TtsProvider.SYSTEM to sys, hooks = CountingHooks(allow = false))
        p.speak(SpeechRequest("m", "Hi."))
        advanceUntilIdle()
        assertTrue(p.state.value is PlaybackState.Error)
        assertEquals(emptyList<String>(), sys.spoken)
    }

    @Test fun system_failure_is_an_error_state() = runTest {
        val sys = FakeSynth("sys", failOn = setOf("Hi."))
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("m", "Hi."))
        advanceUntilIdle()
        assertEquals(PlaybackState.Error("m", "sys failed"), p.state.value)
        assertEquals(1, hooks.released)
    }

    @Test fun remote_provider_is_used_when_allowed() = runTest {
        val sys = FakeSynth("sys")
        val remote = FakeSynth("cb")
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to remote)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), remote.spoken)
        assertEquals(emptyList<String>(), sys.spoken)
    }

    @Test fun private_mode_routes_to_the_system_voice() = runTest {
        val sys = FakeSynth("sys")
        val remote = FakeSynth("cb")
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to remote)
        p.speak(SpeechRequest("m", "Secret.", preferred = TtsProvider.CHATTERBOX, privateMode = true))
        advanceUntilIdle()
        assertEquals(listOf("Secret."), sys.spoken)
        assertEquals(0, remote.prepared)
    }

    @Test fun unregistered_remote_falls_back_to_system() = runTest {
        val sys = FakeSynth("sys")
        val p = player(TtsProvider.SYSTEM to sys)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun remote_failure_mid_reply_hands_the_rest_to_system() = runTest {
        val sys = FakeSynth("sys")
        val remote = FakeSynth("cb", failOn = setOf("Second sentence here."))
        // Two chunks: the first sentence nearly fills MAX_CHUNK.
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to remote)
        val text = "A".repeat(SpeechText.MAX_CHUNK - 10) + ". " + "Second sentence here."
        p.speak(SpeechRequest("m", text, preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, remote.spoken.size)
        assertEquals(listOf("Second sentence here."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun remote_that_cannot_prepare_falls_back() = runTest {
        val sys = FakeSynth("sys")
        val remote = FakeSynth("cb", failPrepare = true)
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to remote)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun no_engine_at_all_is_an_error() = runTest {
        val p = player()
        p.speak(SpeechRequest("m", "Hi."))
        advanceUntilIdle()
        assertEquals(PlaybackState.Error("m", "No speech engine"), p.state.value)
    }
}
