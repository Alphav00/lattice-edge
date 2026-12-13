package dev.lattice.edge.engine

import dev.lattice.edge.tools.ToolRunner
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The Router fits the prompt before the engine loads, so [GemmaEngine.contextTokens] must not claim
 * the full window until a load proves it. A reduced (4096) load after a full-window fit can overflow
 * the real context.
 */
class GemmaEngineWindowTest {

    @Test fun before_the_first_load_the_engine_reports_the_smaller_window() {
        val runtime = GemmaEngine.Runtime(
            modelFile = { File("/nonexistent/model.litertlm") },
            cacheDir = "",
            nativeLibraryDir = "",
            backend = { GemmaBackend.GPU },
        )
        val engine = GemmaEngine(runtime, ToolRunner { _, _ -> "" })

        assertEquals(GemmaWindow.UNLOADED, engine.contextTokens)
        assertEquals(GemmaWindow.REDUCED, engine.contextTokens)
    }
}
