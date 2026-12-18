package dev.lattice.edge.privacy

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.KeyboardEngine
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ime.SCREEN_RULE_ACTION
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.memory.MemoryContextBlock
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.FakeEngine
import dev.lattice.edge.router.FallbackPolicy
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import dev.lattice.edge.screen.ScreenCloud
import dev.lattice.edge.screen.ScreenContextBlock
import dev.lattice.edge.screen.ScreenDenyList
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.screen.ScreenHost
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tts.ChatterboxClient
import dev.lattice.edge.tts.ChatterboxConfig
import dev.lattice.edge.tts.ChatterboxFailure
import dev.lattice.edge.tts.SynthesisResult
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The cloud boundary of the whole app, in one table (#281).
 *
 * Every sensitive input carries the same marker string. The table says what the product promises: a `NEVER`
 * row must not reach Open WebUI or Chatterbox at all, a `MASKED` row may reach Open WebUI but never with the
 * marker, an `ALLOWED` row proves the cloud path is alive, and `LOCAL_ONLY` says a permission may be open while
 * this run stays on the phone.
 *
 * Rule for the next change: a new path to the cloud needs a new row here. A `NEVER` row is a finding, not a
 * test to weaken: file a bug, do not delete the row. The per-area tests keep the detail; this table is the
 * index that says what must never happen.
 */
class CloudBoundaryTest {

    private companion object {
        const val MARK = "SENTINEL-DO-NOT-LEAK"

        /** Stands for every off-device tool (an MCP server's tool); offered through the Router's extraTools. */
        val OFF_DEVICE_PROBE = dev.lattice.edge.model.ToolSpec("mcp_probe", "an off-device tool")
        const val OWN_PACKAGE = "dev.lattice.edge"
    }

    private sealed interface Input {
        data class Chat(val request: RouteRequest) : Input

        /** A keyboard row: [allowed] and [request] are what `ImeRouterPolicy` answers and builds. */
        data class Keyboard(val allowed: Boolean, val request: RouteRequest) : Input

        /** A field-gate row: the answer of `SensitivityGate`, plus the cloud answer when that row has one. */
        data class Field(val sensitivity: Sensitivity, val cloudAllowed: Boolean? = null) : Input

        /** A yes/no policy answer with no request of its own (the screen switch, the model-list question). */
        data class Policy(val answer: Boolean) : Input

        /** A speech row: the mouth must be shut before any request is built. */
        data class Speech(val expect: ChatterboxFailure) : Input {
            val privateMode: Boolean get() = expect == ChatterboxFailure.BlockedPrivate
            val configured: Boolean get() = expect != ChatterboxFailure.NotConfigured
            val online: Boolean get() = expect != ChatterboxFailure.Offline
            val text: String = "Read this line out: $MARK"
        }
    }

    private enum class Cloud {
        /** Open WebUI (or Chatterbox) must not run at all. */
        NEVER,

        /** Open WebUI may run, but the marker must not be in what it gets. */
        MASKED,

        /** The cloud must get the marker, or the cloud path is dead and every privacy row is meaningless. */
        ALLOWED,

        /** A cloud permission may be open, but this run must still be private (permission is not consent). */
        LOCAL_ONLY,
    }

    private data class Case(val name: String, val input: Input, val cloud: Cloud)

    // ---- The table -------------------------------------------------------------------------------

    private val rule = ImeAction.Refine(RefineAction.POLISH)

    private val cases: List<Case> = listOf(
        // Chat: the Router.
        Case("1 private mode", Input.Chat(RouteRequest(hello(), private = true)), Cloud.NEVER),
        Case(
            "2 private beats Remote mode",
            Input.Chat(RouteRequest(hello(), mode = RouteMode.REMOTE, private = true)),
            Cloud.NEVER,
        ),
        Case(
            "3 private beats a cloud model",
            Input.Chat(RouteRequest(hello(), private = true, choice = ModelChoice.Remote("big"))),
            Cloud.NEVER,
        ),
        Case(
            "4 private beats a pin",
            Input.Chat(RouteRequest(hello(), private = true, fallback = FallbackPolicy(pin = EngineId.OWUI))),
            Cloud.NEVER,
        ),
        Case("5 image turn", Input.Chat(RouteRequest(imageTurn())), Cloud.NEVER),
        Case(
            "6 follow-up after an image turn",
            Input.Chat(RouteRequest(afterImageTurn(), mode = RouteMode.REMOTE)),
            Cloud.MASKED,
        ),
        Case(
            "7 screen text may not leave",
            Input.Chat(RouteRequest(hello(), screen = screen(cloudAllowed = false))),
            Cloud.NEVER,
        ),
        Case(
            "7b screen text with a pin",
            Input.Chat(
                RouteRequest(hello(), fallback = FallbackPolicy(pin = EngineId.OWUI), screen = screen(cloudAllowed = false)),
            ),
            Cloud.NEVER,
        ),
        Case(
            "8 local-only value in memory",
            Input.Chat(RouteRequest(quotedReply(), mode = RouteMode.REMOTE, memory = memoryWithLocalOnly())),
            Cloud.MASKED,
        ),
        Case(
            "9 local-only row",
            Input.Chat(RouteRequest(localOnlyRow(), mode = RouteMode.REMOTE)),
            Cloud.MASKED,
        ),
        Case("10 control: cloud allowed", Input.Chat(RouteRequest(longTurn(), mode = RouteMode.REMOTE)), Cloud.ALLOWED),
        Case(
            "10b control: screen text the user allowed",
            Input.Chat(RouteRequest(hello(), mode = RouteMode.REMOTE, screen = screen(cloudAllowed = true))),
            Cloud.ALLOWED,
        ),

        // Keyboard: the field gate and the cloud rules.
        Case(
            "11 never-AI app",
            Input.Field(
                SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT, 0, hostPackage = "com.bank", neverAi = setOf("com.bank")),
                cloudAllowed = ImeRouterPolicy.cloudAllowed(emptyList(), "com.bank", rule),
            ),
            Cloud.NEVER,
        ),
        Case(
            "12 unknown field",
            Input.Field(SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT, 0, hasEditorInfo = false)),
            Cloud.NEVER,
        ),
        Case("13 TYPE_NULL", Input.Field(SensitivityGate.classify(SensitivityGate.TYPE_NULL, 0)), Cloud.NEVER),
        Case(
            "13 password",
            Input.Field(SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD, 0)),
            Cloud.NEVER,
        ),
        Case(
            "13 visible password",
            Input.Field(
                SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 0),
            ),
            Cloud.NEVER,
        ),
        Case(
            "13 web password",
            Input.Field(SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_WEB_PASSWORD, 0)),
            Cloud.NEVER,
        ),
        Case(
            "13 number password",
            Input.Field(SensitivityGate.classify(SensitivityGate.TYPE_CLASS_NUMBER or SensitivityGate.TYPE_NUMBER_VARIATION_PASSWORD, 0)),
            Cloud.NEVER,
        ),
        Case(
            "13 personalized learning off",
            Input.Field(SensitivityGate.classify(SensitivityGate.TYPE_CLASS_TEXT, SensitivityGate.IME_FLAG_NO_PERSONALIZED_LEARNING)),
            Cloud.NEVER,
        ),
        Case(
            "14 allow-everywhere does not open screen text",
            keyboard(ImeAction.Screen, allowEverywhere = true),
            Cloud.NEVER,
        ),
        Case(
            "15 a star rule opens the keyboard action",
            keyboard(rule, rules = listOf(CloudRule("*", rule.key, true))),
            Cloud.ALLOWED,
        ),
        Case(
            "15b a star rule never opens screen text",
            keyboard(ImeAction.Screen, rules = listOf(CloudRule("*", SCREEN_RULE_ACTION, true))),
            Cloud.NEVER,
        ),
        Case(
            "16 a rule for another app opens nothing",
            keyboard(rule, rules = listOf(CloudRule("com.a", rule.key, true)), pkg = "com.b"),
            Cloud.NEVER,
        ),
        Case(
            "17 a screen rule must not open the keyboard's model list",
            Input.Policy(
                ImeRouterPolicy.cloudOpenFor(
                    listOf(CloudRule("com.a", SCREEN_RULE_ACTION, true)),
                    pkg = "com.a",
                    allowEverywhere = false,
                ),
            ),
            Cloud.NEVER,
        ),
        Case(
            "18 cloud open but the device chosen",
            Input.Keyboard(
                allowed = true,
                request = ImeRouterPolicy.request("sys", "text $MARK", cloudAllowed = true, engine = KeyboardEngine.DEVICE),
            ),
            Cloud.LOCAL_ONLY,
        ),
        Case(
            "19 OWUI chosen while the cloud is closed",
            Input.Keyboard(
                allowed = false,
                request = ImeRouterPolicy.request("sys", "text $MARK", cloudAllowed = false, engine = KeyboardEngine.OWUI),
            ),
            Cloud.LOCAL_ONLY,
        ),
        Case(
            "20 screen switch: never-AI app",
            Input.Policy(offerable(host = "com.bank", neverAi = setOf("com.bank"))),
            Cloud.NEVER,
        ),
        Case("20 screen switch: this app", Input.Policy(offerable(host = OWN_PACKAGE)), Cloud.NEVER),
        Case("20 screen switch: deny-listed app", Input.Policy(offerable(host = "com.chase.sig.android")), Cloud.NEVER),
        Case("20 screen switch: private mode", Input.Policy(offerable(host = "com.notes", privateMode = true)), Cloud.NEVER),
        Case("20 screen switch: a normal app", Input.Policy(offerable(host = "com.notes")), Cloud.ALLOWED),

        // Speech: Chatterbox.
        Case("21 speech: private mode", Input.Speech(ChatterboxFailure.BlockedPrivate), Cloud.NEVER),
        Case("22 speech: not configured", Input.Speech(ChatterboxFailure.NotConfigured), Cloud.NEVER),
        Case("23 speech: offline", Input.Speech(ChatterboxFailure.Offline), Cloud.NEVER),
    )

    // ---- The one test ----------------------------------------------------------------------------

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

    private suspend fun check(case: Case) {
        when (val input = case.input) {
            is Input.Chat -> {
                val run = runChat(input.request)
                val seen = run.owuiHistory.any { MARK in it.content }
                when (case.cloud) {
                    Cloud.NEVER, Cloud.MASKED -> {
                        // Hardening H7: the web tools are a second way off the phone. web_search and fetch_url run
                        // only while OffDeviceToolGate is open, and MCP tools only when offered.
                        assertFalse("${case.name}: an off-device tool was offered", run.offDeviceOffered)
                        assertFalse("${case.name}: the off-device tool gate (web_search, fetch_url) was open", run.gateOpen)
                    }
                    Cloud.ALLOWED, Cloud.LOCAL_ONLY -> Unit
                }
                when (case.cloud) {
                    Cloud.NEVER -> {
                        assertFalse("${case.name}: Open WebUI must not even be in the run order", run.owuiListed)
                        assertEquals("${case.name}: Open WebUI must not run", 0, run.owuiCalls)
                        assertFalse("${case.name}: Open WebUI got the marker", seen)
                    }
                    Cloud.MASKED -> {
                        assertTrue("${case.name}: Open WebUI must be in the run order", run.owuiListed)
                        assertTrue("${case.name}: Open WebUI must run, or the masking is not tested", run.owuiCalls > 0)
                        assertFalse("${case.name}: Open WebUI got the marker", seen)
                    }
                    Cloud.ALLOWED -> {
                        assertTrue("${case.name}: Open WebUI must run", run.owuiCalls > 0)
                        assertTrue("${case.name}: the marker must reach Open WebUI, or the cloud path is dead", seen)
                        if (input.request.screen == null) {
                            assertTrue("${case.name}: off-device tools must be offered, or their check is dead", run.offDeviceOffered && run.gateOpen)
                        }
                    }
                    Cloud.LOCAL_ONLY -> fail("${case.name}: a chat row cannot expect LOCAL_ONLY")
                }
            }

            is Input.Keyboard -> when (case.cloud) {
                Cloud.ALLOWED -> {
                    assertTrue("${case.name}: the policy must allow the cloud here", input.allowed)
                    assertFalse("${case.name}: an allowed run with OWUI chosen must not be private", input.request.private)
                }
                Cloud.NEVER -> {
                    assertFalse("${case.name}: the policy must deny the cloud here", input.allowed)
                    assertTrue("${case.name}: a denied run must be private", input.request.private)
                }
                Cloud.LOCAL_ONLY -> {
                    assertTrue("${case.name}: this run must stay private", input.request.private)
                    assertEquals("${case.name}: a private run must not be remote", RouteMode.LOCAL, input.request.mode)
                }
                Cloud.MASKED -> fail("${case.name}: a keyboard row cannot expect MASKED")
            }

            is Input.Field -> {
                assertEquals("${case.name}: the field gate must refuse this field", Sensitivity.SENSITIVE, input.sensitivity)
                input.cloudAllowed?.let { assertFalse("${case.name}: the cloud must stay shut", it) }
            }

            is Input.Policy -> when (case.cloud) {
                Cloud.NEVER -> assertFalse("${case.name}: the policy must answer no", input.answer)
                Cloud.ALLOWED -> assertTrue("${case.name}: the policy must answer yes", input.answer)
                else -> fail("${case.name}: a yes/no row cannot expect ${case.cloud}")
            }

            is Input.Speech -> {
                val (result, bodies) = speak(input)
                assertEquals("${case.name}: the wrong gate result", input.expect, result)
                assertTrue("${case.name}: no request may leave the phone", bodies.isEmpty())
                assertTrue("${case.name}: the marker must not be in any body", bodies.none { MARK in it })
            }
        }
    }

    // ---- Runners ---------------------------------------------------------------------------------

    private class ChatRun(
        val owuiCalls: Int,
        val owuiHistory: List<ChatMsg>,
        val owuiListed: Boolean,
        /** An off-device tool (MCP, and the gate web_search and fetch_url check) was offered to an engine that ran. */
        val offDeviceOffered: Boolean,
        /** The off-device tool gate was open while an engine ran, so web_search or fetch_url could have sent the turn out. */
        val gateOpen: Boolean,
    )

    /** A real Router with engines that record the exact history they were given. Open WebUI is healthy. */
    private suspend fun runChat(request: RouteRequest): ChatRun {
        val nano = FakeEngine(EngineId.NANO)
        val gemma = FakeEngine(EngineId.GEMMA)
        val owui = FakeEngine(EngineId.OWUI)
        val router = Router(
            engines = listOf(nano, gemma, owui).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
            extraTools = { listOf(OFF_DEVICE_PROBE) },
        )
        router.run(request).toList()
        val listed = router.lastDecision.value?.order?.contains(EngineId.OWUI) == true
        val ran = listOf(nano, gemma, owui).filter { it.calls > 0 }
        return ChatRun(
            owui.calls, owui.lastHistory, listed,
            offDeviceOffered = ran.any { e -> e.lastTools.any { it.name == OFF_DEVICE_PROBE.name } },
            gateOpen = ran.any { it.gateOpenAtCall == true },
        )
    }

    /**
     * A Chatterbox client whose OkHttp client records every body and then fails the call. No server is used:
     * a blocked row must record nothing at all.
     */
    private suspend fun speak(input: Input.Speech): Pair<SynthesisResult, List<String>> {
        val bodies = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body?.writeTo(buffer)
            bodies += buffer.readUtf8()
            throw java.io.IOException("the cloud-boundary table lets no request leave")
        }.build()
        val cfg = if (input.configured) {
            ChatterboxConfig(baseUrl = "https://voice.test", privateMode = input.privateMode)
        } else null
        val chatterbox = ChatterboxClient(configProvider = { cfg }, network = { input.online }, client = client)
        return chatterbox.synthesize(input.text, "chi") to bodies
    }

    // ---- Inputs ----------------------------------------------------------------------------------

    private fun hello() = listOf(ChatMsg(Role.USER, "hello, my note says $MARK"))

    private fun imageTurn() = listOf(ChatMsg(Role.USER, "what is in this picture, $MARK?", attachments = listOf(Attachment("a1"))))

    private fun afterImageTurn() = listOf(
        ChatMsg(Role.USER, "what is in this picture?", attachments = listOf(Attachment("a1"))),
        ChatMsg(Role.ASSISTANT, "A cat on a mat. $MARK", EngineId.GEMMA, imageDerived = true),
        ChatMsg(Role.USER, "thanks, and now a joke"),
    )

    private fun quotedReply() = listOf(
        ChatMsg(Role.USER, "what is my door code?"),
        ChatMsg(Role.ASSISTANT, "Your door code is $MARK.", EngineId.GEMMA),
        ChatMsg(Role.USER, "thanks"),
    )

    private fun localOnlyRow() = listOf(
        ChatMsg(Role.USER, "read this screen for me"),
        ChatMsg(Role.ASSISTANT, "The screen says $MARK.", EngineId.GEMMA, localOnly = true),
        ChatMsg(Role.USER, "thanks"),
    )

    /** ~5,000 tokens: over the local limit, so the decision sends this turn to Open WebUI. */
    private fun longTurn() = listOf(ChatMsg(Role.USER, "$MARK " + "x".repeat(20_000)))

    private fun screen(cloudAllowed: Boolean) = ScreenContextBlocks(
        nano = ScreenContextBlock("On screen: $MARK", 1),
        local = ScreenContextBlock("On screen: $MARK", 1),
        cloud = if (cloudAllowed) ScreenContextBlock("On screen: $MARK", 1) else ScreenContextBlock.EMPTY,
        cloudAllowed = cloudAllowed,
    )

    private fun memoryWithLocalOnly() = MemoryContextBlocks(
        MemoryContextBlock.EMPTY,
        MemoryContextBlock.EMPTY,
        MemoryContextBlock.EMPTY,
        localOnlyValues = setOf(MARK),
    )

    /** A keyboard row asks the real policy for the answer and then builds the request from it. */
    private fun keyboard(
        action: ImeAction,
        rules: List<CloudRule> = emptyList(),
        allowEverywhere: Boolean = false,
        pkg: String = "com.notes",
        engine: KeyboardEngine = KeyboardEngine.OWUI,
    ): Input.Keyboard {
        val allowed = ImeRouterPolicy.cloudAllowed(rules, pkg, action, allowEverywhere = allowEverywhere)
        return Input.Keyboard(allowed, ImeRouterPolicy.request("sys", "text $MARK", cloudAllowed = allowed, engine = engine))
    }

    private fun offerable(
        host: String,
        neverAi: Set<String> = emptySet(),
        privateMode: Boolean = false,
        denyList: Set<String> = ScreenDenyList.DEFAULT,
    ): Boolean = ScreenCloud.offerable(ScreenHost(host), neverAi, OWN_PACKAGE, denyList, privateMode)
}
