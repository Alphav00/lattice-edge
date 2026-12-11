package dev.lattice.edge.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SpeechPlayer.open (#126): an utterance fed sentence by sentence while the reply streams. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeechPlayerStreamTest {
    private class FakeSynth(val name: String, val failOn: Set<String> = emptySet()) : SpeechSynthesizer {
        val spoken = mutableListOf<String>()
        var stops = 0
        var hold: CompletableDeferred<Unit>? = null
        override suspend fun speak(text: String, opts: SpeechOptions) {
            if (text in failOn) error("$name failed")
            hold?.await()
            spoken += text
        }
        override fun stop() { stops++ }
    }

    private class LogHooks : PlaybackHooks {
        val log = mutableListOf<String>()
        override fun acquire(): Boolean { log += "acquire"; return true }
        override fun release() { log += "release" }
    }

    private val scopes = mutableListOf<CoroutineScope>()

    @After fun cancelPlayers() = scopes.forEach { it.cancel() }

    private fun TestScope.player(vararg s: Pair<TtsProvider, SpeechSynthesizer>, hooks: PlaybackHooks = PlaybackHooks.None): SpeechPlayer {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scopes += scope
        return SpeechPlayer(scope, mapOf(*s), hooks)
    }

    @Test fun first_sentence_speaks_before_close_and_order_holds() = runTest {
        val sys = FakeSynth("sys")
        val hooks = LogHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        val h = p.open(SpeechRequest("t", ""))
        runCurrent()
        // Nothing to say yet: no focus taken.
        assertEquals(emptyList<String>(), hooks.log)
        assertEquals(PlaybackState.Preparing("t"), p.state.value)
        h.push("One.")
        runCurrent()
        assertEquals(listOf("One."), sys.spoken)
        assertEquals(PlaybackState.Speaking("t"), p.state.value)
        // A slow model: the gap keeps focus.
        advanceUntilIdle()
        assertEquals(listOf("acquire"), hooks.log)
        h.push("Two.")
        h.push("Three.")
        h.close()
        advanceUntilIdle()
        assertEquals(listOf("One.", "Two.", "Three."), sys.spoken)
        assertEquals(listOf("acquire", "release"), hooks.log)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun stop_mid_stream_drops_the_rest_and_releases_once() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val hooks = LogHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        val h = p.open(SpeechRequest("t", ""))
        h.push("One.")
        h.push("Two.")
        runCurrent()
        p.stop()
        assertFalse(h.live)
        assertFalse(h.push("Three."))
        sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), sys.spoken)
        assertEquals(listOf("acquire", "release"), hooks.log)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun a_new_open_replaces_the_old_stream() = runTest {
        val sys = FakeSynth("sys")
        val p = player(TtsProvider.SYSTEM to sys)
        val a = p.open(SpeechRequest("a", ""))
        a.push("Old one.")
        advanceUntilIdle()
        val b = p.open(SpeechRequest("b", ""))
        assertFalse(a.push("Old two."))
        b.push("New one.")
        b.close()
        advanceUntilIdle()
        assertEquals(listOf("Old one.", "New one."), sys.spoken)
        assertTrue(!b.live || p.state.value == PlaybackState.Idle)
    }

    @Test fun failure_mid_stream_moves_the_rest_to_system() = runTest {
        val sys = FakeSynth("sys")
        val neural = FakeSynth("neural", failOn = setOf("Two."))
        val p = player(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural)
        val h = p.open(SpeechRequest("t", "", preferred = TtsProvider.NEURAL))
        h.push("One.")
        runCurrent()
        h.push("Two.")
        runCurrent()
        h.push("Three.")
        h.close()
        advanceUntilIdle()
        assertEquals(listOf("One."), neural.spoken)
        assertEquals(listOf("Two.", "Three."), sys.spoken)
    }

    @Test fun cancel_drops_what_is_queued() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val hooks = LogHooks()
        val p = player(TtsProvider.SYSTEM to sys, hooks = hooks)
        val h = p.open(SpeechRequest("t", ""))
        h.push("One.")
        h.push("Two.")
        runCurrent()
        h.cancel()
        sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), sys.spoken)
        assertEquals(listOf("acquire", "release"), hooks.log)
    }

    @Test fun cancel_of_a_replaced_stream_leaves_the_new_one_alone() = runTest {
        val sys = FakeSynth("sys")
        val p = player(TtsProvider.SYSTEM to sys)
        val a = p.open(SpeechRequest("a", ""))
        val b = p.open(SpeechRequest("b", ""))
        a.cancel()
        assertTrue(b.live)
        b.push("Kept.")
        b.close()
        advanceUntilIdle()
        assertEquals(listOf("Kept."), sys.spoken)
    }

    @Test fun retag_renames_the_playing_utterance() = runTest {
        val sys = FakeSynth("sys").apply { hold = CompletableDeferred() }
        val p = player(TtsProvider.SYSTEM to sys)
        val h = p.open(SpeechRequest("turn:1", ""))
        h.push("One.")
        runCurrent()
        h.retag("chat:9")
        assertEquals(PlaybackState.Speaking("chat:9"), p.state.value)
        p.stop("chat:9")
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun closed_with_nothing_pushed_is_idle_without_focus() = runTest {
        val hooks = LogHooks()
        val p = player(TtsProvider.SYSTEM to FakeSynth("sys"), hooks = hooks)
        p.open(SpeechRequest("t", "")).close()
        advanceUntilIdle()
        assertEquals(PlaybackState.Idle, p.state.value)
        assertEquals(emptyList<String>(), hooks.log)
    }
}
