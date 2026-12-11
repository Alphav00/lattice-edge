package dev.lattice.edge.engine

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
        val f = Fake(saved = "", loaded = "", failing = setOf("bad.litertlm"))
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
}
