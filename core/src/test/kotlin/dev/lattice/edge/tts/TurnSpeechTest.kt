package dev.lattice.edge.tts

import dev.lattice.edge.router.StoredReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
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

/** TurnSpeech (#126): one chat turn read aloud while it streams. */
@OptIn(ExperimentalCoroutinesApi::class)
class TurnSpeechTest {
    private class FakeSynth : SpeechSynthesizer {
        val spoken = mutableListOf<String>()
        var hold: CompletableDeferred<Unit>? = null
        override suspend fun speak(text: String, opts: SpeechOptions) {
            hold?.await()
            spoken += text
        }
        override fun stop() = Unit
    }

    private val scopes = mutableListOf<CoroutineScope>()

    @After fun cancelScopes() = scopes.forEach { it.cancel() }

    private inner class Rig(scope: TestScope, val follow: Boolean = true, val call: Boolean = false) {
        val sys = FakeSynth()
        private val bg = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scope.testScheduler)).also { scopes += it }
        val player = SpeechPlayer(bg, mapOf(TtsProvider.SYSTEM to sys))
        val texts = MutableStateFlow<String?>(null)
        /** The on-device-only flag the next snapshots carry (the flow below pairs it with the text). */
        var onDeviceOnly = false
        var stopped = false
        var opens = 0
        /** How each opened utterance was routed: the flag [TurnSpeech] passed to open. */
        val openedOnDeviceOnly = mutableListOf<Boolean>()
        val atEnd = mutableListOf<Pair<String, String>>()
        val turn = TurnSpeech(
            scope = bg, id = "turn:1", follow = follow,
            texts = texts.map { t -> t?.let { StreamedText(it, onDeviceOnly) } },
            stopped = { stopped },
            inCall = { call },
            open = { id, only -> opens++; openedOnDeviceOnly += only; player.open(SpeechRequest(id, "", onDeviceOnly = only)) },
            readAtEnd = { id, reply -> atEnd += id to reply.text },
        )

        /** What the app's stopAll does: bump the epoch, then stop the player. */
        fun stopAll() {
            stopped = true
            player.stop()
        }
    }

    private fun ok(text: String) = StoredReply(text, null)

    @Test fun sentences_are_read_while_streaming_and_the_rest_at_end() = runTest {
        val r = Rig(this)
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        assertEquals(listOf("The first sentence is here."), r.sys.spoken)
        r.turn.end(ok("The first sentence is here. The second one ends now."), "chat:1")
        advanceUntilIdle()
        assertEquals(listOf("The first sentence is here.", "The second one ends now."), r.sys.spoken)
        assertEquals(1, r.opens)
        assertEquals(PlaybackState.Idle, r.player.state.value)
    }

    @Test fun stop_mid_stream_then_end_says_nothing_more() = runTest {
        val r = Rig(this)
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        r.stopAll()
        r.texts.value = "The first sentence is here. The second one is longer. A third"
        advanceUntilIdle()
        r.turn.end(ok("The first sentence is here. The second one is longer. A third and last."), "chat:1")
        advanceUntilIdle()
        assertEquals(listOf("The first sentence is here."), r.sys.spoken)
        assertEquals(1, r.opens)
        assertEquals(PlaybackState.Idle, r.player.state.value)
    }

    @Test fun an_error_end_drops_what_is_queued() = runTest {
        val r = Rig(this)
        r.sys.hold = CompletableDeferred()
        r.texts.value = "The first sentence is here. The second sentence is here. A third"
        advanceUntilIdle()
        r.turn.end(StoredReply("partial", "Network error"), "chat:1")
        r.sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), r.sys.spoken)
        assertEquals(PlaybackState.Idle, r.player.state.value)
    }

    @Test fun a_restart_reopens_and_reads_the_new_reply_from_its_start() = runTest {
        val r = Rig(this)
        r.texts.value = "Old reply sentence one. Old two"
        advanceUntilIdle()
        assertEquals(listOf("Old reply sentence one."), r.sys.spoken)
        r.texts.value = "New reply sentence one. New two"
        advanceUntilIdle()
        r.turn.end(ok("New reply sentence one. New two is the end."), "chat:1")
        advanceUntilIdle()
        assertEquals(
            listOf("Old reply sentence one.", "New reply sentence one.", "New two is the end."),
            r.sys.spoken,
        )
        assertEquals(2, r.opens)
    }

    @Test fun an_unfollowed_turn_is_read_once_at_end() = runTest {
        val r = Rig(this, follow = false)
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        r.turn.end(ok("The first sentence is here. The second one."), "chat:7")
        advanceUntilIdle()
        assertEquals(emptyList<String>(), r.sys.spoken)
        assertEquals(0, r.opens)
        assertEquals(listOf("chat:7" to "The first sentence is here. The second one."), r.atEnd)
    }

    @Test fun cancel_after_a_throw_is_silent() = runTest {
        val r = Rig(this)
        r.sys.hold = CompletableDeferred()
        r.texts.value = "The first sentence is here. The second sentence is here. A third"
        advanceUntilIdle()
        r.turn.cancel()
        r.texts.value = "The first sentence is here. The second sentence is here. A third one. And more"
        r.sys.hold!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), r.sys.spoken)
        assertEquals(1, r.opens)
        assertEquals(PlaybackState.Idle, r.player.state.value)
    }

    @Test fun a_turn_in_a_call_stays_quiet() = runTest {
        val r = Rig(this, call = true)
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        r.turn.end(ok("The first sentence is here. The second one."), "chat:1")
        advanceUntilIdle()
        assertEquals(emptyList<String>(), r.sys.spoken)
        assertEquals(0, r.opens)
    }

    @Test fun a_stored_reply_shorter_than_the_stream_is_what_is_read() = runTest {
        val r = Rig(this)
        r.texts.value = "The first sentence is here. A dropped tail"
        advanceUntilIdle()
        r.turn.end(ok("The first sentence is here."), "chat:1")
        runCurrent()
        advanceUntilIdle()
        assertEquals(true, "A dropped tail" !in r.sys.spoken)
    }

    // ---- on-device-only routing (Chi's rule: screen and image replies never reach a remote voice) ----

    @Test fun the_flag_of_the_text_that_opens_the_utterance_routes_it() = runTest {
        val open = Rig(this)
        open.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        assertEquals(listOf(false), open.openedOnDeviceOnly)

        val closed = Rig(this).also { it.onDeviceOnly = true }
        closed.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        assertEquals(listOf(true), closed.openedOnDeviceOnly)
    }

    @Test fun a_turn_that_ends_before_any_text_was_seen_is_routed_by_the_stored_reply() = runTest {
        // A fast reply: the collector never ran, so only the stored reply knows. No stale flag is used.
        for (stored in listOf(true, false)) {
            val r = Rig(this)
            r.onDeviceOnly = !stored // what a stale snapshot would say
            r.turn.end(StoredReply("A short answer that ends here.", null, onDeviceOnly = stored), "chat:1")
            advanceUntilIdle()
            assertEquals(listOf("A short answer that ends here."), r.sys.spoken)
            assertEquals(listOf(stored), r.openedOnDeviceOnly)
        }
    }

    @Test fun an_utterance_opened_with_a_remote_voice_allowed_is_redone_on_device_when_the_reply_turns_on_device_only() = runTest {
        val r = Rig(this)
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        assertEquals(listOf(false), r.openedOnDeviceOnly)
        // The same text grows, now flagged on-device only (the engine changed): the first sentence is read again.
        r.onDeviceOnly = true
        r.texts.value = "The first sentence is here. The second one is longer. A third"
        advanceUntilIdle()
        assertEquals(listOf(false, true), r.openedOnDeviceOnly)
        assertEquals(
            listOf("The first sentence is here.", "The first sentence is here.", "The second one is longer."),
            r.sys.spoken,
        )
    }

    @Test fun end_with_an_on_device_only_stored_reply_redoes_a_remote_utterance_on_device() = runTest {
        val r = Rig(this)
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        assertEquals(listOf(false), r.openedOnDeviceOnly)
        r.turn.end(StoredReply("The first sentence is here. The second one ends now.", null, onDeviceOnly = true), "chat:1")
        advanceUntilIdle()
        assertEquals(listOf(false, true), r.openedOnDeviceOnly)
        assertEquals(
            listOf("The first sentence is here.", "The first sentence is here.", "The second one ends now."),
            r.sys.spoken,
        )
    }

    @Test fun an_on_device_utterance_is_never_redone_when_the_reply_stays_on_device_only() = runTest {
        val r = Rig(this).also { it.onDeviceOnly = true }
        r.texts.value = "The first sentence is here. The second"
        advanceUntilIdle()
        r.turn.end(StoredReply("The first sentence is here. The second one ends now.", null, onDeviceOnly = true), "chat:1")
        advanceUntilIdle()
        assertEquals(listOf(true), r.openedOnDeviceOnly)
        assertEquals(listOf("The first sentence is here.", "The second one ends now."), r.sys.spoken)
        assertTrue(r.openedOnDeviceOnly.all { it })
        assertFalse(r.openedOnDeviceOnly.isEmpty())
    }
}
