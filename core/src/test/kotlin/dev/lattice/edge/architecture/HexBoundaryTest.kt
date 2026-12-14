package dev.lattice.edge.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Hex boundaries, checked by the build rather than by a document.
 *
 * Four rules:
 * 1. `:core` and `:tui` never import the Android framework. Only `:app` holds Android code.
 * 2. Inside `:core`, the HTTP client lives in the adapter packages only. The policy packages
 *    (router, gate, defense, memory, graph, ime, screen, decision) stay free of I/O.
 * 3. `:core` never depends on the terminal view in `:tui`.
 * 4. Every port declared in `:core` has an adapter, and the adapter file names the port.
 *
 * A violation fails `:core:test`. The test prints the offending file and line.
 */
class HexBoundaryTest {
    private val root: File = File("..").canonicalFile
    private val coreMain = File(root, "core/src/main/kotlin")
    private val tuiMain = File(root, "tui/src/main/kotlin")
    private val appMain = File(root, "app/src/main/kotlin")

    private fun kotlinFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun importsOf(file: File): List<Pair<Int, String>> = file.readLines()
        .mapIndexedNotNull { index, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("import ")) index + 1 to trimmed.removePrefix("import ").trim() else null
        }

    private fun violations(dir: File, isViolation: (relativePath: String, importName: String) -> Boolean): List<String> {
        val out = mutableListOf<String>()
        for (file in kotlinFiles(dir)) {
            val relative = root.toURI().relativize(file.toURI()).path
            for ((line, name) in importsOf(file)) {
                if (isViolation(relative, name)) out += relative + ":" + line + " imports " + name
            }
        }
        return out
    }

    @Test
    fun core_and_tui_do_not_import_the_android_framework() {
        val bad = violations(coreMain) { _, name -> name.startsWith("android.") || name.startsWith("androidx.") } +
            violations(tuiMain) { _, name -> name.startsWith("android.") || name.startsWith("androidx.") }
        assertEquals("Android imports outside :app:\n" + bad.joinToString("\n"), emptyList<String>(), bad)
    }

    @Test
    fun the_http_client_stays_in_the_adapter_packages() {
        val adapterPackages = setOf("net", "horus", "engine", "tts")
        val bad = violations(coreMain) { relative, name ->
            val packageName = relative.substringAfter("dev/lattice/edge/").substringBefore("/")
            (name.startsWith("okhttp3.") || name.startsWith("okio.")) && packageName !in adapterPackages
        }
        assertEquals(
            "HTTP client outside the adapter packages (net, horus, engine, tts):\n" + bad.joinToString("\n"),
            emptyList<String>(),
            bad,
        )
    }

    @Test
    fun core_does_not_depend_on_the_terminal_view() {
        val bad = violations(coreMain) { _, name -> name.startsWith("dev.lattice.edge.tui") }
        assertEquals(":core depends on :tui:\n" + bad.joinToString("\n"), emptyList<String>(), bad)
    }

    @Test
    fun every_port_has_an_adapter_that_names_it() {
        val missing = mutableListOf<String>()
        for ((port, adapter) in ADAPTERS) {
            val declared = kotlinFiles(coreMain).any { f ->
                f.readLines().any { it.trim().startsWith("interface $port") || it.trim().startsWith("fun interface $port") }
            }
            if (!declared) {
                missing += "$port is not declared in :core"
                continue
            }
            val file = File(root, adapter)
            if (!file.isFile) {
                missing += "$port has no adapter file at $adapter"
                continue
            }
            val text = file.readText()
            val binds = text.contains(": $port") || text.contains("$port {") || text.contains("$port(")
            if (!binds) missing += "$port is not adopted in $adapter"
        }
        assertEquals("unbound ports:\n" + missing.joinToString("\n"), emptyList<String>(), missing)
    }

    @Test
    fun every_adapter_lives_outside_the_domain_policy_packages() {
        // An adapter is allowed in :app or in a :core adapter package. It must not sit in a policy
        // package, or the policy would own its own I/O.
        val policyPackages = setOf("router", "gate", "defense", "memory", "graph", "ime", "screen", "decision")
        val bad = ADAPTERS.filterValues { path ->
            path.startsWith("core/") && path.substringAfter("dev/lattice/edge/").substringBefore("/") in policyPackages
        }
        assertEquals("adapters in policy packages: " + bad, emptyMap<String, String>(), bad)
        assertTrue("the adapter table is empty", ADAPTERS.isNotEmpty())
    }

    private companion object {
        /** Port in `:core` to the one adapter file that adopts it. */
        val ADAPTERS = mapOf(
            "AssistView" to "app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt",
            "ChatEngine" to "app/src/main/kotlin/dev/lattice/edge/engine/GemmaEngine.kt",
            "DecisionEngine" to "app/src/main/kotlin/dev/lattice/edge/decision/MediaPipeDecisionEngine.kt",
            "DreamStore" to "app/src/main/kotlin/dev/lattice/edge/dream/RoomDreamStore.kt",
            "OwuiChatStore" to "app/src/main/kotlin/dev/lattice/edge/data/PersistentOwuiChatStore.kt",
            "TxtLookup" to "core/src/main/kotlin/dev/lattice/edge/horus/HorusDnsBeacon.kt",
            "Ed25519Verifier" to "app/src/main/kotlin/dev/lattice/edge/horus/DeviceHorusKey.kt",
            "Ed25519Signer" to "app/src/main/kotlin/dev/lattice/edge/horus/DeviceHorusKey.kt",
            "RefinePort" to "app/src/main/kotlin/dev/lattice/edge/ime/FieldPortImpl.kt",
            "NetworkMonitor" to "app/src/main/kotlin/dev/lattice/edge/net/AndroidNetworkMonitor.kt",
            "UserConfirmationPrompt" to "app/src/main/kotlin/dev/lattice/edge/AppGraph.kt",
            "ToolRunner" to "app/src/main/kotlin/dev/lattice/edge/tools/AndroidToolRunner.kt",
            "PcmSink" to "app/src/main/kotlin/dev/lattice/edge/tts/PcmPlayer.kt",
            "NeuralEngine" to "app/src/main/kotlin/dev/lattice/edge/tts/NeuralTts.kt",
            "PlaybackHooks" to "app/src/main/kotlin/dev/lattice/edge/tts/SpeechController.kt",
            "SpeechSynthesizer" to "app/src/main/kotlin/dev/lattice/edge/tts/AndroidTts.kt",
        )
    }
}
