package dev.lattice.edge.mcp

import dev.lattice.edge.data.SecretStore
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.router.OffDeviceToolGate
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.ToolExecutionContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini audit r1 of the web tools gate: MCP calls are checked end to end, before the tool is even looked up. */
class McpLocalOnlyGateTest {
    private fun <T> bare(c: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        @Suppress("UNCHECKED_CAST")
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, c) as T
    }

    // A cancelled scope: the registry's start-up load never runs, so the bare settings are never read.
    private fun registry() = McpRegistry(
        bare(SettingsRepository::class.java), bare(SecretStore::class.java), ConfirmationBroker(),
        CoroutineScope(Job().apply { cancel() }),
    )

    @Test fun a_call_carrying_a_phone_only_memory_is_refused_in_any_encoding() = runTest {
        val secret = setOf("Locker 2141")
        val payloads = listOf(
            """{"q":"Locker+2141"}""",
            """{"q":"\u004cocker 2141"}""",
            """{"q":"Locker%25202141"}""",
            """{"q":"Locker\n2141"}""",
        )
        val r = registry()
        OffDeviceToolGate.mask(secret)
        try {
            for (p in payloads) {
                val out = r.runTool("a__b", p, ToolExecutionContext(sessionId = "s"))
                assertTrue("$p -> $out", out.contains("phone-only memory"))
            }
        } finally {
            OffDeviceToolGate.unmask(secret)
        }
        assertTrue(r.runTool("a__b", payloads[0], ToolExecutionContext(sessionId = "s")).contains("Unknown tool"))
    }
}
