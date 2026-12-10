package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class NeuralSpeechTest {
    private val dir: File = Files.createTempDirectory("neural-tts").toFile()

    @After fun cleanUp() { dir.deleteRecursively() }

    /** A sparse model file of [bytes] (default: just big enough). */
    private fun model(m: NeuralTtsModel, bytes: Long = NeuralTtsModels.MIN_BYTES): File =
        File(dir, m.fileName).also { f -> RandomAccessFile(f, "rw").use { it.setLength(bytes) } }

    private class FakeEngine(val load: NeuralLoad, val rate: Float, val chunks: (FakeEngine) -> Flow<NeuralChunk>) : NeuralEngine {
        @Volatile var cancels = 0
        @Volatile var closed = false
        val cancelled = CompletableDeferred<Unit>()
        val texts = mutableListOf<String>()
        override fun synthesize(text: String): Flow<NeuralChunk> { texts += text; return chunks(this) }
        override fun cancel() { cancels++; cancelled.complete(Unit) }
        override fun close() { closed = true }
    }

    private class FakeSink : PcmSink {
        val played = mutableListOf<PcmAudio>()
        val lasts = mutableListOf<Boolean>()
        var begins = 0
        var finishes = 0
        var stops = 0
        override fun begin() { begins++ }
        override suspend fun play(audio: PcmAudio, last: Boolean) { played += audio; lasts += last }
        override suspend fun finish() { finishes++ }
        override fun stop() { stops++ }
    }

    /** Opens engines with [fail] deciding which load steps throw; records every attempt. */
    private class Opener(
        val fail: (NeuralLoad) -> Throwable? = { null },
        val chunks: (FakeEngine) -> Flow<NeuralChunk> = { flow { emit(NeuralChunk(floatArrayOf(0f, 1f), 24_000)) } },
        /** Runs at the start of each create, on the loading thread (a slow native load). */
        val before: (NeuralLoad) -> Unit = {},
    ) {
        val attempts: MutableList<NeuralLoad> = java.util.Collections.synchronizedList(mutableListOf())
        val engines: MutableList<FakeEngine> = java.util.Collections.synchronizedList(mutableListOf())
        fun open(load: NeuralLoad, rate: Float): NeuralEngine {
            attempts += load
            before(load)
            fail(load)?.let { throw it }
            return FakeEngine(load, rate, chunks).also { engines += it }
        }
    }

    private fun TestScope.synth(opener: Opener, sink: PcmSink = FakeSink(), rate: Float = 1f) = NeuralSynthesizer(
        sink = sink, ttsDir = { dir }, open = opener::open, rate = { rate }, io = StandardTestDispatcher(testScheduler),
    )

    // Pcm16

    @Test fun pcm16_scales_clamps_and_is_little_endian() {
        val out = Pcm16.fromFloat(floatArrayOf(0f, 1f, -1f, 2f, -3f, Float.NaN, 0.5f))
        val shorts = (out.indices step 2).map { ((out[it + 1].toInt() shl 8) or (out[it].toInt() and 0xFF)).toShort() }
        assertEquals(listOf<Short>(0, 32767, -32767, 32767, -32767, 0, 16384), shorts)
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0x7F), Pcm16.fromFloat(floatArrayOf(1f)))
        assertEquals(0, Pcm16.fromFloat(FloatArray(0)).size)
    }

    // Model files (D2)

    @Test fun bundle_names_match_exactly_ignoring_case_and_path() {
        assertEquals(NeuralTtsModel.KOKORO_GPU, NeuralTtsModels.bundleFor("kokoro_int8_gpu_fp16.litertlm"))
        assertEquals(NeuralTtsModel.PHONON, NeuralTtsModels.bundleFor("/sdcard/Download/PHONON_INT8.litertlm"))
        assertNull(NeuralTtsModels.bundleFor("gemma-3n-E2B-it-int4.litertlm"))
        assertNull(NeuralTtsModels.bundleFor("kokoro_int8_gpu_fp16 (1).litertlm"))
        assertNull(NeuralTtsModels.bundleFor(null))
    }

    @Test fun kokoro_is_tried_on_gpu_then_cpu_before_phonon() {
        val k = model(NeuralTtsModel.KOKORO_GPU)
        val p = model(NeuralTtsModel.PHONON)
        val present = NeuralTtsModels.present(dir)
        assertEquals(listOf(NeuralTtsModel.KOKORO_GPU to k, NeuralTtsModel.PHONON to p), present)
        assertEquals(
            listOf(
                NeuralLoad(NeuralTtsModel.KOKORO_GPU, k, NeuralDelegate.GPU),
                NeuralLoad(NeuralTtsModel.KOKORO_GPU, k, NeuralDelegate.CPU),
                NeuralLoad(NeuralTtsModel.PHONON, p, NeuralDelegate.CPU),
            ),
            NeuralTtsModels.plan(present),
        )
    }

    @Test fun truncated_files_and_other_names_are_not_models() {
        model(NeuralTtsModel.KOKORO_GPU, bytes = 10)
        File(dir, "gemma.litertlm").writeText("x")
        assertTrue(NeuralTtsModels.present(dir).isEmpty())
        assertTrue(NeuralTtsModels.present(File(dir, "missing")).isEmpty())
    }

    @Test fun import_check_rejects_small_files_and_error_pages() {
        assertTrue(NeuralTtsModels.invalidReason(10, 'L'.code)!!.contains("truncated"))
        assertTrue(NeuralTtsModels.invalidReason(5_000_000, '<'.code)!!.contains("HTML"))
        assertTrue(NeuralTtsModels.invalidReason(5_000_000, '{'.code)!!.contains("HTML"))
        assertNull(NeuralTtsModels.invalidReason(5_000_000, 'L'.code))
        assertEquals("Model file not found", NeuralTtsModels.validate(File(dir, "none")))
    }

    // Availability and fallback (D3)

    @Test fun no_model_is_unavailable_and_prepare_fails() = runTest {
        val s = synth(Opener())
        assertFalse(s.available())
        try {
            s.prepare()
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertEquals(NeuralStatus.Missing, s.status.value)
        }
    }

    @Test fun gpu_create_failure_falls_back_to_cpu() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        val opener = Opener(fail = { if (it.delegate == NeuralDelegate.GPU) IllegalStateException("no GPU") else null })
        val s = synth(opener)
        assertTrue(s.available())
        s.prepare()
        assertEquals(listOf(NeuralDelegate.GPU, NeuralDelegate.CPU), opener.attempts.map { it.delegate })
        assertEquals(NeuralDelegate.CPU, (s.status.value as NeuralStatus.Ready).load.delegate)
        s.prepare()
        assertEquals("a loaded engine is kept", 2, opener.attempts.size)
    }

    @Test fun kokoro_failing_everywhere_falls_back_to_phonon() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        model(NeuralTtsModel.PHONON)
        val opener = Opener(fail = { if (it.model == NeuralTtsModel.KOKORO_GPU) RuntimeException("bad") else null })
        val s = synth(opener)
        s.prepare()
        assertEquals(NeuralTtsModel.PHONON, (s.status.value as NeuralStatus.Ready).load.model)
    }

    @Test fun a_load_error_makes_it_unavailable_until_the_files_change() = runTest {
        val f = model(NeuralTtsModel.PHONON)
        val opener = Opener(fail = { UnsatisfiedLinkError("no libmediapipe_tasks_audio_jni") })
        val s = synth(opener)
        try {
            s.prepare()
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertTrue(e.cause is UnsatisfiedLinkError)
        }
        assertFalse(s.available())
        assertTrue(s.status.value is NeuralStatus.Failed)
        try {
            s.prepare()
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertEquals("not retried while the same file failed", 1, opener.attempts.size)
        }
        // A re-import gives the file a new time stamp.
        assertTrue(f.setLastModified(f.lastModified() + 10_000))
        assertTrue(s.available())
    }

    // Speaking

    @Test fun speech_streams_pcm_into_one_output_then_finishes() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = {
            flow {
                emit(NeuralChunk(floatArrayOf(0.5f, -0.5f), 24_000))
                emit(NeuralChunk(FloatArray(0), 24_000))
                emit(NeuralChunk(floatArrayOf(1f), 24_000))
            }
        })
        val sink = FakeSink()
        val s = synth(opener, sink)
        s.prepare()
        s.speak("Hello there.", SpeechOptions(voice = "en-us-x-sfg-local"))
        assertEquals(listOf("Hello there."), opener.engines.single().texts)
        assertEquals(listOf(4, 2), sink.played.map { it.pcm.size })
        assertTrue(sink.played.all { it.sampleRate == 24_000 && it.channels == 1 })
        assertEquals(listOf(false, false), sink.lasts)
        assertEquals(1, sink.begins)
        assertEquals(1, sink.finishes)
        assertEquals(0, sink.stops)
    }

    @Test fun a_synthesis_error_falls_back_and_marks_it_unavailable() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { flow { emit(NeuralChunk(floatArrayOf(0f), 24_000)); throw IllegalStateException("native") } })
        val sink = FakeSink()
        val s = synth(opener, sink)
        try {
            s.speak("Hi.", SpeechOptions())
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertTrue(e.cause is IllegalStateException)
        }
        assertTrue(opener.engines.single().closed)
        assertEquals(1, sink.stops)
        assertFalse(s.available())
    }

    @Test fun a_new_speaking_rate_reloads_the_engine() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener()
        val s = synth(opener)
        s.speak("One.", SpeechOptions(rate = 1f))
        s.speak("Two.", SpeechOptions(rate = 1.5f))
        assertEquals(listOf(1f, 1.5f), opener.engines.map { it.rate })
        assertTrue(opener.engines[0].closed)
        assertFalse(opener.engines[1].closed)
    }

    @Test fun refresh_reports_the_model_without_loading_it() = runTest {
        val opener = Opener()
        val s = synth(opener)
        s.refresh()
        assertEquals(NeuralStatus.Missing, s.status.value)
        model(NeuralTtsModel.KOKORO_GPU)
        s.refresh()
        assertEquals(NeuralStatus.NotLoaded(NeuralTtsModel.KOKORO_GPU), s.status.value)
        assertTrue(opener.attempts.isEmpty())
    }

    @Test fun release_closes_and_the_next_use_loads_again() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener()
        val s = synth(opener)
        s.prepare()
        s.release()
        assertTrue(opener.engines.single().closed)
        assertEquals(NeuralStatus.NotLoaded(NeuralTtsModel.PHONON), s.status.value)
        s.prepare()
        assertEquals(2, opener.engines.size)
    }

    @Test fun cancelling_stops_the_engine_and_the_output() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { flow { awaitCancellation() } })
        val sink = FakeSink()
        val s = synth(opener, sink)
        val job = launch { s.speak("Long reply.", SpeechOptions()) }
        runCurrent()
        advanceUntilIdle()
        s.stop()
        job.cancel()
        advanceUntilIdle()
        val e = opener.engines.single()
        assertTrue(e.cancels >= 2)
        assertTrue(sink.stops >= 2)
        assertTrue("a cancel is not a failure", s.available())
    }

    @Test fun a_cancel_during_a_slow_load_keeps_the_engine_and_is_not_a_failure() = runBlocking {
        model(NeuralTtsModel.KOKORO_GPU)
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val opener = Opener(before = { started.countDown(); proceed.await(5, TimeUnit.SECONDS) })
        val s = NeuralSynthesizer(sink = FakeSink(), ttsDir = { dir }, open = opener::open, io = Dispatchers.IO)
        val job = launch(Dispatchers.Default) { s.prepare() }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancel()
        proceed.countDown()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals("no further step is loaded after a cancel", 1, opener.attempts.size)
        val e = opener.engines.single()
        assertFalse("the created engine is kept, not leaked", e.closed)
        assertTrue(s.status.value is NeuralStatus.Ready)
        assertTrue(s.available())
        s.prepare()
        assertEquals("the kept engine is used", 1, opener.attempts.size)
        s.release()
        assertTrue(e.closed)
    }

    @Test fun a_read_that_throws_after_stop_is_not_a_failure() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { e ->
            flow {
                emit(NeuralChunk(floatArrayOf(0f), 24_000))
                e.cancelled.await()
                throw IllegalStateException("read after cancel")
            }
        })
        val sink = FakeSink()
        val s = synth(opener, sink)
        var thrown: Throwable? = null
        val job = launch { try { s.speak("Long reply.", SpeechOptions()) } catch (t: Throwable) { thrown = t; throw t } }
        advanceUntilIdle()
        s.stop()
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertTrue("a stop ends speech as a cancel: $thrown", thrown is CancellationException)
        assertTrue(s.available())
        assertTrue(s.status.value is NeuralStatus.Ready)
        assertFalse("the engine is kept", opener.engines.single().closed)
    }

    @Test fun a_gpu_engine_that_fails_on_first_synthesis_moves_to_the_cpu() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        val opener = Opener(chunks = { e ->
            if (e.load.delegate == NeuralDelegate.GPU) flow { throw IllegalStateException("gpu kernel") }
            else flow { emit(NeuralChunk(floatArrayOf(0.5f), 24_000)) }
        })
        val sink = FakeSink()
        val s = synth(opener, sink)
        s.speak("Hi.", SpeechOptions())
        assertEquals(listOf(NeuralDelegate.GPU, NeuralDelegate.CPU), opener.attempts.map { it.delegate })
        assertTrue(opener.engines[0].closed)
        assertEquals(listOf("Hi."), opener.engines[1].texts)
        assertEquals(1, sink.played.size)
        assertEquals(NeuralDelegate.CPU, (s.status.value as NeuralStatus.Ready).load.delegate)
        assertTrue(s.available())
        s.speak("Again.", SpeechOptions())
        assertEquals("the CPU engine is kept", 2, opener.attempts.size)
    }

    @Test fun every_step_failing_on_first_synthesis_fails_only_at_the_end() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { flow { throw IllegalStateException("bad") } })
        val s = synth(opener)
        try {
            s.speak("Hi.", SpeechOptions())
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertNull("nothing was heard, so the whole chunk goes on", e.remaining)
        }
        assertEquals(
            listOf(NeuralDelegate.GPU to NeuralTtsModel.KOKORO_GPU, NeuralDelegate.CPU to NeuralTtsModel.KOKORO_GPU, NeuralDelegate.CPU to NeuralTtsModel.PHONON),
            opener.attempts.map { it.delegate to it.model },
        )
        assertTrue(opener.engines.all { it.closed })
        assertFalse(s.available())
        assertTrue(s.status.value is NeuralStatus.Failed)
    }

    @Test fun a_failure_after_some_words_hands_on_only_the_rest() = runTest {
        model(NeuralTtsModel.PHONON)
        val text = "Hello there, friend. Bye now."
        val opener = Opener(chunks = {
            flow {
                emit(NeuralChunk(floatArrayOf(0f), 24_000, spokenTo = NeuralText.wordEnd(text, "there", 6)))
                // flowOn drops a piece still buffered when the read fails, so let this one play first.
                delay(10)
                throw IllegalStateException("native")
            }
        })
        val sink = FakeSink()
        val s = synth(opener, sink)
        try {
            s.speak(text, SpeechOptions())
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertEquals("friend. Bye now.", e.remaining)
        }
        assertEquals("the heard part plays out", 1, sink.finishes)
        assertEquals(0, sink.stops)
    }

    @Test fun word_ends_and_unspoken_rest() {
        val t = "Hello there, friend."
        assertEquals(5, NeuralText.wordEnd(t, "hello", 0))
        assertNull("a word not at its place is not trusted", NeuralText.wordEnd(t, "friend", 0))
        assertNull(NeuralText.wordEnd(t, "", 0))
        assertNull(NeuralText.wordEnd(t, "x", 99))
        assertEquals("there, friend.", NeuralText.unspokenAfter(t, 5))
        assertEquals("friend.", NeuralText.unspokenAfter(t, 11))
        assertEquals("", NeuralText.unspokenAfter(t, 19))
        assertEquals("", NeuralText.unspokenAfter(t, t.length))
        assertNull(NeuralText.unspokenAfter(t, 0))
        assertNull(NeuralText.unspokenAfter(t, t.length + 1))
    }

    @Test fun the_rest_starts_right_after_the_last_heard_word() {
        val t = "A state-of-the-art design."
        val end = NeuralText.wordEnd(t, "state", 2)!!
        assertEquals(7, end)
        assertEquals("of-the-art design.", NeuralText.unspokenAfter(t, end))
        assertEquals("design.", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "art", 15)!!))
    }

    @Test fun text_with_no_spaces_keeps_its_unheard_rest() {
        val t = "你好世界。今天很好。"
        assertEquals("世界。今天很好。", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "你好", 0)!!))
        assertEquals("今天很好。", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "世界", 2)!!))
        assertEquals("only punctuation is left", "", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "很好", 7)!!))
    }

    @Test fun untrusted_offsets_and_surrogate_pairs_are_never_cut() {
        val t = "Hi \uD83D\uDC4B there, friend."
        // UTF-16 offsets: the wave is two chars, so "there" starts at 6.
        assertEquals("friend.", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "there", 6)!!))
        assertNull("an engine counting code points puts the word off its place", NeuralText.wordEnd(t, "there", 5))
        assertNull("a cut inside the emoji is not trusted", NeuralText.unspokenAfter(t, 4))
        assertEquals("the emoji is kept", "\uD83D\uDC4B there, friend.", NeuralText.unspokenAfter(t, 2))
        assertNull("end offset out of range", NeuralText.wordEnd(t, "Hi", 0, endChar = t.length + 1))
        assertNull("end offset before the start", NeuralText.wordEnd(t, "there", 6, endChar = 3))
        assertEquals(11, NeuralText.wordEnd(t, "there", 6, endChar = 11))
        assertNull(NeuralText.wordEnd(t, "x", -1))
    }

    @Test fun a_word_matching_only_the_start_of_a_longer_word_is_not_trusted() {
        val t = "Keep running now."
        assertNull("\"run\" inside \"running\"", NeuralText.wordEnd(t, "run", 5))
        assertEquals(12, NeuralText.wordEnd(t, "running", 5))
        assertEquals("now.", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "running", 5)!!))
        assertNull("a digit goes on", NeuralText.wordEnd("Take 50 now", "5", 5))
        assertNull("a combining mark goes on", NeuralText.wordEnd("cafe\u0301 ok", "cafe", 0))
        assertEquals("punctuation ends a word", 3, NeuralText.wordEnd("don't", "don", 0))
        assertEquals("text that is all one word ends at its end", 4, NeuralText.wordEnd("Stop", "stop", 0))
    }

    @Test fun signs_and_opening_quotes_before_the_rest_are_kept() {
        val t = "Tonight -5 degrees."
        assertEquals("-5 degrees.", NeuralText.unspokenAfter(t, NeuralText.wordEnd(t, "Tonight", 0)!!))
        val q = "Say \"quoted\" next."
        assertEquals("\"quoted\" next.", NeuralText.unspokenAfter(q, NeuralText.wordEnd(q, "Say", 0)!!))
        assertEquals("the closing quote is dropped", "next.", NeuralText.unspokenAfter(q, NeuralText.wordEnd(q, "quoted", 5)!!))
        assertEquals("+3 and \$4", NeuralText.unspokenAfter("Add +3 and \$4", 3))
        assertEquals("#1 (first)", NeuralText.unspokenAfter("Item #1 (first)", 4))
        assertEquals("a dash standing alone is dropped", "then", NeuralText.unspokenAfter("Wait \u2014 then", 4))
        assertEquals("a decimal point stays", ".5 more", NeuralText.unspokenAfter("Add 2.5 more", 5))
    }

    @Test fun untrusted_word_timings_hand_on_the_whole_chunk_never_success() = runTest {
        model(NeuralTtsModel.PHONON)
        val text = "你好世界。"
        val opener = Opener(chunks = {
            flow {
                // A word the engine places where it is not (spokenTo null): nothing can be placed.
                emit(NeuralChunk(floatArrayOf(0f), 24_000, spokenTo = NeuralText.wordEnd(text, "世界", 0)))
                delay(10)
                throw IllegalStateException("native")
            }
        })
        val sink = FakeSink()
        val s = synth(opener, sink)
        try {
            s.speak(text, SpeechOptions())
            fail("expected a failure: the unheard text must go on")
        } catch (e: NeuralSpeechException) {
            assertNull("the whole chunk is spoken again", e.remaining)
        }
        assertEquals(1, sink.stops)
    }

    // Audio output failures (not the engine's)

    /** A sink whose play throws [error] from the [failAt]th piece on (0-based); finish and stop are counted. */
    private class FailingSink(val failAt: Int, val error: () -> Throwable) : PcmSink {
        var plays = 0
        var finishes = 0
        var stops = 0
        override suspend fun play(audio: PcmAudio, last: Boolean) {
            if (plays++ >= failAt) throw error()
        }
        override suspend fun finish() { finishes++ }
        override fun stop() { stops++ }
    }

    @Test fun an_audio_output_failure_keeps_the_engine_and_the_voice() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        model(NeuralTtsModel.PHONON)
        val opener = Opener()
        val sink = FailingSink(0) { IllegalStateException("Audio output unavailable") }
        val s = synth(opener, sink)
        try {
            s.speak("Hello.", SpeechOptions())
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertNull("nothing was heard: the whole chunk goes on", e.remaining)
            assertEquals("Audio output unavailable", e.cause?.message)
        }
        assertEquals("no other engine is loaded", 1, opener.attempts.size)
        assertFalse(opener.engines.single().closed)
        assertTrue(s.available())
        assertEquals(NeuralDelegate.GPU, (s.status.value as NeuralStatus.Ready).load.delegate)
    }

    @Test fun a_bad_sample_rate_is_not_counted_against_the_engine() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { flow { emit(NeuralChunk(floatArrayOf(0f), 0)) } })
        val s = synth(opener)
        repeat(2) {
            try {
                s.speak("Hello.", SpeechOptions())
                fail("expected a failure")
            } catch (e: NeuralSpeechException) {
                assertNull(e.remaining)
            }
        }
        assertEquals(1, opener.attempts.size)
        assertTrue(s.available())
        assertTrue(s.status.value is NeuralStatus.Ready)
    }

    @Test fun player_falls_back_for_the_chunk_on_an_audio_failure_and_keeps_the_neural_voice() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        model(NeuralTtsModel.PHONON)
        val text = "Hello there, friend."
        val opener = Opener(chunks = {
            flow {
                emit(NeuralChunk(floatArrayOf(0f), 24_000, spokenTo = NeuralText.wordEnd(text, "Hello", 0)))
                emit(NeuralChunk(floatArrayOf(0f), 24_000, spokenTo = NeuralText.wordEnd(text, "there", 6)))
            }
        })
        val sink = FailingSink(1) { IllegalStateException("Audio write failed (-6)") }
        val system = SystemVoice()
        val neural = synth(opener, sink)
        val player = SpeechPlayer(this, mapOf(TtsProvider.SYSTEM to system, TtsProvider.NEURAL to neural))
        player.speak(SpeechRequest("a", text, preferred = TtsProvider.NEURAL)).join()
        assertEquals("only the piece not written is handed on", listOf("there, friend."), system.spoken)
        assertEquals(1, sink.finishes)
        assertEquals(1, opener.attempts.size)
        assertTrue(neural.available())
        assertEquals(setOf(TtsProvider.SYSTEM, TtsProvider.NEURAL), player.available)
    }

    // Per-text failures

    @Test fun a_text_the_working_engine_rejects_fails_alone_and_keeps_the_engine() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { e ->
            flow {
                if (e.texts.last() == "Bad.") throw IllegalArgumentException("unsupported text")
                emit(NeuralChunk(floatArrayOf(0.5f), 24_000))
            }
        })
        val s = synth(opener)
        s.speak("Good.", SpeechOptions())
        try {
            s.speak("Bad.", SpeechOptions())
            fail("expected a failure")
        } catch (e: NeuralSpeechException) {
            assertNull(e.remaining)
            assertTrue(e.cause is IllegalArgumentException)
        }
        assertEquals("no other model is loaded", 1, opener.attempts.size)
        assertFalse(opener.engines.single().closed)
        assertTrue(s.available())
        assertTrue(s.status.value is NeuralStatus.Ready)
        s.speak("Good again.", SpeechOptions())
        assertEquals(listOf("Good.", "Bad.", "Good again."), opener.engines.single().texts)
    }

    @Test fun three_text_failures_in_a_row_rule_the_engine_out() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        val opener = Opener(chunks = { e ->
            flow {
                // The GPU engine speaks once, then breaks except for texts starting "Ok".
                if (e.load.delegate == NeuralDelegate.GPU && e.texts.size > 1 && !e.texts.last().startsWith("Ok")) {
                    throw IllegalStateException("gpu context lost")
                }
                emit(NeuralChunk(floatArrayOf(0.5f), 24_000))
            }
        })
        val s = synth(opener)
        suspend fun failing(text: String) {
            try {
                s.speak(text, SpeechOptions())
                fail("expected a failure")
            } catch (e: NeuralSpeechException) {
                assertNull(e.remaining)
            }
        }
        s.speak("First.", SpeechOptions())
        failing("A.")
        failing("B.")
        s.speak("Ok resets the count.", SpeechOptions())
        failing("C.")
        failing("D.")
        assertEquals("two in a row keep the engine", 1, opener.attempts.size)
        assertTrue(s.status.value is NeuralStatus.Ready)
        // The third in a row: the GPU engine is closed and the chunk is spoken on the next step.
        s.speak("E.", SpeechOptions())
        assertEquals(listOf(NeuralDelegate.GPU, NeuralDelegate.CPU), opener.attempts.map { it.delegate })
        assertTrue(opener.engines[0].closed)
        assertEquals(listOf("E."), opener.engines[1].texts)
        assertEquals(NeuralDelegate.CPU, (s.status.value as NeuralStatus.Ready).load.delegate)
        assertTrue(s.available())
    }

    @Test fun three_text_failures_on_the_last_step_mark_the_voice_failed() = runTest {
        model(NeuralTtsModel.PHONON)
        val opener = Opener(chunks = { e ->
            flow {
                if (e.texts.size > 1) throw IllegalStateException("broken")
                emit(NeuralChunk(floatArrayOf(0.5f), 24_000))
            }
        })
        val s = synth(opener)
        s.speak("First.", SpeechOptions())
        repeat(3) {
            try {
                s.speak("Next.", SpeechOptions())
                fail("expected a failure")
            } catch (_: NeuralSpeechException) {
            }
        }
        assertTrue(opener.engines.single().closed)
        assertFalse(s.available())
        assertTrue(s.status.value is NeuralStatus.Failed)
    }

    // Cancelling without stop()

    @Test fun a_cancel_without_stop_cancels_a_blocked_native_read_promptly() = runBlocking {
        model(NeuralTtsModel.PHONON)
        val reading = CountDownLatch(1)
        val opener = Opener(chunks = { e ->
            flow {
                emit(NeuralChunk(floatArrayOf(0f), 24_000))
                reading.countDown()
                // A native read: it ignores coroutine cancellation and returns only on the engine's cancel.
                val unblock = CountDownLatch(1)
                e.cancelled.invokeOnCompletion { unblock.countDown() }
                unblock.await(10, TimeUnit.SECONDS)
            }
        })
        val sink = FakeSink()
        val s = NeuralSynthesizer(sink = sink, ttsDir = { dir }, open = opener::open, io = Dispatchers.IO)
        val job = launch(Dispatchers.Default) { s.speak("Long reply.", SpeechOptions()) }
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        val started = System.nanoTime()
        job.cancel()
        val ended = withTimeoutOrNull(1_500) { job.join(); true }
        assertEquals("the job ends once the engine is cancelled", true, ended)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_500)
        assertTrue(opener.engines.single().cancels >= 1)
        assertTrue("a cancel is not a failure", s.available())
        assertFalse(opener.engines.single().closed)
    }

    // Refresh after a re-import

    @Test fun refresh_after_a_reimport_drops_the_loaded_engine() = runTest {
        val f = model(NeuralTtsModel.PHONON)
        val opener = Opener()
        val s = synth(opener)
        s.prepare()
        assertTrue(s.status.value is NeuralStatus.Ready)
        s.refresh()
        assertTrue("same files: the engine stays", s.status.value is NeuralStatus.Ready)
        assertFalse(opener.engines.single().closed)
        assertTrue(f.setLastModified(f.lastModified() + 10_000))
        s.refresh()
        assertTrue(opener.engines.single().closed)
        assertEquals(NeuralStatus.NotLoaded(NeuralTtsModel.PHONON), s.status.value)
        s.prepare()
        assertEquals("the new file loads on next use", 2, opener.engines.size)
        assertTrue(f.delete())
        s.refresh()
        assertTrue(opener.engines[1].closed)
        assertEquals(NeuralStatus.Missing, s.status.value)
    }

    // With SpeechPlayer

    private class SystemVoice : SpeechSynthesizer {
        val spoken = mutableListOf<String>()
        override suspend fun speak(text: String, opts: SpeechOptions) { spoken += text }
        override fun stop() = Unit
    }

    @Test fun player_uses_the_system_voice_while_no_model_is_present() = runTest {
        val system = SystemVoice()
        val neural = synth(Opener())
        val player = SpeechPlayer(this, mapOf(TtsProvider.SYSTEM to system, TtsProvider.NEURAL to neural))
        assertEquals(setOf(TtsProvider.SYSTEM), player.available)
        player.speak(SpeechRequest("a", "Hello.", preferred = TtsProvider.NEURAL)).join()
        assertEquals(listOf("Hello."), system.spoken)
        assertEquals(PlaybackState.Idle, player.state.value)
    }

    @Test fun player_hands_the_reply_to_the_system_voice_when_loading_fails() = runTest {
        model(NeuralTtsModel.KOKORO_GPU)
        val system = SystemVoice()
        val neural = synth(Opener(fail = { RuntimeException("create failed") }))
        val player = SpeechPlayer(this, mapOf(TtsProvider.SYSTEM to system, TtsProvider.NEURAL to neural))
        assertEquals(setOf(TtsProvider.SYSTEM, TtsProvider.NEURAL), player.available)
        player.speak(SpeechRequest("a", "Hello.", preferred = TtsProvider.NEURAL)).join()
        assertEquals(listOf("Hello."), system.spoken)
        assertEquals(setOf(TtsProvider.SYSTEM), player.available)
    }

    @Test fun player_gives_the_system_voice_only_the_unheard_rest() = runTest {
        model(NeuralTtsModel.PHONON)
        val text = "Hello there, friend."
        val system = SystemVoice()
        val neural = synth(Opener(chunks = {
            flow {
                emit(NeuralChunk(floatArrayOf(0f), 24_000, spokenTo = NeuralText.wordEnd(text, "Hello", 0)))
                delay(10)
                throw IllegalStateException("native")
            }
        }))
        val player = SpeechPlayer(this, mapOf(TtsProvider.SYSTEM to system, TtsProvider.NEURAL to neural))
        player.speak(SpeechRequest("a", text, preferred = TtsProvider.NEURAL)).join()
        assertEquals(listOf("there, friend."), system.spoken)
        assertEquals(PlaybackState.Idle, player.state.value)
    }

    @Test fun player_speaks_with_the_neural_voice_when_it_loads() = runTest {
        model(NeuralTtsModel.PHONON)
        val system = SystemVoice()
        val sink = FakeSink()
        val opener = Opener()
        val neural = synth(opener, sink)
        val player = SpeechPlayer(this, mapOf(TtsProvider.SYSTEM to system, TtsProvider.NEURAL to neural))
        player.speak(SpeechRequest("a", "Hello.", preferred = TtsProvider.NEURAL)).join()
        assertTrue(system.spoken.isEmpty())
        assertEquals(listOf("Hello."), opener.engines.single().texts)
        assertEquals(1, sink.finishes)
    }
}
