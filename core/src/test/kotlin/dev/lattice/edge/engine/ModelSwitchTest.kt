package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSwitchTest {
    /** A fake engine: a saved path, a loaded path, and which paths fail to load. */
    private class Fake(var saved: String, var loaded: String?, val failing: Set<String>) {
        val log = mutableListOf<String>()
        suspend fun run(newPath: String) = ModelSwitch.run(
            previousPath = saved,
            newPath = newPath,
            wasLoaded = loaded != null,
            release = { log += "release"; loaded = null },
            setPath = { log += "set $it"; saved = it },
            load = {
                log += "load $saved"
                if (saved in failing) "LlmMetadata not found" else { loaded = saved; null }
            },
        )
    }

    @Test fun a_good_file_switches_and_stays_loaded() = runTest {
        val f = Fake(saved = "lfm.litertlm", loaded = "lfm.litertlm", failing = emptySet())
        assertEquals(ModelSwitch.Result.Switched, f.run("qwen.litertlm"))
        assertEquals("qwen.litertlm", f.saved)
        assertEquals("qwen.litertlm", f.loaded)
        // The old model is released before the new one loads: never two models in memory.
        assertEquals(listOf("release", "set qwen.litertlm", "load qwen.litertlm"), f.log)
    }

    @Test fun a_failing_file_puts_back_and_reloads_the_working_model() = runTest {
        val f = Fake(saved = "lfm.litertlm", loaded = "lfm.litertlm", failing = setOf("kokoro.litertlm"))
        val r = f.run("kokoro.litertlm")
        assertEquals(ModelSwitch.Result.Reverted("LlmMetadata not found", restored = true), r)
        assertEquals("lfm.litertlm", f.saved)
        assertEquals("lfm.litertlm", f.loaded)
    }

    @Test fun a_failing_file_with_nothing_loaded_before_only_restores_the_path() = runTest {
        val f = Fake(saved = "lfm.litertlm", loaded = null, failing = setOf("bad.litertlm"))
        val r = f.run("bad.litertlm")
        assertEquals(ModelSwitch.Result.Reverted("LlmMetadata not found", restored = false), r)
        assertEquals("lfm.litertlm", f.saved)
        assertEquals(null, f.loaded)
        assertTrue("no reload when nothing was loaded", f.log.count { it.startsWith("load") } == 1)
    }

    @Test fun an_empty_previous_path_is_restored_as_empty() = runTest {
        // "" means the legacy gemma.litertlm; the fake loads it under the empty path.
        val f = Fake(saved = "", loaded = "gemma.litertlm", failing = setOf("bad.litertlm"))
        val r = f.run("bad.litertlm") as ModelSwitch.Result.Reverted
        assertEquals("", f.saved)
        assertTrue(r.restored)
    }

    @Test fun a_failed_reload_is_reported() = runTest {
        val f = Fake(saved = "lfm.litertlm", loaded = "lfm.litertlm", failing = setOf("bad.litertlm", "lfm.litertlm"))
        val r = f.run("bad.litertlm") as ModelSwitch.Result.Reverted
        assertEquals("lfm.litertlm", f.saved)
        assertEquals(false, r.restored)
        assertEquals("LlmMetadata not found", r.restoreError)
    }

    @Test fun a_thrown_load_error_counts_as_a_failure() = runTest {
        var saved = "lfm.litertlm"
        val r = ModelSwitch.run(
            previousPath = saved, newPath = "bad.litertlm", wasLoaded = false,
            release = {}, setPath = { saved = it },
            load = { throw IllegalStateException("boom") },
        )
        assertEquals(ModelSwitch.Result.Reverted("boom", restored = false), r)
        assertEquals("lfm.litertlm", saved)
    }

    @Test fun a_switch_cancelled_mid_load_puts_the_previous_path_back() = runTest {
        var saved = "lfm.litertlm"
        val loading = CompletableDeferred<Unit>()
        val job = async {
            ModelSwitch.run(
                previousPath = saved, newPath = "kokoro.litertlm", wasLoaded = true,
                release = {}, setPath = { saved = it },
                load = { loading.complete(Unit); CompletableDeferred<String?>().await() },
            )
        }
        loading.await()
        assertEquals("kokoro.litertlm", saved)
        job.cancel()
        runCatching { job.await() }
        assertEquals("lfm.litertlm", saved)
    }

    @Test fun only_auto_and_local_gemma_load_on_pick() {
        assertTrue(ModelSwitch.loadsNow(ModelChoice.Auto))
        assertTrue(ModelSwitch.loadsNow(ModelChoice.Local(EngineId.GEMMA)))
        assertFalse(ModelSwitch.loadsNow(ModelChoice.Local(EngineId.GGUF)))
        assertFalse(ModelSwitch.loadsNow(ModelChoice.Local(EngineId.NANO)))
        assertFalse(ModelSwitch.loadsNow(ModelChoice.Remote("m")))
    }

    @Test fun the_note_reports_what_the_engine_really_holds() {
        assertNull(ModelSwitch.note("q.litertlm", ModelSwitch.Result.Switched, "lfm.litertlm", true))
        val r = ModelSwitch.Result.Reverted("LlmMetadata not found.", restored = true)
        assertEquals("Couldn't load k.litertlm: LlmMetadata not found. Kept lfm.litertlm loaded.",
            ModelSwitch.note("k.litertlm", r, "lfm.litertlm", keptLoaded = true))
        assertEquals("Couldn't load k.litertlm: LlmMetadata not found. Kept lfm.litertlm.",
            ModelSwitch.note("k.litertlm", r, "lfm.litertlm", keptLoaded = false))
        val failedAgain = ModelSwitch.Result.Reverted("bad", restored = false, restoreError = "out of memory")
        assertEquals("Couldn't load k.litertlm: bad. Reloading it failed: out of memory.",
            ModelSwitch.note("k.litertlm", failedAgain, null, keptLoaded = false))
    }
}
