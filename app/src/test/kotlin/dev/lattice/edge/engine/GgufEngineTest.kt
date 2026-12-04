package dev.lattice.edge.engine

import android.content.Context
import dev.lattice.edge.data.SettingsRepository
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
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun fakeContext(filesDir: File): Context = Proxy.newProxyInstance(
        Context::class.java.classLoader,
        arrayOf(Context::class.java),
    ) { _, m, _ ->
        when (m.name) {
            "getFilesDir" -> filesDir
            "getApplicationContext" -> null
            else -> null
        }
    } as Context

    private fun writeValidGguf(file: File, version: Int = 3, tensors: Long = 12L, kvs: Long = 8L, totalBytes: Int = 64) {
        file.parentFile?.mkdirs()
        val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(GgufEngine.GGUF_MAGIC)
        buf.putInt(version)
        buf.putLong(tensors)
        buf.putLong(kvs)
        FileOutputStream(file).use { it.write(buf.array()) }
    }

    private class FakeBackend(
        private val tokens: List<String> = listOf("Hello", " GGUF"),
        private val delayMs: Long = 0L,
    ) : GgufBackend {
        var loadCalls = 0
        var unloadCalls = 0
        var lastPath: String? = null
        override fun isNativeAvailable() = true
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
        val ctx = fakeContext(dir)
        val backend = FakeBackend()
        val engine = GgufEngine(ctx, SettingsRepository(ctx), backend = backend, minModelBytes = 24L)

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
        val ctx = fakeContext(dir)
        val backend = FakeBackend(tokens = listOf("one", "two"), delayMs = 5_000L)
        val engine = GgufEngine(ctx, SettingsRepository(ctx), backend = backend, minModelBytes = 24L)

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
}
