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
import kotlinx.coroutines.yield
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
        val lasts = mutableListOf<Boolean>()
        var stops = 0
        var finishes = 0
        override suspend fun play(audio: PcmAudio, last: Boolean) {
            if (playMs > 0) delay(playMs)
            played += audio.pcm.size
            lasts += last
        }
        override suspend fun finish() { finishes++ }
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
            clock = { testScheduler.currentTime },
        )
        // opts.voice is an on-device voice name and must not reach the server.
        synth.speak("First sentence is here. Second one follows.", SpeechOptions(voice = "en-us-x-local"))
        assertEquals(listOf("First sentence is here." to "Emily", "Second one follows." to "Emily"), calls)
        assertEquals(listOf(46, 38), sink.played)
        // One output for the chunk: only the last piece drains and releases it.
        assertEquals(listOf(false, true), sink.lasts)
    }

    @Test fun next_piece_is_fetched_while_the_current_one_plays() = runTest {
        val started = mutableListOf<Long>()
        val sink = FakeSink(playMs = 1_000)
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> started += testScheduler.currentTime; delay(500); audio() },
            sink = sink,
            maxPiece = 10,
            clock = { testScheduler.currentTime },
        )
        synth.speak("Aaaa. Bbbb. Cccc.", SpeechOptions())
        // Second request starts when the first piece starts playing (t=500), not after it ends.
        assertEquals(listOf(0L, 500L, 1500L), started)
        assertEquals(3, sink.played.size)
    }

    @Test fun failure_is_thrown_typed() = runTest {
        val synth = ChatterboxSynthesizer(synthesize = { _, _ -> ChatterboxFailure.Unauthorized(401) }, sink = FakeSink(), clock = { testScheduler.currentTime })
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
            clock = { testScheduler.currentTime },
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

    @Test fun health_down_skips_chatterbox_but_a_wrong_health_path_does_not() = runTest {
        fun synth(h: HealthResult) = ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = FakeSink(), precheck = { h }, clock = { testScheduler.currentTime })
        synth(ChatterboxOnline).speak("Hi.", SpeechOptions())
        synth(ChatterboxFailure.HttpError(404)).speak("Hi.", SpeechOptions())
        for (f in listOf(ChatterboxFailure.Offline, ChatterboxFailure.BlockedPrivate, ChatterboxFailure.AccessRejected, ChatterboxFailure.NotConfigured, ChatterboxFailure.Timeout)) {
            try {
                synth(f).speak("Hi.", SpeechOptions())
                fail("expected $f to throw")
            } catch (e: ChatterboxSpeechException) {
                assertEquals(f, e.failure)
                assertEquals("Hi.", e.remaining)
            }
        }
    }

    @Test fun health_runs_alongside_the_first_synthesis_and_its_failure_drops_the_audio() = runTest {
        val sink = FakeSink()
        val started = mutableListOf<Long>()
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> started += testScheduler.currentTime; delay(100); audio() },
            sink = sink,
            precheck = { delay(2_000); ChatterboxFailure.AccessRejected },
            clock = { testScheduler.currentTime },
        )
        val start = testScheduler.currentTime
        try {
            synth.speak("Hi.", SpeechOptions())
            fail("expected access denied")
        } catch (e: ChatterboxSpeechException) {
            assertEquals(ChatterboxFailure.AccessRejected, e.failure)
        }
        assertEquals(listOf(start), started) // not after the probe
        assertEquals(emptyList<Int>(), sink.played)
        assertEquals(2_000L, testScheduler.currentTime - start)
    }

    @Test fun hung_server_falls_back_within_one_shared_deadline() = runTest {
        // Health and synthesis both hang: one 8 s deadline covers both, not 8 s each.
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> awaitCancellation() },
            sink = FakeSink(),
            precheck = { awaitCancellation() },
            noAudioTimeoutMs = 8_000,
            clock = { testScheduler.currentTime },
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

    @Test fun hung_server_second_reply_falls_back_at_once_from_the_cached_probe() = runTest {
        // Mirrors ChatterboxClient.health(): a probe cut off by its own limit is cached as Timeout, and
        // even a cached answer suspends first (settings are read through DataStore before the cache).
        var cached: HealthResult? = null
        var synthCalls = 0
        val sys = SystemSynth()
        val p = player(
            ChatterboxSynthesizer(
                synthesize = { _, _ -> synthCalls++; awaitCancellation() },
                sink = FakeSink(),
                precheck = {
                    yield()
                    cached ?: run {
                        delay(ChatterboxClient.HEALTH_TIMEOUT_MS)
                        ChatterboxFailure.Timeout.also { cached = it }
                    }
                },
                cachedHealth = { cached },
                clock = { testScheduler.currentTime },
            ),
            sys,
        )
        val t0 = testScheduler.currentTime
        p.speak(SpeechRequest("a", "First reply.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("First reply."), sys.spoken)
        assertTrue(testScheduler.currentTime - t0 <= ChatterboxSynthesizer.NO_AUDIO_TIMEOUT_MS)

        val t1 = testScheduler.currentTime
        p.speak(SpeechRequest("b", "Second reply.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("First reply.", "Second reply."), sys.spoken)
        assertEquals(t1, testScheduler.currentTime)
        assertEquals(1, synthCalls) // the cached verdict is known before any request is sent
    }

    @Test fun cached_blocking_verdict_sends_no_request_even_when_the_probe_suspends() = runTest {
        var synthCalls = 0
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> synthCalls++; audio() },
            sink = FakeSink(),
            precheck = { yield(); ChatterboxFailure.Unauthorized(401) },
            cachedHealth = { ChatterboxFailure.Unauthorized(401) },
            clock = { testScheduler.currentTime },
        )
        try {
            synth.speak("Hi there.", SpeechOptions())
            fail("expected a failure")
        } catch (e: ChatterboxSpeechException) {
            assertEquals(ChatterboxFailure.Unauthorized(401), e.failure)
            assertEquals("Hi there.", e.remaining)
        }
        assertEquals(0, synthCalls)
        // A cached wrong health path (HTTP error) does not block speech.
        ChatterboxSynthesizer(
            synthesize = { _, _ -> synthCalls++; audio() },
            sink = FakeSink(),
            cachedHealth = { ChatterboxFailure.HttpError(404) },
            clock = { testScheduler.currentTime },
        ).speak("Hi.", SpeechOptions())
        assertEquals(1, synthCalls)
    }

    @Test fun prepare_fails_fast_on_the_gate_or_a_cached_verdict() = runTest {
        fun synth(gate: ChatterboxFailure?, cached: HealthResult?) = ChatterboxSynthesizer(
            synthesize = { _, _ -> audio() },
            sink = FakeSink(),
            cachedHealth = { cached },
            quickGate = { gate },
            clock = { testScheduler.currentTime },
        )
        synth(null, null).prepare()
        synth(null, ChatterboxOnline).prepare()
        for ((gate, cached) in listOf<Pair<ChatterboxFailure?, HealthResult?>>(
            ChatterboxFailure.BlockedPrivate to ChatterboxOnline,
            ChatterboxFailure.Offline to null,
            null to ChatterboxFailure.Timeout,
        )) {
            try {
                synth(gate, cached).prepare()
                fail("expected prepare to fail")
            } catch (e: ChatterboxSpeechException) {
                assertEquals(gate ?: cached, e.failure)
                assertEquals(null, e.remaining)
            }
        }
    }

    @Test fun sink_failure_on_a_later_piece_carries_only_the_unplayed_text() = runTest {
        var plays = 0
        val sink = object : PcmSink {
            var finishes = 0
            override suspend fun play(audio: PcmAudio, last: Boolean) {
                if (plays++ == 1) throw IllegalStateException("Audio write failed (-6)")
            }
            override suspend fun finish() { finishes++ }
            override fun stop() = Unit
        }
        val synth = ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = sink, maxPiece = 10, clock = { testScheduler.currentTime })
        try {
            synth.speak("Aaaa. Bbbb. Cccc.", SpeechOptions())
            fail("expected a failure")
        } catch (e: ChatterboxSpeechException) {
            assertEquals("Bbbb. Cccc.", e.remaining)
            assertTrue(e.cause is IllegalStateException)
        }
        assertEquals(1, sink.finishes)
    }

    @Test fun failure_after_a_played_piece_carries_only_the_unplayed_text() = runTest {
        val sink = FakeSink()
        var n = 0
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> if (n++ == 0) audio() else ChatterboxFailure.Offline },
            sink = sink,
            maxPiece = 10,
            clock = { testScheduler.currentTime },
        )
        try {
            synth.speak("Aaaa. Bbbb. Cccc.", SpeechOptions())
            fail("expected a failure")
        } catch (e: ChatterboxSpeechException) {
            assertEquals(ChatterboxFailure.Offline, e.failure)
            assertEquals("Bbbb. Cccc.", e.remaining)
            assertFalse(e.message!!.contains("Bbbb"))
        }
        assertEquals(1, sink.played.size)
        assertEquals(1, sink.finishes) // the played piece is let out before the fallback
    }

    @Test fun cancel_stops_the_sink() = runTest {
        val sink = object : PcmSink {
            var stops = 0
            override suspend fun play(audio: PcmAudio, last: Boolean) { awaitCancellation() }
            override fun stop() { stops++ }
        }
        val synth = ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = sink, clock = { testScheduler.currentTime })
        val job = launch { synth.speak("Hi.", SpeechOptions()) }
        runCurrent()
        job.cancel()
        advanceUntilIdle()
        assertEquals(1, sink.stops)
        synth.stop()
        assertEquals(2, sink.stops)
    }

    // ---- no-audio deadline for later pieces (counts from when buffered audio runs out) ----

    /** [ms] of 24 kHz mono 16-bit audio. */
    private fun audioMs(ms: Int) = ChatterboxAudio(PcmAudio(ByteArray(48 * ms), 24_000, 1))

    @Test fun later_piece_slower_than_8s_but_within_buffered_audio_plus_8s_does_not_fall_back() = runTest {
        // The sink returns at once while the 5 s first piece is still buffered (play(last=false)).
        val sink = FakeSink()
        val events = mutableListOf<RemoteSpeechOutcome>()
        var n = 0
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> if (n++ == 0) { delay(100); audioMs(5_000) } else { delay(12_000); audio() } },
            sink = sink,
            maxPiece = 10,
            clock = { testScheduler.currentTime },
            report = { events += it },
        )
        // Piece 2 arrives 12 s after piece 1 was written: 7 s after the speaker went quiet.
        synth.speak("Aaaa. Bbbb.", SpeechOptions())
        assertEquals(listOf(240_000, 4), sink.played)
        assertEquals(listOf<RemoteSpeechOutcome>(RemoteSpeechOutcome.FirstAudio(TtsProvider.CHATTERBOX, 100)), events)
    }

    @Test fun later_piece_after_8s_of_real_silence_falls_back() = runTest {
        for ((firstMs, secondDelay, waited) in listOf(Triple(5_000, 14_000L, 13_000L), Triple(0, 9_000L, 8_000L))) {
            val sink = FakeSink()
            val events = mutableListOf<RemoteSpeechOutcome>()
            var n = 0
            val synth = ChatterboxSynthesizer(
                synthesize = { _, _ -> if (n++ == 0) { delay(100); audioMs(firstMs) } else { delay(secondDelay); audio() } },
                sink = sink,
                maxPiece = 10,
                clock = { testScheduler.currentTime },
                report = { events += it },
            )
            val start = testScheduler.currentTime
            try {
                synth.speak("Aaaa. Bbbb.", SpeechOptions())
                fail("expected a timeout")
            } catch (e: ChatterboxSpeechException) {
                assertEquals(ChatterboxFailure.Timeout, e.failure)
                assertEquals("Bbbb.", e.remaining)
            }
            // Buffered audio (5 s, or none) plus 8 s of silence after the first piece was written at t=100.
            assertEquals(100 + waited, testScheduler.currentTime - start)
            assertEquals(
                RemoteSpeechOutcome.FellBack(TtsProvider.CHATTERBOX, "Timed out", SpeechPhase.LATER_PIECE, 5, waited),
                events.last(),
            )
        }
    }

    // ---- diagnostics ----

    @Test fun success_reports_first_audio_latency() = runTest {
        val events = mutableListOf<RemoteSpeechOutcome>()
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> delay(2_100); audio() },
            sink = FakeSink(),
            clock = { testScheduler.currentTime },
            report = { events += it },
        )
        synth.speak("Hello there.", SpeechOptions())
        assertEquals(listOf<RemoteSpeechOutcome>(RemoteSpeechOutcome.FirstAudio(TtsProvider.CHATTERBOX, 2_100)), events)
        assertEquals("Chatterbox, first audio 2.1 s", events.single().summary())
        assertEquals("tts_first_audio", events.single().debugKind)
        assertEquals(2_100L, events.single().durationMs)
    }

    @Test fun fallback_reports_label_phase_length_and_elapsed_but_no_text() = runTest {
        val text = "Secret plans for Tuesday."
        val events = mutableListOf<RemoteSpeechOutcome>()
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> delay(300); ChatterboxFailure.HttpError(422) },
            sink = FakeSink(),
            voiceName = { "Emily" },
            clock = { testScheduler.currentTime },
            report = { events += it },
        )
        try {
            synth.speak(text, SpeechOptions())
            fail("expected a failure")
        } catch (e: ChatterboxSpeechException) {
            assertEquals(text, e.remaining)
        }
        val ev = events.single() as RemoteSpeechOutcome.FellBack
        assertEquals("Server error (HTTP 422)", ev.reason)
        assertEquals(SpeechPhase.FIRST_PIECE, ev.phase)
        assertEquals(text.length, ev.pieceChars)
        assertEquals(300L, ev.elapsedMs)
        assertEquals("tts_fallback", ev.debugKind)
        assertEquals("Fell back: Server error (HTTP 422) on a 25-char first piece after 0.3 s", ev.summary())
        for (out in listOf(ev.toString(), ev.summary(), ev.debugDetail)) {
            assertFalse(out, out.contains("Secret") || out.contains("Tuesday") || out.contains("Emily"))
        }
    }

    @Test fun first_piece_play_failure_reports_only_the_fallback() = runTest {
        val events = mutableListOf<RemoteSpeechOutcome>()
        val sink = object : PcmSink {
            override suspend fun play(audio: PcmAudio, last: Boolean) {
                throw IllegalStateException("Audio write failed (-6)")
            }
            override fun stop() = Unit
        }
        val synth = ChatterboxSynthesizer(
            synthesize = { _, _ -> delay(1_200); audio() },
            sink = sink,
            maxPiece = 10,
            clock = { testScheduler.currentTime },
            report = { events += it },
        )
        try {
            synth.speak("Aaaa. Bbbb.", SpeechOptions())
            fail("expected a failure")
        } catch (e: ChatterboxSpeechException) {
            assertEquals("Aaaa. Bbbb.", e.remaining)
        }
        // No tts_first_audio: the audio never reached the speaker, so only the fallback is logged.
        val fb = events.single() as RemoteSpeechOutcome.FellBack
        assertEquals(SpeechPhase.FIRST_PIECE, fb.phase)
        assertEquals("Bad audio (playback failed)", fb.reason)
        assertEquals(5, fb.pieceChars)
    }

    @Test fun first_piece_timeout_and_prepare_failures_are_reported() = runTest {
        val events = mutableListOf<RemoteSpeechOutcome>()
        ChatterboxSynthesizer(
            synthesize = { _, _ -> awaitCancellation() },
            sink = FakeSink(),
            clock = { testScheduler.currentTime },
            report = { events += it },
        ).let { synth ->
            try {
                synth.speak("Hi.", SpeechOptions())
                fail("expected a timeout")
            } catch (e: ChatterboxSpeechException) {
                assertEquals(ChatterboxFailure.Timeout, e.failure)
            }
        }
        assertEquals("Fell back: Timed out on a 3-char first piece after 8.0 s", events.last().summary())
        assertEquals(8_000L, events.last().durationMs)

        ChatterboxSynthesizer(
            synthesize = { _, _ -> audio() },
            sink = FakeSink(),
            quickGate = { ChatterboxFailure.BlockedPrivate },
            report = { events += it },
            clock = { testScheduler.currentTime },
        ).let { synth ->
            try {
                synth.prepare()
                fail("expected prepare to fail")
            } catch (e: ChatterboxSpeechException) {
                assertEquals(ChatterboxFailure.BlockedPrivate, e.failure)
            }
        }
        assertEquals(
            RemoteSpeechOutcome.FellBack(TtsProvider.CHATTERBOX, "Blocked by private mode", SpeechPhase.PREPARE, null, 0),
            events.last(),
        )
        assertEquals("Fell back: Blocked by private mode before speaking", events.last().summary())
    }

    @Test fun later_piece_failure_is_reported_through_the_player_and_the_rest_goes_to_the_system_voice() = runTest {
        val sys = SystemSynth()
        val events = mutableListOf<RemoteSpeechOutcome>()
        var n = 0
        val p = player(
            ChatterboxSynthesizer(
                synthesize = { _, _ -> if (n++ == 0) audio() else ChatterboxFailure.Unauthorized(401) },
                sink = FakeSink(),
                maxPiece = 10,
                clock = { testScheduler.currentTime },
                report = { events += it },
            ),
            sys,
        )
        p.speak(SpeechRequest("m", "Aaaa. Bbbb. Cccc.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(listOf("Bbbb. Cccc."), sys.spoken)
        val fb = events.last() as RemoteSpeechOutcome.FellBack
        assertEquals("Unauthorized (HTTP 401)", fb.reason)
        assertEquals(SpeechPhase.LATER_PIECE, fb.phase)
        assertEquals(5, fb.pieceChars)
    }

    // ---- routing with CHATTERBOX registered ----

    private class SystemSynth : SpeechSynthesizer {
        val spoken = mutableListOf<String>()
        override suspend fun speak(text: String, opts: SpeechOptions) { spoken += text }
        override fun stop() = Unit
    }

    private val scopes = mutableListOf<CoroutineScope>()

    @After fun cancelPlayers() = scopes.forEach { it.cancel() }

    private fun TestScope.player(
        cb: ChatterboxSynthesizer,
        sys: SystemSynth,
        hooks: PlaybackHooks = PlaybackHooks.None,
    ): SpeechPlayer {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scopes += scope
        return SpeechPlayer(scope, mapOf(TtsProvider.SYSTEM to sys, TtsProvider.CHATTERBOX to cb), hooks)
    }

    @Test fun chatterbox_speaks_when_allowed() = runTest {
        val sys = SystemSynth()
        val sink = FakeSink()
        val p = player(ChatterboxSynthesizer(synthesize = { _, _ -> audio() }, sink = sink, clock = { testScheduler.currentTime }), sys)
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
            val p = player(ChatterboxSynthesizer(synthesize = { _, _ -> calls++; audio() }, sink = FakeSink(), precheck = { calls++; ChatterboxOnline }, clock = { testScheduler.currentTime }), sys)
            p.speak(SpeechRequest("m", "Secret.", preferred = TtsProvider.CHATTERBOX, privateMode = priv, online = online))
            advanceUntilIdle()
            assertEquals(0, calls)
            assertEquals(listOf("Secret."), sys.spoken)
        }
    }

    @Test fun an_on_device_only_reply_never_calls_chatterbox() = runTest {
        // Chi's rule: a reply to a screen or image turn stays on the phone. The server is not asked for
        // audio, not even a health probe, although the phone is online and private mode is off.
        val sys = SystemSynth()
        var calls = 0
        val p = player(ChatterboxSynthesizer(synthesize = { _, _ -> calls++; audio() }, sink = FakeSink(), precheck = { calls++; ChatterboxOnline }, clock = { testScheduler.currentTime }), sys)
        p.speak(SpeechRequest("m", "Text from the screen.", preferred = TtsProvider.CHATTERBOX, privateMode = false, online = true, onDeviceOnly = true))
        advanceUntilIdle()
        assertEquals(0, calls)
        assertEquals(listOf("Text from the screen."), sys.spoken)
        // The same text, not marked, does go to the server.
        val sink = FakeSink()
        val q = player(ChatterboxSynthesizer(synthesize = { _, _ -> calls++; audio() }, sink = sink, clock = { testScheduler.currentTime }), sys)
        q.speak(SpeechRequest("n", "Plain chat reply.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, sink.played.size)
    }

    @Test fun chatterbox_failure_or_timeout_falls_back_to_system() = runTest {
        val failing = listOf<suspend (String, String) -> SynthesisResult>(
            { _, _ -> ChatterboxFailure.Offline },
            { _, _ -> ChatterboxFailure.BadAudio("not WAV") },
            { _, _ -> delay(60_000); audio() },
        )
        for (s in failing) {
            val sys = SystemSynth()
            val p = player(ChatterboxSynthesizer(synthesize = s, sink = FakeSink(), clock = { testScheduler.currentTime }), sys)
            p.speak(SpeechRequest("m", "Hello there.", preferred = TtsProvider.CHATTERBOX))
            advanceTimeBy(ChatterboxSynthesizer.NO_AUDIO_TIMEOUT_MS + 1)
            advanceUntilIdle()
            assertEquals(listOf("Hello there."), sys.spoken)
            assertEquals(PlaybackState.Idle, p.state.value)
        }
    }

    @Test fun second_piece_failure_hands_only_the_rest_to_the_system_voice() = runTest {
        val sys = SystemSynth()
        val sink = FakeSink()
        var n = 0
        val p = player(
            ChatterboxSynthesizer(
                synthesize = { _, _ -> if (n++ == 0) audio() else ChatterboxFailure.Offline },
                sink = sink,
                maxPiece = 10,
                clock = { testScheduler.currentTime },
            ),
            sys,
        )
        p.speak(SpeechRequest("m", "Aaaa. Bbbb. Cccc.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, sink.played.size)
        assertEquals(listOf("Bbbb. Cccc."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun the_unplayed_tail_survives_a_second_fallback_hop() = runTest {
        // Chatterbox says the first piece, then fails; the neural voice cannot start. The system voice must
        // get only what Chatterbox did not play, not the whole chunk again.
        val sys = SystemSynth()
        val sink = FakeSink()
        var n = 0
        val cb = ChatterboxSynthesizer(
            synthesize = { _, _ -> if (n++ == 0) audio() else ChatterboxFailure.Offline },
            sink = sink,
            maxPiece = 10,
            clock = { testScheduler.currentTime },
        )
        val neural = object : SpeechSynthesizer {
            override suspend fun prepare() { error("neural voice not ready") }
            override suspend fun speak(text: String, opts: SpeechOptions) { error("never reached") }
            override fun stop() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scopes += scope
        val p = SpeechPlayer(scope, mapOf(TtsProvider.SYSTEM to sys, TtsProvider.NEURAL to neural, TtsProvider.CHATTERBOX to cb))
        p.speak(SpeechRequest("m", "Aaaa. Bbbb. Cccc.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(1, sink.played.size)
        assertEquals(listOf("Bbbb. Cccc."), sys.spoken)
        assertEquals(PlaybackState.Idle, p.state.value)
    }

    @Test fun server_known_down_falls_back_before_any_request() = runTest {
        val sys = SystemSynth()
        var calls = 0
        val p = player(
            ChatterboxSynthesizer(synthesize = { _, _ -> calls++; audio() }, sink = FakeSink(), precheck = { ChatterboxFailure.Offline }, clock = { testScheduler.currentTime }),
            sys,
        )
        p.speak(SpeechRequest("m", "Hello there.", preferred = TtsProvider.CHATTERBOX))
        advanceUntilIdle()
        assertEquals(0, calls)
        assertEquals(listOf("Hello there."), sys.spoken)
    }

    @Test fun blocked_chatterbox_falls_back_before_focus_is_taken() = runTest {
        val sys = SystemSynth()
        var calls = 0
        val requestsAtFocus = mutableListOf<Int>()
        val hooks = object : PlaybackHooks {
            override fun acquire(): Boolean { requestsAtFocus += calls; return true }
            override fun release() = Unit
        }
        for (gate in listOf<ChatterboxFailure?>(ChatterboxFailure.BlockedPrivate, null)) {
            val p = player(
                ChatterboxSynthesizer(
                    synthesize = { _, _ -> calls++; audio() },
                    sink = FakeSink(),
                    precheck = { calls++; yield(); ChatterboxFailure.Offline },
                    cachedHealth = { if (gate == null) ChatterboxFailure.Offline else null },
                    quickGate = { gate },
                    clock = { testScheduler.currentTime },
                ),
                sys,
                hooks,
            )
            p.speak(SpeechRequest("m", "Hello there.", preferred = TtsProvider.CHATTERBOX))
            advanceUntilIdle()
        }
        assertEquals(0, calls)
        assertEquals(listOf(0, 0), requestsAtFocus)
        assertEquals(listOf("Hello there.", "Hello there."), sys.spoken)
    }
}
