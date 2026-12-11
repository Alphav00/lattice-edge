package dev.lattice.edge.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechPlayerTest {
    /**
     * Speaks instantly unless [hold] is set; fails the chunks listed in [failOn] (by text). With
     * [slowCancelMs], a cancelled chunk takes that long (virtual time) to wind down, like a real engine.
     */
    private class FakeSynth(
        val name: String,
        val failOn: Set<String> = emptySet(),
        val failPrepare: Boolean = false,
        val slowCancelMs: Long = 0,
    ) : SpeechSynthesizer {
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
            try {
                hold?.await()
            } finally {
                if (slowCancelMs > 0) withContext(NonCancellable) { delay(slowCancelMs) }
            }
            spoken += text
        }
        override fun stop() { stops++ }
    }

    /** Counts focus calls and logs them in order. */
    private class CountingHooks(var allow: Boolean = true) : PlaybackHooks {
        val log = mutableListOf<String>()
        val acquired get() = log.count { it == "acquire" }
        val released get() = log.count { it == "release" }
        override fun acquire(): Boolean {
            if (allow) log += "acquire"
            return allow
        }
        override fun release() { log += "release" }
    }

    private val scopes = mutableListOf<CoroutineScope>()

    @After fun cancelPlayers() = scopes.forEach { it.cancel() }

    /**
     * The player runs on a foreground scope that shares the test scheduler, so advanceUntilIdle()
     * drives it (backgroundScope work is not run by advanceUntilIdle). Cancelled after each test,
     * so a playback still held open does not keep runTest waiting.
     */
    private fun TestScope.player(vararg s: Pair<TtsProvider, SpeechSynthesizer>, hooks: PlaybackHooks = PlaybackHooks.None): SpeechPlayer {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scopes += scope
        return SpeechPlayer(scope, mapOf(*s), hooks)
    }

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
        assertEquals(listOf("acquire", "release", "acquire", "release"), hooks.log)
    }

    @Test fun speak_after_stop_waits_for_the_stopped_playback_to_let_go() = runTest {
        // The stopped utterance needs time to wind down; its cleanup must not release the new one's focus.
        val sys = FakeSynth("sys", slowCancelMs = 100).apply { hold = CompletableDeferred() }
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("a", "First."))
        runCurrent()
        assertEquals(listOf("acquire"), hooks.log)
        p.stop()
        p.speak(SpeechRequest("b", "Second."))
        advanceTimeBy(50)
        runCurrent()
        // Still winding down "a": "b" has not taken focus yet.
        assertEquals(listOf("acquire"), hooks.log)
        assertEquals(PlaybackState.Preparing("b"), p.state.value)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("acquire", "release", "acquire"), hooks.log)
        assertEquals(PlaybackState.Speaking("b"), p.state.value)
        sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(PlaybackState.Idle, p.state.value)
        assertEquals(listOf("Second."), sys.spoken)
        assertEquals(listOf("acquire", "release", "acquire", "release"), hooks.log)
    }

    @Test fun three_quick_requests_play_one_at_a_time() = runTest {
        // "b" is replaced while it still waits for "a" to wind down; "c" must still wait for "a",
        // or "a"'s cleanup would release the focus "c" just took.
        val sys = FakeSynth("sys", slowCancelMs = 100).apply { hold = CompletableDeferred() }
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("a", "First."))
        runCurrent()
        assertEquals(listOf("acquire"), hooks.log)
        p.speak(SpeechRequest("b", "Second."))
        p.speak(SpeechRequest("c", "Third."))
        advanceTimeBy(50)
        runCurrent()
        // Still winding down "a": nothing else has taken focus.
        assertEquals(listOf("acquire"), hooks.log)
        assertEquals(PlaybackState.Preparing("c"), p.state.value)
        advanceTimeBy(100)
        runCurrent()
        // "a" let go before "c" took focus; "b" never did.
        assertEquals(listOf("acquire", "release", "acquire"), hooks.log)
        assertEquals(PlaybackState.Speaking("c"), p.state.value)
        sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(PlaybackState.Idle, p.state.value)
        assertEquals(listOf("Third."), sys.spoken)
        assertEquals(listOf("acquire", "release", "acquire", "release"), hooks.log)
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
        val hooks = CountingHooks(allow = false)
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("m", "Hi."))
        advanceUntilIdle()
        assertTrue(p.state.value is PlaybackState.Error)
        assertEquals(emptyList<String>(), sys.spoken)
        // Nothing was granted, so nothing is given back.
        assertEquals(0, hooks.released)
    }

    @Test fun focus_is_taken_only_after_the_engine_is_ready() = runTest {
        val sys = FakeSynth("sys", failPrepare = true)
        val hooks = CountingHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        p.speak(SpeechRequest("m", "Hi."))
        advanceUntilIdle()
        assertEquals(PlaybackState.Error("m", "sys offline"), p.state.value)
        assertEquals(emptyList<String>(), hooks.log)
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

    @Test fun neural_provider_is_used_when_registered() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural")
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.NEURAL))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), neural.spoken)
        assertEquals(emptyList<String>(), sys.spoken)
    }

    @Test fun private_mode_keeps_the_on_device_neural_voice() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural")
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural)
        p.speak(SpeechRequest("m", "Secret.", preferred = TtsProvider.NEURAL, privateMode = true, online = false))
        advanceUntilIdle()
        assertEquals(listOf("Secret."), neural.spoken)
        assertEquals(emptyList<String>(), sys.spoken)
    }

    @Test fun chatterbox_is_used_when_chosen_and_allowed() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural")
        val remote = FakeSynth("cb")
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to remote)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), remote.spoken)
        assertEquals(emptyList<String>(), neural.spoken)
        assertEquals(emptyList<String>(), sys.spoken)
    }

    @Test fun blocked_chatterbox_speaks_with_the_neural_voice_else_the_system_voice() = runTest {
        // Private mode, offline and an on-device-only reply each keep Chatterbox from being called at all.
        val blocked = listOf(
            SpeechRequest("a", "Hi.", preferred = TtsProvider.CHATTERBOX, privateMode = true),
            SpeechRequest("b", "Hi.", preferred = TtsProvider.CHATTERBOX, online = false),
            SpeechRequest("c", "Hi.", preferred = TtsProvider.CHATTERBOX, onDeviceOnly = true),
        )
        for (req in blocked) {
            val sys = FakeSynth("sys")
            val neural = FakeSynth("neural")
            val remote = FakeSynth("cb")
            val withNeural = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to remote)
            withNeural.speak(req)
            advanceUntilIdle()
            assertEquals(req.id, listOf("Hi."), neural.spoken)
            val noNeural = player(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to remote)
            noNeural.speak(req.copy(id = req.id + "2"))
            advanceUntilIdle()
            assertEquals(req.id, listOf("Hi."), sys.spoken)
            assertEquals(0, remote.prepared)
            assertEquals(req.id, emptyList<String>(), remote.spoken)
        }
    }

    @Test fun an_on_device_only_stream_never_reaches_chatterbox() = runTest {
        // A reply read while it streams (#126) is routed once, when the utterance opens.
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural")
        val remote = FakeSynth("cb")
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to remote)
        val h = p.open(SpeechRequest("t", "", preferred = TtsProvider.CHATTERBOX, onDeviceOnly = true))
        h.push("One.")
        h.push("Two.")
        h.close()
        advanceUntilIdle()
        assertEquals(listOf("One.", "Two."), neural.spoken)
        assertEquals(0, remote.prepared)
        assertEquals(emptyList<String>(), remote.spoken)
        assertEquals(emptyList<String>(), sys.spoken)
    }

    @Test fun chatterbox_failure_mid_reply_hands_the_rest_to_neural() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural")
        val remote = FakeSynth("cb", failOn = setOf("Second sentence here."))
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to remote)
        val text = "A".repeat(SpeechText.MAX_CHUNK - 10) + ". " + "Second sentence here."
        p.speak(SpeechRequest("m", text, preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, remote.spoken.size)
        assertEquals(listOf("Second sentence here."), neural.spoken)
        assertEquals(emptyList<String>(), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun chatterbox_then_neural_failure_ends_at_the_system_voice() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural", failOn = setOf("Second sentence here."))
        val remote = FakeSynth("cb", failOn = setOf("Second sentence here."))
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to remote)
        val text = "A".repeat(SpeechText.MAX_CHUNK - 10) + ". " + "Second sentence here."
        p.speak(SpeechRequest("m", text, preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, remote.spoken.size)
        assertEquals(emptyList<String>(), neural.spoken)
        assertEquals(listOf("Second sentence here."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun chatterbox_that_cannot_prepare_falls_to_neural_then_system() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural")
        val remote = FakeSynth("cb", failPrepare = true)
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to remote)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), neural.spoken)
        assertEquals(emptyList<String>(), sys.spoken)

        val neuralDown = FakeSynth("neural", failPrepare = true)
        val sys2 = FakeSynth("sys")
        val q = player(TtsProvider.SYSTEM to sys2, TtsProvider.NEURAL to neuralDown, TtsProvider.CHATTERBOX to remote)
        q.speak(SpeechRequest("n", "Hi.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), sys2.spoken)
        assertEquals(PlaybackState.Idle, q.state.value)
    }

    @Test fun unregistered_neural_falls_back_to_system() = runTest {
        val sys = FakeSynth("sys")
        val p = player(TtsProvider.SYSTEM to sys)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.NEURAL))
        advanceUntilIdle()
        assertEquals(listOf("Hi."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun neural_failure_mid_reply_hands_the_rest_to_system() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural", failOn = setOf("Second sentence here."))
        // Two chunks: the first sentence nearly fills MAX_CHUNK.
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural)
        val text = "A".repeat(SpeechText.MAX_CHUNK - 10) + ". " + "Second sentence here."
        p.speak(SpeechRequest("m", text, preferred = TtsProvider.NEURAL))
        advanceUntilIdle()
        assertEquals(1, neural.spoken.size)
        assertEquals(listOf("Second sentence here."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun neural_that_cannot_prepare_falls_back() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural", failPrepare = true)
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural)
        p.speak(SpeechRequest("m", "Hi.", preferred = TtsProvider.NEURAL))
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
