package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeRouterPolicyTest {
    private class Counting(override val id: EngineId) : ChatEngine {
        var calls = 0
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> {
            calls++; return flowOf(ChatEvent.Token("ok"), ChatEvent.Done)
        }
    }

    @Test fun no_rule_means_private() = runTest {
        val owui = Counting(EngineId.OWUI); val gemma = Counting(EngineId.GEMMA)
        val router = Router(mapOf(EngineId.OWUI to owui, EngineId.GEMMA to gemma), { true }, emptyList())
        val allowed = ImeRouterPolicy.cloudAllowed(emptyList(), "com.app", ImeAction.Refine(RefineAction.POLISH))
        val req = ImeRouterPolicy.request("s", "u", allowed)
        assertTrue(req.private); assertFalse(req.toolsEnabled); assertTrue(req.ephemeral)
        assertEquals("private: on-device only", router.decide(req).reason)
        router.run(req).toList()
        assertEquals(0, owui.calls); assertEquals(1, gemma.calls)
    }

    @Test fun rule_allows_cloud_only_for_matching_pkg_and_action() {
        val rules = listOf(CloudRule("com.app", "POLISH", true), CloudRule("com.off", "POLISH", false))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Refine(RefineAction.POLISH)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Refine(RefineAction.TIGHTEN)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.other", ImeAction.Refine(RefineAction.POLISH)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.off", ImeAction.Refine(RefineAction.POLISH)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Refine(RefineAction.POLISH), savedAllowsCloud = false))
        assertTrue(ImeRouterPolicy.request("s", "u", true).private) // the device choice never opens the cloud
        assertFalse(ImeRouterPolicy.request("s", "u", true, KeyboardEngine.OWUI).private)
    }

    private val polish = ImeAction.Refine(RefineAction.POLISH)

    private fun routers() = Triple(Counting(EngineId.OWUI), Counting(EngineId.GEMMA), Counting(EngineId.NANO))

    private fun router(owui: Counting, gemma: Counting, nano: Counting) =
        Router(mapOf(EngineId.OWUI to owui, EngineId.GEMMA to gemma, EngineId.NANO to nano), { true }, emptyList())

    @Test fun rule_off_and_flag_off_is_private_whatever_the_choice_and_owui_is_never_called() = runTest {
        for (engine in KeyboardEngine.entries) {
            val (owui, gemma, nano) = routers()
            val allowed = ImeRouterPolicy.cloudAllowed(emptyList(), "com.app", polish, allowEverywhere = false)
            assertFalse(allowed)
            val req = ImeRouterPolicy.request("s", "u", allowed, engine, "model-x")
            assertTrue(req.private)
            assertEquals(RouteMode.LOCAL, req.mode)
            assertEquals(ModelChoice.Auto, req.choice)
            val r = router(owui, gemma, nano)
            assertEquals("private: on-device only", r.decide(req).reason)
            assertFalse(EngineId.OWUI in r.decide(req).order)
            r.run(req).toList()
            assertEquals(0, owui.calls)
        }
    }

    @Test fun flag_on_with_owui_choice_puts_owui_first_with_local_fallback() = runTest {
        val (owui, gemma, nano) = routers()
        val allowed = ImeRouterPolicy.cloudAllowed(emptyList(), "com.any", polish, allowEverywhere = true)
        assertTrue(allowed)
        val req = ImeRouterPolicy.request("s", "u", allowed, KeyboardEngine.OWUI, "model-x")
        assertFalse(req.private)
        assertEquals(RouteMode.REMOTE, req.mode)
        assertEquals(ModelChoice.Remote("model-x"), req.choice)
        assertFalse(req.toolsEnabled); assertTrue(req.ephemeral)
        val order = router(owui, gemma, nano).decide(req).order
        assertEquals(EngineId.OWUI, order.first())
        assertTrue(EngineId.GEMMA in order && EngineId.NANO in order)
        router(owui, gemma, nano).run(req).toList()
        assertEquals(1, owui.calls); assertEquals(0, gemma.calls)
    }

    @Test fun owui_choice_without_a_model_pick_uses_the_app_default() {
        val req = ImeRouterPolicy.request("s", "u", true, KeyboardEngine.OWUI, remoteModel = null)
        assertEquals(RouteMode.REMOTE, req.mode)
        assertEquals(ModelChoice.Auto, req.choice)
    }

    @Test fun owui_falls_back_to_local_when_it_fails() = runTest {
        val failing = object : ChatEngine {
            override val id = EngineId.OWUI
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flowOf(ChatEvent.Error("down"))
        }
        val gemma = Counting(EngineId.GEMMA)
        val r = Router(mapOf(EngineId.OWUI to failing, EngineId.GEMMA to gemma), { true }, emptyList())
        r.run(ImeRouterPolicy.request("s", "u", true, KeyboardEngine.OWUI)).toList()
        assertEquals(1, gemma.calls)
    }

    @Test fun flag_on_with_device_choice_stays_on_the_phone() = runTest {
        val (owui, gemma, nano) = routers()
        val req = ImeRouterPolicy.request("s", "u", true, KeyboardEngine.DEVICE, "model-x")
        assertTrue(req.private)
        assertEquals(RouteMode.LOCAL, req.mode)
        assertEquals(ModelChoice.Auto, req.choice)
        assertEquals(req, ImeRouterPolicy.request("s", "u", true, remoteModel = "model-x"))
        assertFalse(EngineId.OWUI in router(owui, gemma, nano).decide(req).order)
        router(owui, gemma, nano).run(req).toList()
        assertEquals(0, owui.calls)
    }

    @Test fun flag_on_with_device_choice_never_reaches_owui_even_with_no_local_engine_ready() = runTest {
        val owui = Counting(EngineId.OWUI)
        val r = Router(mapOf(EngineId.OWUI to owui), { true }, emptyList())
        r.run(ImeRouterPolicy.request("s", "u", true, KeyboardEngine.DEVICE)).toList()
        assertEquals(0, owui.calls)
    }

    @Test fun per_app_rule_works_without_the_flag() = runTest {
        val rules = listOf(CloudRule("com.app", "POLISH", true))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", polish, allowEverywhere = false))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.other", polish, allowEverywhere = false))
        val (owui, gemma, nano) = routers()
        router(owui, gemma, nano).run(ImeRouterPolicy.request("s", "u", true, KeyboardEngine.OWUI)).toList()
        assertEquals(1, owui.calls)
    }

    @Test fun saved_prompt_with_allow_cloud_false_stays_private_even_with_the_flag() {
        val saved = ImeAction.Saved("p1")
        assertFalse(ImeRouterPolicy.cloudAllowed(listOf(CloudRule("*", "SAVED:p1", true)), "com.app", saved, savedAllowsCloud = false, allowEverywhere = true))
        assertTrue(ImeRouterPolicy.cloudAllowed(emptyList(), "com.app", saved, savedAllowsCloud = true, allowEverywhere = true))
    }

    @Test fun the_saved_rule_opens_every_library_prompt_for_that_app_only() {
        val rules = listOf(CloudRule("com.app", SAVED_RULE_ACTION, true))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Saved("a"), savedAllowsCloud = true))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Saved("b"), savedAllowsCloud = true))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.other", ImeAction.Saved("a"), savedAllowsCloud = true))
        // It covers saved prompts only, never a built-in action.
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", polish))
        // A prompt kept on the phone still beats the rule.
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Saved("a"), savedAllowsCloud = false))
        // Switched off, it opens nothing.
        assertFalse(ImeRouterPolicy.cloudAllowed(listOf(CloudRule("com.app", SAVED_RULE_ACTION, false)), "com.app", ImeAction.Saved("a"), savedAllowsCloud = true))
    }

    @Test fun the_flag_covers_every_action_but_is_off_by_default() {
        val actions = listOf(
            ImeAction.Refine(RefineAction.TIGHTEN), polish, ImeAction.Refine(RefineAction.DECONSTRUCT),
            ImeAction.MacroRun, ImeAction.ToneLength, ImeAction.Translate, ImeAction.Saved("x"),
        )
        actions.forEach {
            assertTrue(ImeRouterPolicy.cloudAllowed(emptyList(), "any.pkg", it, allowEverywhere = true))
            assertFalse(ImeRouterPolicy.cloudAllowed(emptyList(), "any.pkg", it))
        }
    }

    @Test fun cloud_open_for_needs_the_flag_or_a_rule_for_that_host() {
        val rules = listOf(CloudRule("com.app", "POLISH", true), CloudRule("com.off", "POLISH", false))
        assertTrue(ImeRouterPolicy.cloudOpenFor(rules, "com.app", false))
        assertFalse(ImeRouterPolicy.cloudOpenFor(rules, "com.off", false))
        assertFalse(ImeRouterPolicy.cloudOpenFor(rules, "com.other", false))
        assertTrue(ImeRouterPolicy.cloudOpenFor(emptyList(), "com.other", true))
    }

    @Test fun private_mode_beats_allow_everywhere_and_a_matching_rule() {
        val polish = ImeAction.Refine(RefineAction.POLISH)
        val rules = listOf(CloudRule("com.app", "POLISH", true), CloudRule("*", SAVED_RULE_ACTION, true))
        assertFalse(ImeRouterPolicy.cloudAllowed(emptyList(), "com.app", polish, allowEverywhere = true, privateMode = true))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", polish, privateMode = true))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Saved("a"), savedAllowsCloud = true, allowEverywhere = true, privateMode = true))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", polish, privateMode = false))
    }

    @Test fun cloud_open_for_is_false_when_private() {
        val rules = listOf(CloudRule("com.app", "POLISH", true))
        assertFalse(ImeRouterPolicy.cloudOpenFor(rules, "com.app", false, privateMode = true))
        assertFalse(ImeRouterPolicy.cloudOpenFor(emptyList(), "com.other", true, privateMode = true))
        assertTrue(ImeRouterPolicy.cloudOpenFor(rules, "com.app", false, privateMode = false))
    }

    @Test fun log_words_say_private_only_when_it_applied() {
        assertEquals("cloud=denied; choice=owui; private=on", ImeRouterPolicy.logWords(false, KeyboardEngine.OWUI, privateMode = true))
        assertEquals("cloud=denied; choice=owui", ImeRouterPolicy.logWords(false, KeyboardEngine.OWUI))
    }

    @Test fun log_words_carry_no_text_or_app() {
        assertEquals("cloud=denied; choice=device", ImeRouterPolicy.logWords(false, KeyboardEngine.DEVICE))
        assertEquals("cloud=allowed; choice=owui", ImeRouterPolicy.logWords(true, KeyboardEngine.OWUI))
    }

    @Test fun engine_choice_decodes_safely() {
        assertEquals(KeyboardEngine.DEVICE, KeyboardEngine.decode(null))
        assertEquals(KeyboardEngine.DEVICE, KeyboardEngine.decode("junk"))
        assertEquals(KeyboardEngine.OWUI, KeyboardEngine.decode(KeyboardEngine.OWUI.name))
    }

    @Test fun an_explicit_rule_for_this_app_shuts_the_cloud_even_against_the_flag_and_a_wildcard() {
        val rules = listOf(CloudRule("com.app", "POLISH", false), CloudRule("*", "POLISH", true))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", polish, allowEverywhere = true))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.other", polish))
    }

    @Test fun the_switch_reads_the_permission_the_policy_gives() {
        val rules = listOf(CloudRule("com.app", "POLISH", true))
        assertTrue(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf("POLISH")))
        assertFalse(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf("TIGHTEN")))
        // The global flag opens an action that has no rule of its own.
        assertTrue(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf("TIGHTEN"), allowEverywhere = true))
        // A wildcard rule opens an action for every package.
        assertTrue(ImeRouterPolicy.appRuleAllowed(listOf(CloudRule("*", "POLISH", true)), "com.app", listOf("POLISH")))
        // An explicit off row shuts it, even against that wildcard.
        assertFalse(
            ImeRouterPolicy.appRuleAllowed(
                listOf(CloudRule("*", "POLISH", true), CloudRule("com.app", "POLISH", false)),
                "com.app",
                listOf("POLISH"),
            )
        )
    }

    @Test fun the_saved_wildcard_row_decides_for_every_saved_prompt_of_that_app() {
        val rules = listOf(CloudRule("com.app", SAVED_RULE_ACTION, true))
        assertTrue(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf(SAVED_RULE_ACTION)))
        assertFalse(ImeRouterPolicy.appRuleAllowed(rules, "com.other", listOf(SAVED_RULE_ACTION)))
    }

    @Test fun the_keyboard_actions_are_the_ones_the_switch_shows() {
        assertEquals(
            listOf("TIGHTEN", "POLISH", "DECONSTRUCT", "MACRO", "TONE_LENGTH", "TRANSLATE", SAVED_RULE_ACTION),
            ImeRouterPolicy.KEYBOARD_RULE_ACTIONS,
        )
    }

    @Test fun screen_text_is_never_opened_by_the_flag_or_a_wildcard_row() {
        val wildcard = listOf(CloudRule("*", SCREEN_RULE_ACTION, true))
        assertFalse(ImeRouterPolicy.appRuleAllowed(wildcard, "com.app", listOf(SCREEN_RULE_ACTION), allowEverywhere = true))
        assertFalse(ImeRouterPolicy.appRuleAllowed(emptyList(), "com.app", listOf(SCREEN_RULE_ACTION), allowEverywhere = true))
        assertTrue(ImeRouterPolicy.appRuleAllowed(listOf(CloudRule("com.app", SCREEN_RULE_ACTION, true)), "com.app", listOf(SCREEN_RULE_ACTION)))
        assertFalse(ImeRouterPolicy.appRuleAllowed(listOf(CloudRule("com.app", SCREEN_RULE_ACTION, false)), "com.app", listOf(SCREEN_RULE_ACTION)))
    }

    @Test fun a_row_for_another_action_cannot_open_screen_text() {
        val rules = listOf(CloudRule("com.app", "POLISH", true))
        assertFalse(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf("POLISH", SCREEN_RULE_ACTION), allowEverywhere = true))
        assertFalse(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf(SCREEN_RULE_ACTION, "POLISH"), allowEverywhere = true))
    }

    @Test fun the_first_key_with_a_row_of_its_own_decides() {
        val rules = listOf(CloudRule("com.app", "SAVED:p1", false), CloudRule("com.app", SAVED_RULE_ACTION, true))
        assertFalse(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf("SAVED:p1", SAVED_RULE_ACTION)))
        assertTrue(ImeRouterPolicy.appRuleAllowed(rules, "com.app", listOf(SAVED_RULE_ACTION, "SAVED:p1")))
    }

    @Test fun library_prompts_read_the_one_row_the_switch_writes() {
        val rules = listOf(CloudRule("com.app", SAVED_RULE_ACTION, true))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Saved("p1"), savedAllowsCloud = true))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.other", ImeAction.Saved("p1"), savedAllowsCloud = true))
        // The per-prompt form is written by nobody and read by nobody, so the switch and the policy agree.
        assertFalse(ImeRouterPolicy.cloudAllowed(listOf(CloudRule("com.app", "SAVED:p1", true)), "com.app", ImeAction.Saved("p1"), savedAllowsCloud = true))
    }

    @Test fun cloud_open_for_follows_the_explicit_off_row() {
        val allOff = ImeRouterPolicy.KEYBOARD_RULE_ACTIONS.map { CloudRule("com.app", it, false) }
        // Every action of that app is off: the cloud is closed for it, flag or not.
        assertFalse(ImeRouterPolicy.cloudOpenFor(allOff, "com.app", true))
        // One action off leaves the other actions open while the flag is on.
        assertTrue(ImeRouterPolicy.cloudOpenFor(listOf(CloudRule("com.app", "POLISH", false)), "com.app", true))
    }
}
