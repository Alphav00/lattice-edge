package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeValidGguf(file: File, version: Int = 3, tensors: Long = 12L, kvs: Long = 8L, totalBytes: Int = 64) {
        file.parentFile?.mkdirs()
        val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(GgufEngine.GGUF_MAGIC)
        buf.putInt(version)
        buf.putLong(tensors)
        buf.putLong(kvs)
        FileOutputStream(file).use { it.write(buf.array()) }
    }

    private fun writeGgufWithContext(file: File, contextTokens: Int) {
        file.parentFile?.mkdirs()
        val archKey = "general.architecture".toByteArray()
        val arch = "llama".toByteArray()
        val ctxKey = "llama.context_length".toByteArray()
        val out = ByteArrayOutputStream()
        fun u32(value: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        }
        fun u64(value: Long) {
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
        }
        fun str(value: ByteArray) {
            u64(value.size.toLong())
            out.write(value)
        }
        out.write(GgufEngine.GGUF_MAGIC)
        u32(3)
        u64(0)
        u64(2)
        str(archKey); u32(8); str(arch)
        str(ctxKey); u32(4); u32(contextTokens)
        FileOutputStream(file).use { it.write(out.toByteArray()) }
    }

    private class FakeBackend(
        private val tokens: List<String> = listOf("Hello", " GGUF"),
        private val delayMs: Long = 0L,
        private val nativeAvailable: Boolean = true,
    ) : GgufBackend {
        var loadCalls = 0
        var unloadCalls = 0
        var lastPath: String? = null
        override fun isNativeAvailable() = nativeAvailable
        override suspend fun load(modelPath: String, threads: Int) {
            loadCalls++
            lastPath = modelPath
        }
        override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {
            for (t in tokens) {
                if (delayMs > 0) delay(delayMs)
                onToken(t)
            }
        }
        override suspend fun unload() {
            unloadCalls++
        }
    }

    @Test fun benchmark_loads_once_and_returns_every_run() = runTest {
        val dir = tmp.newFolder("app_bench")
        writeValidGguf(File(dir, "models/model.gguf"), totalBytes = 64)
        var benchCalls = 0
        val backend = object : GgufBackend by FakeBackend() {
            override suspend fun bench(prefillTokens: Int, decodeTokens: Int): DoubleArray {
                benchCalls++
                return doubleArrayOf(500.0, 560.0, 4000.0, decodeTokens.toDouble(), prefillTokens.toDouble())
            }
        }
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)

        val runs = engine.benchmark(runs = 3, prefillTokens = 256, decodeTokens = 128)!!
        assertEquals(3, runs.size)
        assertEquals(3, benchCalls)
        assertEquals(512.0, runs[0].prefillTps, 1e-9)
        assertEquals(32.0, runs[0].decodeTps, 1e-9)
        assertTrue(engine.isLoaded)
    }

    @Test fun benchmark_is_null_when_the_backend_cannot_time() = runTest {
        val dir = tmp.newFolder("app_bench_none")
        writeValidGguf(File(dir, "models/model.gguf"), totalBytes = 64)
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = FakeBackend(), minModelBytes = 24L)
        assertNull(engine.benchmark(runs = 2))
    }

    @Test fun benchmark_is_null_without_a_model_file() = runTest {
        val dir = tmp.newFolder("app_bench_missing")
        var loads = 0
        val backend = object : GgufBackend by FakeBackend() {
            override suspend fun load(modelPath: String, threads: Int) { loads++ }
        }
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)
        assertNull(engine.benchmark(runs = 2))
        assertEquals(0, loads)
    }

    @Test fun validate_accepts_valid_gguf_magic_and_parses_header() {
        val f = tmp.newFile("valid.gguf")
        writeValidGguf(f, version = 3, tensors = 42L, kvs = 16L, totalBytes = 128)
        assertNull(GgufEngine.validateModelFile(f, minBytes = 24L))
        assertTrue(GgufEngine.isValidModelFile(f, minBytes = 24L))
        val hdr = GgufEngine.parseHeader(f)
        assertEquals(3, hdr.version)
        assertEquals(42L, hdr.tensorCount)
        assertEquals(16L, hdr.kvCount)
    }

    @Test fun validate_rejects_bad_magic_html_and_missing_file() {
        val missing = File(tmp.root, "missing.gguf")
        assertNotNull(GgufEngine.validateModelFile(missing, minBytes = 24L))

        val html = tmp.newFile("bad.gguf").apply { writeText("<html>404 Not Found</html>paddingbytes") }
        val htmlErr = GgufEngine.validateModelFile(html, minBytes = 24L)
        assertNotNull(htmlErr)
        assertTrue(htmlErr!!.contains("HTML/JSON"))

        val badMagic = tmp.newFile("corrupt.gguf").apply { writeBytes(ByteArray(32) { 0x55 }) }
        val magicErr = GgufEngine.validateModelFile(badMagic, minBytes = 24L)
        assertNotNull(magicErr)
        assertTrue(magicErr!!.contains("GGUF magic"))
    }

    @Test fun stream_loads_streams_tokens_and_releases_cleanly() = runTest {
        val dir = tmp.newFolder("app")
        val model = File(dir, "models/model.gguf")
        writeValidGguf(model, totalBytes = 64)
        val backend = FakeBackend()
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)

        assertTrue(engine.available())
        val events = engine.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(
            listOf(ChatEvent.Token("Hello"), ChatEvent.Token(" GGUF"), ChatEvent.Done),
            events,
        )
        assertEquals(1, backend.loadCalls)

        engine.release()
        assertEquals(1, backend.unloadCalls)
        assertEquals("Not loaded", engine.state.value)
    }

    @Test fun stream_propagates_cancellation_exception() = runTest {
        val dir = tmp.newFolder("app_cancel")
        val model = File(dir, "models/model.gguf")
        writeValidGguf(model, totalBytes = 64)
        val backend = FakeBackend(tokens = listOf("one", "two"), delayMs = 5_000L)
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)

        var caughtCancellation = false
        val job = launch {
            try {
                engine.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        delay(50L)
        job.cancel()
        job.join()
        assertTrue("CancellationException must propagate", caughtCancellation)
        assertFalse(engine.state.value.startsWith("Load failed"))
    }

    @Test fun unavailable_native_runtime_gates_available_and_warmup() = runTest {
        val dir = tmp.newFolder("app_nonative")
        val model = File(dir, "models/model.gguf")
        writeValidGguf(model, totalBytes = 64)
        val backend = FakeBackend(nativeAvailable = false)
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)

        assertFalse(engine.isNativeAvailable())
        assertFalse(engine.available())
        assertEquals(GgufEngine.NATIVE_UNAVAILABLE_MSG, engine.validateRuntimeAndModel())

        engine.warmUp()
        assertTrue(engine.state.value.startsWith("Load failed:"))
        assertTrue(engine.state.value.contains("liblattice_gguf.so"))
        assertEquals(0, backend.loadCalls)
    }

    @Test fun stream_uses_model_chat_template_when_backend_provides_one() = runTest {
        val dir = tmp.newFolder("templated")
        File(dir, "models").mkdirs()
        writeValidGguf(File(dir, "models/model.gguf"))
        var seenTurns: List<Pair<String, String>> = emptyList()
        var seenPrompt: String? = null
        val backend = object : GgufBackend {
            override fun isNativeAvailable() = true
            override suspend fun load(modelPath: String, threads: Int) = Unit
            override suspend fun formatChat(turns: List<Pair<String, String>>): String {
                seenTurns = turns
                return "TEMPLATED"
            }
            override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {
                seenPrompt = prompt
                onToken("ok")
            }
            override suspend fun unload() = Unit
        }
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)

        val events = engine.stream(
            listOf(ChatMsg(Role.USER, "hi"), ChatMsg(Role.ASSISTANT, "hello"), ChatMsg(Role.USER, "again")),
            emptyList(),
        ).toList()

        assertEquals("TEMPLATED", seenPrompt)
        assertEquals(listOf("system", "user", "assistant", "user"), seenTurns.map { it.first })
        assertEquals("again", seenTurns.last().second)
        assertEquals(listOf(ChatEvent.Token("ok"), ChatEvent.Done), events)
    }

    @Test fun stream_passes_generation_options_and_cuts_at_a_stop_sequence() = runTest {
        val dir = tmp.newFolder("opts")
        writeValidGguf(File(dir, "models/model.gguf"))
        var seen: GenerationOptions? = null
        val backend = object : GgufBackend {
            override fun isNativeAvailable() = true
            override suspend fun load(modelPath: String, threads: Int) = Unit
            override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) = error("options overload expected")
            override suspend fun generate(prompt: String, options: GenerationOptions, onToken: suspend (String) -> Unit) {
                seen = options
                for (t in listOf("one ", "two", " END", " three")) onToken(t)
            }
            override suspend fun unload() = Unit
        }
        val opts = GenerationOptions(temperature = 0.2, topK = 5, stop = listOf("END"))
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L, optionsProvider = { opts })

        val events = engine.stream(listOf(ChatMsg(Role.USER, "count")), emptyList()).toList()

        assertEquals(opts, seen)
        assertEquals("one two", events.filterIsInstance<ChatEvent.Token>().joinToString("") { it.text })
        assertEquals(ChatEvent.Done, events.last())
    }

    @Test fun identity_line_is_read_for_each_reply_and_blank_sends_no_system_turn() = runTest {
        val dir = tmp.newFolder("identity")
        writeValidGguf(File(dir, "models/model.gguf"))
        val seenTurns = mutableListOf<List<Pair<String, String>>>()
        val prompts = mutableListOf<String>()
        var templated = true
        val backend = object : GgufBackend {
            override fun isNativeAvailable() = true
            override suspend fun load(modelPath: String, threads: Int) = Unit
            override suspend fun formatChat(turns: List<Pair<String, String>>): String? {
                seenTurns.add(turns)
                return if (templated) "TEMPLATED" else null
            }
            override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {
                prompts += prompt
                onToken("ok")
            }
            override suspend fun unload() = Unit
        }
        var identity = LocalPrompt.DEFAULT_IDENTITY
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L, identityProvider = { identity })
        val chat = listOf(ChatMsg(Role.USER, "hi"))

        engine.stream(chat, emptyList()).toList()
        assertEquals("system" to LocalPrompt.DEFAULT_IDENTITY, seenTurns.last().first())

        identity = "You are Pip."
        engine.stream(chat, emptyList()).toList()
        assertEquals("system" to "You are Pip.", seenTurns.last().first())

        // A SYSTEM message still replaces the identity line.
        engine.stream(listOf(ChatMsg(Role.SYSTEM, "Chi's prompt")) + chat, emptyList()).toList()
        assertEquals("system" to "Chi's prompt", seenTurns.last().first())

        identity = ""
        engine.stream(chat, emptyList()).toList()
        assertEquals(listOf("user" to "hi"), seenTurns.last())

        templated = false
        engine.stream(chat, emptyList()).toList()
        assertEquals("<|user|>\nhi\n<|assistant|>\n", prompts.last())
    }

    @Test fun context_guard_uses_n_ctx_train_when_smaller() {
        assertEquals(2048, GgufEngine.contextFor(2048))
        assertEquals(8192, GgufEngine.contextFor(32768))
        assertEquals(8192, GgufEngine.contextFor(0))
        assertEquals(8192, GgufEngine.contextFor(8192))
    }

    @Test fun context_tokens_reports_the_backend_window() {
        val dir = tmp.newFolder()
        val small = object : GgufBackend {
            override fun isNativeAvailable() = true
            override suspend fun load(modelPath: String, threads: Int) {}
            override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {}
            override suspend fun unload() {}
            override fun contextTokens(): Int? = 2048
        }
        assertEquals(2048, GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = small, minModelBytes = 24L).contextTokens)
        assertEquals(GgufEngine.UNKNOWN_CONTEXT_TOKENS, GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = FakeBackend(), minModelBytes = 24L).contextTokens)
        assertEquals(GgufEngine.UNKNOWN_CONTEXT_TOKENS, GgufEngine.effectiveContext(null))
        assertEquals(8192, GgufEngine.effectiveContext(65536))
    }

    @Test fun context_tokens_reads_metadata_before_load() = runTest {
        val dir = tmp.newFolder("app_metadata")
        writeGgufWithContext(File(dir, "models/model.gguf"), contextTokens = 4096)
        val backend = FakeBackend()
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)
        assertEquals(GgufEngine.UNKNOWN_CONTEXT_TOKENS, engine.contextTokens)
        engine.prepareContextWindow()
        assertEquals(4096, engine.contextTokens)
        assertEquals(0, backend.loadCalls)
    }

    @Test fun prompt_truncation_error_surfaces_dropped_token_count() = runTest {
        assertEquals(
            "GGUF prompt exceeds context window (truncated by 42 tokens)",
            LlamaCppJniBackend.errorText(-5, truncatedBy = 42),
        )
        assertEquals(
            "GGUF prompt exceeds context window",
            LlamaCppJniBackend.errorText(-5),
        )

        val dir = tmp.newFolder("app_trunc")
        writeValidGguf(File(dir, "models/model.gguf"), totalBytes = 64)
        val backend = object : GgufBackend {
            override fun isNativeAvailable() = true
            override suspend fun load(modelPath: String, threads: Int) {}
            override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {
                throw IllegalStateException(LlamaCppJniBackend.errorText(-5, truncatedBy = 17))
            }
            override suspend fun unload() {}
        }
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)
        val events = engine.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        val err = events.single() as ChatEvent.Error
        assertTrue(err.message.contains("truncated by 17 tokens"))
    }

    /** A backend that reports a too-long prompt [failures] times, then answers "ok". */
    private class TooLongBackend(private var failures: Int, private val dropped: Int = 10) : GgufBackend {
        val prompts = mutableListOf<String>()
        override fun isNativeAvailable() = true
        override suspend fun load(modelPath: String, threads: Int) {}
        override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {
            prompts += prompt
            if (failures-- > 0) throw GgufPromptTooLong(dropped)
            onToken("ok")
        }
        override suspend fun unload() {}
    }

    @Test fun too_long_prompt_drops_oldest_turns_and_retries() = runTest {
        val dir = tmp.newFolder("app_refit")
        writeValidGguf(File(dir, "models/model.gguf"), totalBytes = 64)
        val backend = TooLongBackend(failures = 1)
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)
        val history = listOf(
            ChatMsg(Role.SYSTEM, "be brief"),
            ChatMsg(Role.USER, "oldest question"),
            ChatMsg(Role.ASSISTANT, "oldest answer"),
            ChatMsg(Role.USER, "newer question"),
            ChatMsg(Role.ASSISTANT, "newer answer"),
            ChatMsg(Role.USER, "last question"),
        )
        val events = engine.stream(history, emptyList()).toList()
        assertTrue(events.none { it is ChatEvent.Error })
        assertEquals("ok", events.filterIsInstance<ChatEvent.Token>().joinToString("") { it.text })
        assertEquals(2, backend.prompts.size)
        val retry = backend.prompts[1]
        assertFalse(retry.contains("oldest question"))
        assertFalse(retry.contains("oldest answer"))
        assertTrue(retry.contains("be brief"))
        assertTrue(retry.contains("last question"))
    }

    @Test fun too_long_prompt_with_nothing_to_drop_fails_the_turn() = runTest {
        val dir = tmp.newFolder("app_refit_none")
        writeValidGguf(File(dir, "models/model.gguf"), totalBytes = 64)
        val backend = TooLongBackend(failures = 5)
        val engine = GgufEngine(filesDir = dir, modelPathProvider = { "" }, backend = backend, minModelBytes = 24L)
        val events = engine.stream(listOf(ChatMsg(Role.USER, "only question")), emptyList()).toList()
        val err = events.single() as ChatEvent.Error
        assertTrue(err.message.contains("exceeds context window"))
        assertEquals(1, backend.prompts.size)
    }

    /** GGUF follow-up: one "GGUF:" prefix in chat errors, never "GGUF: GGUF ...". */
    @Test fun error_text_has_a_single_gguf_prefix() {
        assertEquals("GGUF decode failed (context full or out of memory)",
            GgufEngine.errorText(IllegalStateException("GGUF decode failed (context full or out of memory)")))
        assertEquals("GGUF model file not found", GgufEngine.errorText(java.io.FileNotFoundException("open failed: ENOENT")))
        assertEquals("Not enough memory to load GGUF model".let { "GGUF: $it" }, GgufEngine.errorText(OutOfMemoryError()))
        assertEquals("GGUF: socket closed", GgufEngine.errorText(IllegalStateException("socket closed")))
    }
}
