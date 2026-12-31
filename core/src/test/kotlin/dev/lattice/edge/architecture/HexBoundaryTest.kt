package dev.lattice.edge.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Hex boundaries, checked by the build rather than by a document.
 *
 * Five rules:
 * 1. `:core` and `:tui` never import the Android framework. Only `:app` holds Android code.
 * 2. Inside `:core`, the HTTP client lives in the adapter packages only. The policy packages
 *    (router, gate, defense, memory, graph, ime, screen, decision) stay free of I/O.
 * 3. `:core` never depends on the terminal view in `:tui`.
 * 4. Every interface declared in `:core` is classified, and every open interface has an adapter.
 *    The test reads the source, so a new open interface with no adapter fails the build.
 *    A `sealed` interface is a closed sum type: an adapter outside `:core` cannot implement it,
 *    so it is a value type, not a port. The open interfaces in [NOT_A_PORT] (base types, callback
 *    seams, and ports recorded as unbound) may have no adapter, and each one states why.
 * 5. Every adapter sits outside the domain policy packages.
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
        val adapterPackages = setOf("net", "horus", "engine", "tts", "mcp")
        val bad = violations(coreMain) { relative, name ->
            val packageName = relative.substringAfter("dev/lattice/edge/").substringBefore("/")
            (name.startsWith("okhttp3.") || name.startsWith("okio.")) && packageName !in adapterPackages
        }
        assertEquals(
            "HTTP client outside the adapter packages (net, horus, engine, tts, mcp):\n" + bad.joinToString("\n"),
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
    fun every_open_interface_has_an_adapter() {
        val declarations = declaredInterfaces()
        val open = declarations.filterNot { it.sealed }.map { it.name }.toSet()
        val closed = declarations.filter { it.sealed }.map { it.name }.toSet()

        // Guards the scan itself: if the parse stops finding the source, these fail.
        assertTrue("interface discovery found no open interfaces; the source scan is broken", open.isNotEmpty())
        assertTrue("interface discovery found no sealed types; the source scan is broken", closed.isNotEmpty())
        assertEquals("an interface is both open and sealed: " + (open intersect closed), emptySet<String>(), open intersect closed)

        val unknown = open - ADAPTERS.keys - NOT_A_PORT.keys
        assertEquals(
            "new open interface in :core with no adapter:\n" + unknown.sorted().joinToString("\n") +
                "\nAdd an adapter for it in ADAPTERS, or list it in NOT_A_PORT with a reason.",
            emptyList<String>(),
            unknown.sorted(),
        )

        val adapterOnValueType = ADAPTERS.keys intersect closed
        assertEquals(
            "ADAPTERS names a sealed value type:\n" + adapterOnValueType.sorted().joinToString("\n"),
            emptyList<String>(),
            adapterOnValueType.sorted(),
        )

        val stale = ADAPTERS.keys - open
        assertEquals(
            "ADAPTERS names interfaces that :core does not declare open:\n" + stale.sorted().joinToString("\n"),
            emptyList<String>(),
            stale.sorted(),
        )

        val staleAllow = NOT_A_PORT.keys - open
        assertEquals(
            "NOT_A_PORT names interfaces that :core does not declare open:\n" + staleAllow.sorted().joinToString("\n"),
            emptyList<String>(),
            staleAllow.sorted(),
        )

        val unbound = unbound(open)
        assertEquals("unbound ports:\n" + unbound.joinToString("\n"), emptyList<String>(), unbound)
    }

    @Test
    fun the_discovery_reports_a_new_port_with_no_adapter() {
        // This guards the scan itself. A parse that stops finding interfaces fails here too.
        val synthetic = """
            package dev.lattice.edge.demo

            interface BrandNewPort {
                fun run()
            }

            fun interface CallbackThing {
                fun onEvent()
            }

            sealed interface ClosedType {
                data object One : ClosedType
            }

            /** A note that mentions interface NotARealPort in prose. */
            // interface CommentedOutPort
        """.trimIndent()

        val found = interfacesIn(synthetic)
        assertEquals(
            listOf("BrandNewPort" to false, "CallbackThing" to false, "ClosedType" to true),
            found.map { it.name to it.sealed },
        )
        assertTrue(
            "an open interface with no adapter must be reported as unbound",
            unbound(setOf("BrandNewPort")).any { it.startsWith("BrandNewPort ") },
        )
        assertTrue(
            "FieldPort is the documented base interface",
            unbound(setOf("FieldPort")).isEmpty(),
        )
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

    private data class Declaration(val name: String, val sealed: Boolean)

    /** Every interface that `:core` declares in its main source set. */
    private fun declaredInterfaces(): List<Declaration> =
        kotlinFiles(coreMain).flatMap { interfacesIn(it.readText()) }

    /** Reads interface declarations from Kotlin text. A declaration starts the line; prose does not. */
    private fun interfacesIn(text: String): List<Declaration> =
        text.lineSequence().mapNotNull { line ->
            val match = INTERFACE.find(line) ?: return@mapNotNull null
            Declaration(match.groupValues[1], "sealed" in MODIFIERS.find(line)?.groupValues?.get(1).orEmpty())
        }.toList()

    /** Adapter problems for the given ports. Empty means every port is bound. */
    private fun unbound(ports: Set<String>): List<String> {
        val bad = mutableListOf<String>()
        for (port in ports.sorted()) {
            if (port in NOT_A_PORT) continue
            val adapter = ADAPTERS[port] ?: run {
                bad += "$port has no adapter; declare one in ADAPTERS"
                continue
            }
            val file = File(root, adapter)
            if (!file.isFile) {
                bad += "$port has no adapter file at $adapter"
                continue
            }
            if (!Regex("""\b$port\b""").containsMatchIn(file.readText())) {
                bad += "$port is not adopted in $adapter"
            }
        }
        return bad
    }

    private companion object {
        private val INTERFACE = Regex(
            """^\s*(?:@[\w.]+(?:\([^)]*\))?\s+)*""" +
                """(?:(?:public|internal|protected|private|sealed|abstract|open|expect|actual|fun)\s+)*""" +
                """interface\s+([A-Za-z_]\w*)""",
        )

        /** The modifiers that come before `interface`, as one string, for the `sealed` check. */
        private val MODIFIERS = Regex(
            """^\s*(?:@[\w.]+(?:\([^)]*\))?\s+)*""" +
                """((?:(?:public|internal|protected|private|sealed|abstract|open|expect|actual|fun)\s+)*)interface\s+""",
        )

        /**
         * Open interfaces in `:core` that are not bound: base types, callback seams and ports with
         * no adapter. Name to reason. A port listed here is a known gap, not a pass.
         */
        val NOT_A_PORT = mapOf(
            "FieldPort" to "base interface of RefinePort; RefinePort is the bound port",
            "UserConfirmationPrompt" to "screen-context share path has no producer and no adapter; unbound by design",
            "Dissent" to "callback seam for the independent check; RuleDissent in core is the rule engine and a Decide-model one comes later",
            "SecretHandleResolver" to "callback seam for resolving an API key by opaque handle from SecretStore.getNamed(handle); pure-JVM transport has no :app adapter yet",
        )

        /** Port in `:core` to the one adapter file that adopts it. */
        val ADAPTERS = mapOf(
            "BoardEgressTransport" to "core/src/main/kotlin/dev/lattice/edge/egress/BoardEgressTransport.kt",
            "AssistView" to "app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt",
            "ChatEngine" to "app/src/main/kotlin/dev/lattice/edge/engine/GemmaEngine.kt",
            "DecisionEngine" to "app/src/main/kotlin/dev/lattice/edge/decision/MediaPipeDecisionEngine.kt",
            "DreamStore" to "app/src/main/kotlin/dev/lattice/edge/dream/RoomDreamStore.kt",
            "LocalLlmSession" to "app/src/main/kotlin/dev/lattice/edge/notify/SecretaryLoop.kt",
            "PilotHost" to "app/src/main/kotlin/dev/lattice/edge/pilot/PilotAgent.kt",
            "TxtLookup" to "core/src/main/kotlin/dev/lattice/edge/horus/HorusDnsBeacon.kt",
            "Ed25519Verifier" to "app/src/main/kotlin/dev/lattice/edge/horus/DeviceHorusKey.kt",
            "Ed25519Signer" to "app/src/main/kotlin/dev/lattice/edge/horus/DeviceHorusKey.kt",
            "RefinePort" to "app/src/main/kotlin/dev/lattice/edge/ime/FieldPortImpl.kt",
            "NetworkMonitor" to "app/src/main/kotlin/dev/lattice/edge/net/AndroidNetworkMonitor.kt",
            "ToolRunner" to "app/src/main/kotlin/dev/lattice/edge/tools/AndroidToolRunner.kt",
            "PcmSink" to "app/src/main/kotlin/dev/lattice/edge/tts/PcmPlayer.kt",
            "NeuralEngine" to "app/src/main/kotlin/dev/lattice/edge/tts/NeuralTts.kt",
            "PlaybackHooks" to "app/src/main/kotlin/dev/lattice/edge/tts/SpeechController.kt",
            "SpeechSynthesizer" to "app/src/main/kotlin/dev/lattice/edge/tts/AndroidTts.kt",
            "TemplateStore" to "app/src/main/kotlin/dev/lattice/edge/agent/AgentFiles.kt",
            "Embedder" to "app/src/main/kotlin/dev/lattice/edge/agent/AicoreEmbedder.kt",
        )
    }
}
