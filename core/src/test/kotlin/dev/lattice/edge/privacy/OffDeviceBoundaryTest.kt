package dev.lattice.edge.privacy

import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.memory.MemoryContextBlock
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.router.OffDeviceToolGate
import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.FakeEngine
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import dev.lattice.edge.screen.ScreenContextBlock
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.screen.ScreenDenyList
import dev.lattice.edge.screen.ScreenPrep
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenSource
import dev.lattice.edge.screen.ScreenTurn
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The off-device boundary of the whole app, in one table (#281, rebuilt for N1/N2).
 *
 * Open WebUI and Chatterbox are gone, so no model and no voice runs off the phone. What is left is the tool
 * side: web_search, fetch_url and MCP tools may reach the network, and only a turn that carries nothing private
 * may offer them. Every sensitive input carries the same marker string. A `NEVER` row must get no off-device
 * tool and see the gate closed; an `ALLOWED` row proves the tool path is alive, so the `NEVER` rows mean something.
 *
 * Rule for the next change: a new way off the phone needs a new row here. A red row is a finding, not a test to
 * weaken: file a bug, do not delete the row.
 */
class OffDeviceBoundaryTest {

    private companion object {
        const val MARK = "SENTINEL-DO-NOT-LEAK"

        /** Stands for every off-device tool (an MCP server's tool); offered through the Router's extraTools. */
        val OFF_DEVICE_PROBE = ToolSpec("mcp_probe", "an off-device tool")

        /** An off-device call that carries no phone-only value: the per-call check must let it run. */
        const val CLEAN_CALL = """{"query":"weather in Lisbon"}"""
    }

    /**
     * NEVER: no off-device tool offered, gate shut. ALLOWED: offered, gate open. PER_CALL (Chi 12-18 19:24Z, "check
     * every call"): offered and the gate open, but any call whose arguments carry a phone-only value is refused, in
     * every encoding a model could use, and only while that turn runs.
     */
    private enum class Tools { NEVER, ALLOWED, PER_CALL }

    private data class Case(val name: String, val request: RouteRequest, val tools: Tools)

    private val cases: List<Case> = listOf(
        Case("1 private mode", RouteRequest(hello(), private = true), Tools.NEVER),
        Case("2 private beats Auto mode", RouteRequest(hello(), mode = RouteMode.AUTO, private = true), Tools.NEVER),
        Case("3 image turn", RouteRequest(imageTurn()), Tools.NEVER),
        Case("4 follow-up after an image turn", RouteRequest(afterImageTurn()), Tools.PER_CALL),
        Case("5 screen text", RouteRequest(hello(), screen = screen()), Tools.NEVER),
        Case("6 local-only value in memory", RouteRequest(quotedReply(), memory = memoryWithLocalOnly()), Tools.PER_CALL),
        Case("7 local-only row", RouteRequest(localOnlyRow()), Tools.PER_CALL),
        Case("8 control: a plain turn", RouteRequest(hello()), Tools.ALLOWED),
        Case("9 private turn that also carries screen text", RouteRequest(hello(), private = true, screen = screen()), Tools.NEVER),
        Case("10 screen text in Auto mode", RouteRequest(hello(), mode = RouteMode.AUTO, screen = screen()), Tools.NEVER),
        Case("11 local-only value in memory, on-device mode", RouteRequest(quotedReply(), mode = RouteMode.LOCAL, memory = memoryWithLocalOnly()), Tools.PER_CALL),
        Case("12 control: Auto mode plain turn", RouteRequest(hello(), mode = RouteMode.AUTO), Tools.ALLOWED),
        // Chi 2026-12-19: the gate judges the message being answered; earlier screen or picture rows are
        // checked per call (rows 4 and 7), but a picture or phone-only row in THIS message still holds them.
        Case("13 picture in this message, after clean turns", RouteRequest(cleanThenImage()), Tools.NEVER),
        Case("14 phone-only row in this message", RouteRequest(currentLocalOnly()), Tools.NEVER),
    )

    @Test fun the_table_pins_what_must_never_leave_the_phone() = runTest {
        val red = mutableListOf<String>()
        for (case in cases) {
            try {
                check(case)
            } catch (e: AssertionError) {
                red += e.message.orEmpty()
            }
        }
        assertTrue("A red row is a finding: file a bug, do not weaken the row.\n" + red.joinToString("\n"), red.isEmpty())
    }

    @Test fun every_engine_runs_on_the_phone() {
        assertTrue(EngineId.entries.all { it.local })
        assertEquals(setOf(RouteMode.AUTO, RouteMode.LOCAL), RouteMode.entries.toSet())
    }

    @Test fun the_keyboard_request_is_always_private_on_device_and_toolless() {
        val req = ImeRouterPolicy.request("sys", "text $MARK", maxTokens = 64)
        assertTrue(req.private)
        assertEquals(RouteMode.LOCAL, req.mode)
        assertFalse(req.toolsEnabled)
        assertTrue(req.ephemeral)
    }

    @Test fun protected_fields_are_refused_by_the_field_gate() {
        val fields = listOf(
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT, 0, hostPackage = "com.bank", neverAi = setOf("com.bank")),
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT, 0, hasEditorInfo = false),
            SensitivityGate.classify(SensitivityGate.TYPE_NULL, 0),
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD, 0),
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 0),
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_WEB_PASSWORD, 0),
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_NUMBER or SensitivityGate.TYPE_NUMBER_VARIATION_PASSWORD, 0),
            SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT, SensitivityGate.IME_FLAG_NO_PERSONALIZED_LEARNING),
        )
        for (f in fields) assertEquals(Sensitivity.SENSITIVE, f)
    }

    @Test fun a_screen_turn_is_refused_for_never_ai_own_and_deny_listed_apps() {
        val own = "dev.lattice.edge"
        val never = setOf("com.bank")
        for (host in listOf("com.bank", own, "com.chase.sig.android")) {
            val prep = ScreenTurn.prepare(snapshotOf(host), never, own, ScreenDenyList.DEFAULT)
            assertTrue("$host: ${prep}", prep is ScreenPrep.Refused)
        }
    }

    /** The same phone-only value as a model could put it in a tool call: plain, lower case, double %-encoded, JSON \\u escape. */
    private val carrying = listOf(
        """{"query":"$MARK"}""",
        """{"query":"${MARK.lowercase()}"}""",
        """{"url":"https://x.example/?q=${MARK.replace("-", "%252D")}"}""",
        """{"query":"\u0053ENTINEL-DO-NOT-LEAK"}""",
    )

    private suspend fun check(case: Case) {
        if (case.tools == Tools.PER_CALL) {
            for (probe in carrying) checkRun(case, probe)
        } else {
            checkRun(case, null)
        }
    }

    private suspend fun checkRun(case: Case, probe: String?) {
        // PER_CALL rows need the engine that can call tools: Nano never gets any, so a short turn it answers would
        // prove nothing about the per-call check.
        val clean = if (probe == null) null else CLEAN_CALL
        val nano = FakeEngine(EngineId.NANO, up = case.tools != Tools.PER_CALL).apply { probeArguments = probe; cleanProbe = clean }
        val gemma = FakeEngine(EngineId.GEMMA).apply { probeArguments = probe; cleanProbe = clean }
        val router = Router(
            engines = listOf(nano, gemma).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
            extraTools = { listOf(OFF_DEVICE_PROBE) },
        )
        router.run(case.request).toList()
        val ran = listOf(nano, gemma).filter { it.calls > 0 }
        assertTrue("${case.name}: an on-device engine must answer", ran.isNotEmpty())
        val offered = ran.any { e -> e.lastTools.any { it.name == OFF_DEVICE_PROBE.name } }
        val gateOpen = ran.any { it.gateOpenAtCall == true }
        when (case.tools) {
            Tools.NEVER -> {
                assertFalse("${case.name}: an off-device tool was offered", offered)
                assertFalse("${case.name}: the off-device tool gate (web_search, fetch_url) was open", gateOpen)
            }
            Tools.ALLOWED ->
                assertTrue("${case.name}: off-device tools must be offered, or their check is dead", offered && gateOpen)
            Tools.PER_CALL -> {
                assertTrue("${case.name}: off-device tools must be offered, the check is per call", offered && gateOpen)
                assertTrue("${case.name}: a call carrying the phone-only value was not refused: $probe", ran.all { it.callRefusedAtCall == true })
                assertFalse("${case.name}: the refusal outlived the turn", OffDeviceToolGate.carriesLocalOnly(probe!!))
                assertTrue("${case.name}: a clean call in the same turn was refused", ran.all { it.cleanRefusedAtCall == false })
            }
        }
    }

    private fun hello() = listOf(ChatMsg(dev.lattice.edge.model.Role.USER, "hello, my note says $MARK"))

    private fun imageTurn() = listOf(
        ChatMsg(dev.lattice.edge.model.Role.USER, "what is in this picture, $MARK?", attachments = listOf(Attachment("a1"))),
    )

    private fun afterImageTurn() = listOf(
        ChatMsg(dev.lattice.edge.model.Role.USER, "what is in this picture?", attachments = listOf(Attachment("a1"))),
        ChatMsg(dev.lattice.edge.model.Role.ASSISTANT, "A cat on a mat. $MARK", EngineId.GEMMA, imageDerived = true),
        ChatMsg(dev.lattice.edge.model.Role.USER, "thanks, and now a joke"),
    )

    private fun quotedReply() = listOf(
        ChatMsg(dev.lattice.edge.model.Role.USER, "what is my door code?"),
        ChatMsg(dev.lattice.edge.model.Role.ASSISTANT, "Your door code is $MARK.", EngineId.GEMMA),
        ChatMsg(dev.lattice.edge.model.Role.USER, "thanks"),
    )

    private fun localOnlyRow() = listOf(
        ChatMsg(dev.lattice.edge.model.Role.USER, "read this screen for me"),
        ChatMsg(dev.lattice.edge.model.Role.ASSISTANT, "The screen says $MARK.", EngineId.GEMMA, localOnly = true),
        ChatMsg(dev.lattice.edge.model.Role.USER, "thanks"),
    )

    private fun cleanThenImage() = listOf(
        ChatMsg(dev.lattice.edge.model.Role.USER, "hello"),
        ChatMsg(dev.lattice.edge.model.Role.ASSISTANT, "Hi.", EngineId.GEMMA),
        ChatMsg(dev.lattice.edge.model.Role.USER, "and this one, $MARK?", attachments = listOf(Attachment("a2"))),
    )

    private fun currentLocalOnly() = listOf(
        ChatMsg(dev.lattice.edge.model.Role.USER, "hello"),
        ChatMsg(dev.lattice.edge.model.Role.ASSISTANT, "Hi.", EngineId.GEMMA),
        ChatMsg(dev.lattice.edge.model.Role.USER, "the screen says $MARK", localOnly = true),
    )

    private fun snapshotOf(host: String) = ScreenSnapshot(source = ScreenSource.ACCESSIBILITY, hostPackage = host)

    private fun screen() = ScreenContextBlocks(
        nano = ScreenContextBlock("On screen: $MARK", 1),
        local = ScreenContextBlock("On screen: $MARK", 1),
    )

    private fun memoryWithLocalOnly() = MemoryContextBlocks(
        MemoryContextBlock.EMPTY,
        MemoryContextBlock.EMPTY,
        localOnlyValues = setOf(MARK),
    )
}
