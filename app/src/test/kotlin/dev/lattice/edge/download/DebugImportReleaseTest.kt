package dev.lattice.edge.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #267: the adb import exists in debug builds only. Release and qa build from src/main, so neither the
 * main manifest nor main code may name it. Unit tests run with the app module as the working directory.
 */
class DebugImportReleaseTest {
    private val src = File("src")

    @Test fun the_main_manifest_has_no_debug_import_entry() {
        val manifest = File(src, "main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("DebugImportReceiver"))
        assertFalse(manifest.contains("dev.lattice.edge.debug.IMPORT"))
    }

    @Test fun the_receiver_lives_only_in_the_debug_source_set() {
        assertTrue(File(src, "debug/kotlin/dev/lattice/edge/download/DebugImportReceiver.kt").isFile)
        val inMain = File(src, "main").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
            .any { it.readText().contains("DebugImportReceiver") }
        assertFalse(inMain)
    }
}
