package dev.lattice.edge.tts

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatterboxSpeechTest {

    // ---- settings decode ----

    @Test fun settings_decode_defaults_for_missing_or_blank() {
        val d = ChatterboxSettings.decode(null, null, null, null)
        assertEquals(ChatterboxSettings(), d)
        assertEquals("https://voice.pathofphi.com", d.baseUrl)
        assertEquals("/v1/audio/speech", d.speechPath)
        assertEquals("/health", d.healthPath)
        assertEquals("", d.voiceName)
        assertEquals(d, ChatterboxSettings.decode("  ", "", " / ", "   "))
    }

    @Test fun settings_decode_normalizes() {
        val s = ChatterboxSettings.decode(" https://tts.example/ ", "tts", " /api/health ", "  Emily ")
        assertEquals("https://tts.example", s.baseUrl)
        assertEquals("/tts", s.speechPath)
        assertEquals("/api/health", s.healthPath)
        assertEquals("Emily", s.voiceName)
        assertEquals(ChatterboxSettings.MAX_VOICE_NAME, ChatterboxSettings.normalizeVoice("v".repeat(500)).length)
    }

    // ---- status mapping ----

    @Test fun status_labels() {
        assertEquals(ChatterboxStatus.ONLINE, ChatterboxStatus.of(ChatterboxOnline))
        assertTrue(ChatterboxStatus.ONLINE.ok)
        assertEquals("Offline", ChatterboxStatus.of(ChatterboxFailure.Offline).label)
        assertEquals("Offline (server down)", ChatterboxStatus.of(ChatterboxFailure.Offline).statusLabel)
        assertEquals("Access denied", ChatterboxStatus.of(ChatterboxFailure.AccessRejected).label)
        assertEquals("Unauthorized", ChatterboxStatus.of(ChatterboxFailure.Unauthorized(401)).label)
        assertEquals("Blocked by private mode", ChatterboxStatus.of(ChatterboxFailure.BlockedPrivate).statusLabel)
        assertEquals("Not configured", ChatterboxStatus.of(ChatterboxFailure.NotConfigured).label)
        assertEquals(ChatterboxStatus.ERROR, ChatterboxStatus.of(ChatterboxFailure.HttpError(500)))
        assertFalse(ChatterboxStatus.of(ChatterboxFailure.Timeout).ok)
    }

    @Test fun header_subtitle_mentions_chatterbox_only_when_given() {
        assertEquals("Online", ChatterboxStatus.headerSubtitle(true, null))
        assertEquals("Online · Chatterbox offline", ChatterboxStatus.headerSubtitle(true, ChatterboxStatus.OFFLINE))
        assertEquals("Online · Chatterbox online", ChatterboxStatus.headerSubtitle(true, ChatterboxStatus.ONLINE))
        assertEquals("Offline, on-device engines only", ChatterboxStatus.headerSubtitle(false, null))
        assertTrue(ChatterboxStatus.headerSubtitle(true, ChatterboxStatus.BLOCKED_PRIVATE).endsWith("blocked (private mode)"))
    }

    // ---- chunk -> request mapping ----

    @Test fun pieces_pack_sentences_under_the_limit() {
        assertEquals(emptyList<String>(), SpeechText.pieces("   ", 50))
        assertEquals(listOf("One. Two."), SpeechText.pieces("One.  Two.", 50))
        val text = "First sentence is here. Second one follows. Third ends it."
        val p = SpeechText.pieces(text, 30)
        assertEquals(listOf("First sentence is here.", "Second one follows.", "Third ends it."), p)
        val long = SpeechText.pieces("word ".repeat(100).trim(), 40)
        assertTrue(long.all { it.length <= 40 })
        assertEquals("word ".repeat(100).trim(), long.joinToString(" "))
    }

    private fun audio(bytes: Int = 4) = ChatterboxAudio(PcmAudio(ByteArray(bytes), 24_000, 1))

    private class FakeSink(val playMs: Long = 0) : PcmSink {
        val played = mutableListOf<Int>()
        var stops = 0
        override suspend fun play(audio: PcmAudio) {
            if (playMs > 0) delay(playMs)
            played += audio.pcm.size
        }
        override fun stop() { stops++ }
    }

    @Test fun each_piece_is_one_request_with_the_chatterbox_voice() = runTest {
        val calls = mutableListOf<Pair<String, String>>()
        val sink = FakeSink()
        val synth = ChatterboxSynthesizer(
            synthesize = { t, v -> calls += t to v; audio(t.length * 2) },
            sink = sink,
            voiceName = { "Emily" },
            maxPiece = 25,
        )
        // opts.voice is an on-device voice name and must not reach the server.
        synth.speak("First sentence is here. Second one follows.", SpeechOptions(voice = "en-us-x-local"))
        assertEquals(listOf("First sentence is here." to "Emily", "Second one follows." to "Emily"), calls)
        assertEquals(listOf(46, 38), sink.played)
    }

    @Test fun next_piece_is_fetched_while_the_current_one_plays() = runTest {
        val started = mutableListOf<Long>()
        val sink = FakeSink(playMs = 1_000)
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> started += testScheduler.currentTime; delay(500); audio() },
            sink = sink,
            maxPiece = 10,
        )
        synth.speak("Aaaa. Bbbb. Cccc.", SpeechOptions())
        // Second request starts when the first piece starts playing (t=500), not after it ends.
        assertEquals(listOf(0L, 500L, 1500L), started)
        assertEquals(3, sink.played.size)
    }

    @Test fun failure_is_thrown_typed() = runTest {
        val synth = ChatterboxSynthesizer(synthesize = { _, _ -> ChatterboxFailure.Unauthorized(401) }, sink = FakeSink())
        try {
            synth.speak("Hi.", SpeechOptions())
            fail("expected a failure")
        } catch (e: ChatterboxSpeechException) {
            assertEquals(ChatterboxFailure.Unauthorized(401), e.failure)
            assertFalse("text must not be in the message", e.message!!.contains("Hi."))
        }
    }

    @Test fun no_audio_within_timeout_is_a_timeout_failure() = runTest {
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> delay(60_000); audio() },
            sink = FakeSink(),
            noAudioTimeoutMs = 8_000,
        )
        val start = testScheduler.currentTime
        try {
            synth.speak("Hi.", SpeechOptions())
            fail("expected a timeout")
        } catch (e: ChatterboxSpeechException) {
            assertEquals(ChatterboxFailure.Timeout, e.failure)
        }
        assertEquals(8_000L, testScheduler.currentTime - start)
    }

    @Test fun prepare_skips_a_server_known_to_be_down_but_not_a_wrong_health_path() = runTest {
        fun synth(h: HealthResult) = ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = FakeSink(), precheck = { h })
        synth(ChatterboxOnline).prepare()
        synth(ChatterboxFailure.HttpError(404)).prepare()
        for (f in listOf(ChatterboxFailure.Offline, ChatterboxFailure.BlockedPrivate, ChatterboxFailure.AccessRejected, ChatterboxFailure.NotConfigured)) {
            try {
                synth(f).prepare()
                fail("expected $f to throw")
            } catch (e: ChatterboxSpeechException) {
                assertEquals(f, e.failure)
            }
        }
        val slow = ChatterboxSynthesizer(
            synthesize = { _, _ -> audio() }, sink = FakeSink(),
            precheck = { delay(30_000); ChatterboxOnline }, noAudioTimeoutMs = 8_000,
        )
        try { slow.prepare(); fail("expected a timeout") } catch (e: ChatterboxSpeechException) {
            assertEquals(ChatterboxFailure.Timeout, e.failure)
        }
    }

    @Test fun cancel_stops_the_sink() = runTest {
        val sink = object : PcmSink {
            var stops = 0
            override suspend fun play(audio: PcmAudio) { awaitCancellation() }
            override fun stop() { stops++ }
        }
        val synth = ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = sink)
        val job = launch { synth.speak("Hi.", SpeechOptions()) }
        runCurrent()
        job.cancel()
        advanceUntilIdle()
        assertEquals(1, sink.stops)
        synth.stop()
        assertEquals(2, sink.stops)
    }

    // ---- routing with CHATTERBOX registered ----

    private class SystemSynth : SpeechSynthesizer {
        val spoken = mutableListOf<String>()
        override suspend fun speak(text: String, opts: SpeechOptions) { spoken += text }
        override fun stop() = Unit
    }

    private val scopes = mutableListOf<CoroutineScope>()

    @After fun cancelPlayers() = scopes.forEach { it.cancel() }

    private fun TestScope.player(cb: ChatterboxSynthesizer, sys: SystemSynth): SpeechPlayer {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scopes += scope
        return SpeechPlayer(scope, mapOf(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to cb))
    }

    @Test fun chatterbox_speaks_when_allowed() = runTest {
        val sys = SystemSynth()
        val sink = FakeSink()
        val p = player(ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = sink), sys)
        p.speak(SpeechRequest("m", "Hello there.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, sink.played.size)
        assertEquals(emptyList<String>(), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun private_mode_and_offline_never_call_chatterbox() = runTest {
        for ((priv, online) in listOf(true to true, false to false)) {
            val sys = SystemSynth()
            var calls = 0
            val p = player(ChatterboxSynthesizer(synthesize = { _, _ -> calls++; audio() }, sink = FakeSink(), precheck = { calls++; ChatterboxOnline }), sys)
            p.speak(SpeechRequest("m", "Secret.", preferred = TtsProvider.CHATTERBOX, privateMode = priv, online = online))
            advanceUntilIdle()
            assertEquals(0, calls)
            assertEquals(listOf("Secret."), sys.spoken)
        }
    }

    @Test fun chatterbox_failure_or_timeout_falls_back_to_system() = runTest {
        val failing = listOf<suspend (String, String) -> SynthesisResult>(
            { _, _ -> ChatterboxFailure.Offline },
            { _, _ -> ChatterboxFailure.BadAudio("not WAV") },
            { _, _ -> delay(60_000); audio() },
        )
        for (s in failing) {
            val sys = SystemSynth()
            val p = player(ChatterboxSynthesizer(synthesize = s, sink = FakeSink()), sys)
            p.speak(SpeechRequest("m", "Hello there.", preferred = TtsProvider.CHATTERBOX))
            advanceTimeBy(ChatterboxSynthesizer.NO_AUDIO_TIMEOUT_MS + 1)
            advanceUntilIdle()
            assertEquals(listOf("Hello there."), sys.spoken)
            assertEquals(PlaybackState.Idle, p.state.value)
        }
    }

    @Test fun server_down_at_prepare_falls_back_before_any_request() = runTest {
        val sys = SystemSynth()
        var calls = 0
        val p = player(
            ChatterboxSynthesizer(synthesize = { _, _ -> calls++; audio() }, sink = FakeSink(), precheck = { ChatterboxFailure.Offline }),
            sys,
        )
        p.speak(SpeechRequest("m", "Hello there.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(0, calls)
        assertEquals(listOf("Hello there."), sys.spoken)
    }
}
