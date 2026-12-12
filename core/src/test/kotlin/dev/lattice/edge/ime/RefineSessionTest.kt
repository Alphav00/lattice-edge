package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The refine run without a keyboard in it (Phase 1 of the keyboard-free plan).
 *
 * Every case here runs on the JVM: no Android, no device, no engine beyond a fake.
 */
class RefineSessionTest {
    private class Counting(override val id: EngineId, private val reply: String = "rewritten") : ChatEngine {
        var calls = 0
        var lastUser: String? = null
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> {
            calls++
            lastUser = history.last { it.role == Role.USER }.content
            return flowOf(ChatEvent.Token(reply), ChatEvent.Done)
        }
    }

    /** A host that owns one buffer of text, the way a keyboard field does. */
    private class FakePort(
        var buffer: String = "The quick brown fox jumps over the lazy dog.",
        var selStart: Int = -1,
        var selEnd: Int = -1,
        var editor: EditorIdentity? = EditorIdentity("com.test.app", 7),
        var pkg: String? = "com.test.app",
        var beforeText: String? = null,
        var afterText: String? = null,
    ) : RefinePort {
        var beforeCalls = 0
        var afterCalls = 0
        var selectedCalls = 0
        var committed: String? = null
        override fun beginBatchEdit() = true
        override fun endBatchEdit() = true
        override fun currentEditor() = editor
        override fun selected(): String? {
            selectedCalls++
            val a = minOf(selStart, selEnd)
            val b = maxOf(selStart, selEnd)
            return if (a >= 0 && b > a) buffer.substring(a, b) else null
        }
        override fun before(n: Int): String? {
            beforeCalls++
            return beforeText
        }
        override fun after(n: Int): String? {
            afterCalls++
            return afterText
        }
        override fun hostPackage() = pkg
        override fun readRange(start: Int, end: Int): String? =
            if (start < 0 || end < start || end > buffer.length) null else buffer.substring(start, end)
        override fun setSelection(start: Int, end: Int) = true
        override fun commitText(text: String): Boolean {
            committed = text
            return true
        }
    }

    private fun router(vararg engines: ChatEngine) =
        Router(engines.associateBy { it.id }, { true }, emptyList())

    private fun req(
        selectionStart: Int = -1,
        selectionEnd: Int = -1,
        scope: RefineScope = RefineScope.AUTO,
        sensitivity: Sensitivity = Sensitivity.NORMAL,
        savedAllowsCloud: Boolean = false,
    ) = RefineRequest(
        sensitivity = sensitivity,
        spec = PromptBuilder.Spec(refine = RefineAction.POLISH),
        action = ImeAction.Refine(RefineAction.POLISH),
        selectionStart = selectionStart,
        selectionEnd = selectionEnd,
        savedAllowsCloud = savedAllowsCloud,
        scope = scope,
    )

    @Test fun a_sensitive_field_is_refused_before_anything_is_read() = runTest {
        val port = FakePort(selStart = 4, selEnd = 9)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma)) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 4, selectionEnd = 9, sensitivity = Sensitivity.SENSITIVE)
        )
        assertTrue(outcome is RefineOutcome.Refused)
        assertEquals(0, port.selectedCalls)
        assertEquals(0, port.beforeCalls)
        assertEquals(0, port.afterCalls)
        assertEquals(0, gemma.calls)
    }

    @Test fun a_host_without_a_field_cannot_run() = runTest {
        val port = FakePort(editor = null)
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { emptyList() }
        val outcome = session.prepare(req())
        assertTrue(outcome is RefineOutcome.Refused)
        assertEquals(RefineSession.NO_FIELD, (outcome as RefineOutcome.Refused).reason)
    }

    @Test fun the_selection_is_the_scope_and_not_the_whole_field() = runTest {
        val port = FakePort(buffer = "The quick brown fox", selStart = 4, selEnd = 9)
        val gemma = Counting(EngineId.GEMMA, "QUICK")
        val session = RefineSession(port, router(gemma)) { emptyList() }
        val ready = session.prepare(req(selectionStart = 4, selectionEnd = 9)) as RefineOutcome.Ready
        assertEquals("quick", ready.source?.text)
        assertEquals(4, ready.source?.start)
        assertEquals(9, ready.source?.end)
        session.run(ready.request).toList()
        assertEquals("quick", gemma.lastUser)
    }

    @Test fun the_sentence_scope_reads_the_field_around_the_cursor() = runTest {
        val port = FakePort(
            buffer = "Hello there.",
            selStart = 12,
            selEnd = 12,
            beforeText = "Hello there.",
            afterText = "",
        )
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { emptyList() }
        val ready = session.prepare(
            req(selectionStart = 12, selectionEnd = 12, scope = RefineScope.SENTENCE)
        ) as RefineOutcome.Ready
        assertEquals("Hello there.", ready.source?.text)
        assertEquals(0, ready.source?.start)
        assertEquals(12, ready.source?.end)
    }

    @Test fun a_sentence_scope_without_the_field_around_it_is_refused() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma)) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, scope = RefineScope.SENTENCE)
        )
        assertTrue(outcome is RefineOutcome.Refused)
        assertEquals(0, gemma.calls)
    }

    @Test fun the_cloud_stays_off_without_a_matching_rule() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma)) { emptyList() }
        val ready = session.prepare(req(selectionStart = 0, selectionEnd = 5)) as RefineOutcome.Ready
        assertTrue(ready.request.private)
        session.run(ready.request).toList()
        assertEquals(0, owui.calls)
        assertEquals(1, gemma.calls)
    }

    @Test fun a_matching_rule_lets_the_run_reach_the_cloud() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val rules = listOf(CloudRule("com.test.app", "POLISH", true))
        val session = RefineSession(port, router(owui, gemma)) { rules }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        ) as RefineOutcome.Ready
        assertFalse(ready.request.private)
        // The same rule with the device engine chosen stays on the phone.
        val local = session.prepare(req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)) as RefineOutcome.Ready
        assertTrue(local.request.private)
    }

    /**
     * The core default for [RefineRequest.savedAllowsCloud] is false (deny), so a request that
     * does not set it stays private even with a matching rule. The keyboard's ImeController passes
     * true for every action except a saved prompt that forbids the cloud, so on a device a rule
     * alone does open the cloud for a built-in action. This test pins the core default only.
     */
    @Test fun a_rule_alone_does_not_open_the_cloud_for_a_built_in_action() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val rules = listOf(CloudRule("com.test.app", "POLISH", true))
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { rules }
        val ready = session.prepare(req(selectionStart = 0, selectionEnd = 5)) as RefineOutcome.Ready
        assertTrue(ready.request.private)
    }

    @Test fun owui_picked_with_the_cloud_closed_is_refused_before_any_read_and_never_calls_owui() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma)) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        )
        assertEquals(RefineOutcome.Refused(RefineSession.CLOUD_OFF_REFUSAL), outcome)
        assertEquals(0, port.selectedCalls)
        assertEquals(0, owui.calls)
        assertEquals(0, gemma.calls)
    }

    @Test fun owui_picked_for_a_saved_prompt_that_forbids_cloud_runs_on_the_phone_even_with_the_flag() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { true }) { emptyList() }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = false)
                .copy(action = ImeAction.Saved("p"), engine = KeyboardEngine.OWUI)
        ) as RefineOutcome.Ready
        assertTrue(ready.request.private)
        session.run(ready.request).toList()
        assertEquals(0, owui.calls)
        assertEquals(1, gemma.calls)
    }

    @Test fun the_flag_opens_the_cloud_for_any_app_and_owui_goes_first() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5, pkg = "com.never.seen")
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { true }) { emptyList() }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)
                .copy(engine = KeyboardEngine.OWUI, remoteModel = "m1")
        ) as RefineOutcome.Ready
        assertFalse(ready.request.private)
        assertEquals(ModelChoice.Remote("m1"), ready.request.choice)
        session.run(ready.request).toList()
        assertEquals(1, owui.calls)
        assertEquals(0, gemma.calls)
    }

    @Test fun the_flag_is_read_on_every_run() = runTest {
        var on = true
        val port = FakePort(selStart = 0, selEnd = 5)
        val session = RefineSession(port, router(Counting(EngineId.GEMMA)), cloudEverywhere = { on }) { emptyList() }
        val r = req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        assertFalse((session.prepare(r) as RefineOutcome.Ready).request.private)
        on = false
        assertEquals(RefineOutcome.Refused(RefineSession.CLOUD_OFF_REFUSAL), session.prepare(r))
    }

    @Test fun owui_picked_with_no_model_anywhere_is_refused_instead_of_answering_from_the_phone() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { true }, hasRemoteModel = { false }) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        )
        assertEquals(RefineOutcome.Refused(RefineSession.NO_MODEL_REFUSAL), outcome)
        assertEquals(0, port.selectedCalls)
        assertEquals(0, port.beforeCalls)
        assertEquals(0, port.afterCalls)
        assertEquals(0, owui.calls)
        assertEquals(0, gemma.calls)
    }

    @Test fun owui_picked_with_a_model_still_goes_out() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { true }, hasRemoteModel = { true }) { emptyList() }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)
                .copy(engine = KeyboardEngine.OWUI, remoteModel = "m1")
        ) as RefineOutcome.Ready
        assertFalse(ready.request.private)
        session.run(ready.request).toList()
        assertEquals(1, owui.calls)
        assertEquals(0, gemma.calls)
    }

    @Test fun the_flag_does_not_open_a_sensitive_field() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui), cloudEverywhere = { true }) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, sensitivity = Sensitivity.SENSITIVE, savedAllowsCloud = true)
                .copy(engine = KeyboardEngine.OWUI)
        )
        assertEquals(RefineOutcome.Refused(RefineSession.SENSITIVE_REFUSAL), outcome)
        assertEquals(0, owui.calls)
    }

    @Test fun an_unknown_host_package_stays_private_even_with_the_flag() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5, pkg = null)
        val session = RefineSession(port, router(Counting(EngineId.GEMMA)), cloudEverywhere = { true }) { emptyList() }
        val ready = session.prepare(req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)) as RefineOutcome.Ready
        assertTrue(ready.request.private)
        val owuiPick = session.prepare(req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI))
        assertEquals(RefineOutcome.Refused(RefineSession.CLOUD_OFF_REFUSAL), owuiPick)
    }

    /** Review blocker: a refused attempt must not change what Cycle sends. */
    @Test fun cycle_after_a_refused_attempt_still_uses_the_last_ready_run_and_stays_private() = runTest {
        var flag = false
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { flag }) { emptyList() }
        val saved = ImeAction.Saved("p")
        // 1. A saved prompt that forbids the cloud runs on device.
        val first = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = false).copy(action = saved)
        ) as RefineOutcome.Ready
        assertTrue(first.request.private)
        var lastRun = first.run
        // 2. Open WebUI is chosen and Tighten is tapped: refused, so the record is not touched.
        val refused = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)
                .copy(action = ImeAction.Refine(RefineAction.TIGHTEN), engine = KeyboardEngine.OWUI)
        )
        assertTrue(refused is RefineOutcome.Refused)
        if (refused is RefineOutcome.Ready) lastRun = refused.run
        // 3. Allow everywhere is turned on, then Cycle with Open WebUI selected now: the saved prompt forbids
        // the cloud, so it runs private on the phone.
        flag = true
        val cycled = (session.rerun(lastRun, first.text, KeyboardEngine.OWUI, null, Sensitivity.NORMAL) as Rerun.Go).request
        assertTrue(cycled.private)
        // With the device engine selected it runs private on device.
        val local = (session.rerun(lastRun, first.text, KeyboardEngine.DEVICE, null, Sensitivity.NORMAL) as Rerun.Go).request
        assertTrue(local.private)
        session.run(local).toList()
        assertEquals(0, owui.calls)
    }

    /** The Library bug: a saved prompt that allows the cloud reaches Open WebUI when it is chosen and the cloud is open. */
    @Test fun a_library_prompt_runs_on_open_webui_with_allow_everywhere_or_the_saved_rule() = runTest {
        val saved = ImeAction.Saved("p")
        for (open in listOf<Pair<Boolean, List<CloudRule>>>(true to emptyList(), false to listOf(CloudRule("com.test.app", SAVED_RULE_ACTION, true)))) {
            val owui = Counting(EngineId.OWUI)
            val gemma = Counting(EngineId.GEMMA)
            val session = RefineSession(FakePort(selStart = 0, selEnd = 5), router(owui, gemma), cloudEverywhere = { open.first }) { open.second }
            val ready = session.prepare(
                req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(action = saved, engine = KeyboardEngine.OWUI)
            ) as RefineOutcome.Ready
            assertFalse(ready.request.private)
            session.run(ready.request).toList()
            assertEquals(1, owui.calls)
            assertEquals(0, gemma.calls)
        }
    }

    private suspend fun readyRun(session: RefineSession, engine: KeyboardEngine) =
        session.prepare(req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = engine)) as RefineOutcome.Ready

    @Test fun a_rerun_is_refused_on_a_sensitive_field_and_for_another_host() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui, Counting(EngineId.GEMMA)), cloudEverywhere = { true }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.DEVICE)
        assertEquals("com.test.app", first.run.hostPackage)
        assertEquals(
            Rerun.Refused(RefineSession.SENSITIVE_REFUSAL),
            session.rerun(first.run, first.text, KeyboardEngine.OWUI, null, Sensitivity.SENSITIVE),
        )
        port.pkg = "com.other.app"
        assertEquals(
            Rerun.Refused(RefineSession.HOST_CHANGED),
            session.rerun(first.run, first.text, KeyboardEngine.OWUI, null, Sensitivity.NORMAL),
        )
        assertEquals(0, owui.calls)
    }

    @Test fun cycle_uses_the_engine_selected_now_owui_run_then_device() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val session = RefineSession(port, router(Counting(EngineId.OWUI), Counting(EngineId.GEMMA)), cloudEverywhere = { true }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.OWUI)
        assertEquals(RouteMode.REMOTE, first.request.mode)
        val cycled = (session.rerun(first.run, first.text, KeyboardEngine.DEVICE, null, Sensitivity.NORMAL) as Rerun.Go).request
        assertEquals(RouteMode.LOCAL, cycled.mode)
        assertTrue(cycled.private)
        assertFalse(EngineId.OWUI in router(Counting(EngineId.OWUI), Counting(EngineId.GEMMA)).decide(cycled).order)
    }

    @Test fun cycle_uses_the_engine_selected_now_device_run_then_owui_allowed() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val session = RefineSession(port, router(Counting(EngineId.OWUI), Counting(EngineId.GEMMA)), cloudEverywhere = { true }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.DEVICE)
        assertEquals(RouteMode.LOCAL, first.request.mode)
        val cycled = (session.rerun(first.run, first.text, KeyboardEngine.OWUI, "m1", Sensitivity.NORMAL) as Rerun.Go).request
        assertEquals(RouteMode.REMOTE, cycled.mode)
        assertEquals(ModelChoice.Remote("m1"), cycled.choice)
    }

    @Test fun cycle_with_owui_selected_and_cloud_denied_is_refused() = runTest {
        var flag = true
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui, Counting(EngineId.GEMMA)), cloudEverywhere = { flag }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.DEVICE)
        flag = false
        assertEquals(Rerun.Refused(RefineSession.CLOUD_OFF_REFUSAL), session.rerun(first.run, first.text, KeyboardEngine.OWUI, null, Sensitivity.NORMAL))
        assertEquals(0, owui.calls)
    }

    @Test fun owui_picked_with_private_on_runs_on_the_phone_and_is_not_refused() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val rules = listOf(CloudRule("com.test.app", "POLISH", true))
        // No model either: Private mode keeps the run on the phone, so there is nothing to refuse.
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { true }, privateMode = { true }, hasRemoteModel = { false }) { rules }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        ) as RefineOutcome.Ready
        assertTrue(ready.request.private)
        assertEquals(RouteMode.LOCAL, ready.request.mode)
        session.run(ready.request).toList()
        assertEquals(0, owui.calls)
        assertEquals(1, gemma.calls)
    }

    @Test fun owui_picked_with_rules_closed_and_private_off_is_still_refused() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui, Counting(EngineId.GEMMA)), privateMode = { false }) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        )
        assertEquals(RefineOutcome.Refused(RefineSession.CLOUD_OFF_REFUSAL), outcome)
        assertEquals(0, owui.calls)
    }

    @Test fun cycle_with_owui_selected_and_private_on_goes_local() = runTest {
        var priv = false
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui, Counting(EngineId.GEMMA)), cloudEverywhere = { true }, privateMode = { priv }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.DEVICE)
        priv = true
        val go = session.rerun(first.run, first.text, KeyboardEngine.OWUI, "m1", Sensitivity.NORMAL) as Rerun.Go
        assertTrue(go.request.private)
        assertEquals(RouteMode.LOCAL, go.request.mode)
        assertEquals(ModelChoice.Auto, go.request.choice)
        session.run(go.request).toList()
        assertEquals(0, owui.calls)
    }

    @Test fun cycle_with_owui_selected_rules_closed_and_private_off_is_still_refused() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui, Counting(EngineId.GEMMA)), privateMode = { false }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.DEVICE)
        assertEquals(Rerun.Refused(RefineSession.CLOUD_OFF_REFUSAL), session.rerun(first.run, first.text, KeyboardEngine.OWUI, null, Sensitivity.NORMAL))
        assertEquals(0, owui.calls)
    }

    @Test fun a_reversed_selection_is_normalized_instead_of_ignored() = runTest {
        val port = FakePort(buffer = "The quick brown fox", selStart = 9, selEnd = 4)
        val gemma = Counting(EngineId.GEMMA, "QUICK")
        val session = RefineSession(port, router(gemma)) { emptyList() }
        val ready = session.prepare(req(selectionStart = 9, selectionEnd = 4)) as RefineOutcome.Ready
        assertEquals("quick", ready.source?.text)
        assertEquals(4, ready.source?.start)
        assertEquals(9, ready.source?.end)
    }

    @Test fun a_rule_for_another_action_does_not_open_the_cloud() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val rules = listOf(CloudRule("com.test.app", "TIGHTEN", true))
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { rules }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)
        ) as RefineOutcome.Ready
        assertTrue(ready.request.private)
    }

    @Test fun an_unknown_host_package_keeps_the_cloud_off() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5, pkg = null)
        val rules = listOf(CloudRule("com.test.app", "POLISH", true))
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { rules }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)
        ) as RefineOutcome.Ready
        assertTrue(ready.request.private)
    }

    @Test fun an_unknown_host_package_cannot_match_a_wildcard_cloud_rule() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5, pkg = null)
        val rules = listOf(CloudRule("*", "POLISH", true))
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { rules }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)
        ) as RefineOutcome.Ready
        assertTrue(ready.request.private)
    }

    @Test fun the_selection_action_shape_refines_the_text_it_was_given() = runTest {
        val original = "make this shorter"
        val port = RefineBufferPort(original)
        val gemma = Counting(EngineId.GEMMA, "shorter")
        val session = RefineSession(port, router(gemma)) { emptyList() }
        val ready = session.prepare(
            RefineRequest(
                sensitivity = Sensitivity.NORMAL,
                spec = PromptBuilder.Spec(refine = RefineAction.TIGHTEN),
                action = ImeAction.Refine(RefineAction.TIGHTEN),
                selectionStart = 0,
                selectionEnd = original.length,
            )
        ) as RefineOutcome.Ready
        assertEquals(original, ready.source?.text)
        session.run(ready.request).toList()
        assertEquals(original, gemma.lastUser)
        // The host mints the approval and applies the candidate itself.
        val writer = FieldWriter(port)
        val approval = writer.approve("shorter", ready.source)
        assertTrue(writer.apply(approval, "shorter") is WriteResult.Applied)
        assertEquals("shorter", port.committed)
    }

    @Test fun the_buffer_port_cannot_read_around_the_text() = runTest {
        val port = RefineBufferPort("only this")
        assertEquals(null, port.before(50))
        assertEquals(null, port.after(50))
        assertEquals("only this", port.selected())
    }

    @Test fun the_router_events_reach_the_host_unchanged() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { emptyList() }
        val ready = session.prepare(req(selectionStart = 0, selectionEnd = 5)) as RefineOutcome.Ready
        val events = session.run(ready.request).toList()
        assertTrue(events.first() is RouterEvent.Started)
        assertTrue(events.any { it is RouterEvent.Event && it.event is ChatEvent.Done })
    }

    @Test fun with_nothing_selected_the_auto_scope_takes_the_whole_message() = runTest {
        val field = "First thought. Second thought. Third."
        val c = field.indexOf("Second")
        val port = FakePort(buffer = field, selStart = c, selEnd = c, beforeText = field.substring(0, c), afterText = field.substring(c))
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma)) { emptyList() }
        val ready = session.prepare(req(selectionStart = c, selectionEnd = c)) as RefineOutcome.Ready
        assertEquals(field, ready.source?.text)
        assertEquals(0, ready.source?.start)
        assertEquals(field.length, ready.source?.end)
        assertEquals("Rewriting the whole message", ready.scopeNote)
        session.run(ready.request).toList()
        assertEquals(field, gemma.lastUser)
    }

    @Test fun the_sentence_scope_still_takes_one_sentence_with_nothing_selected() = runTest {
        val field = "First thought. Second thought. Third."
        val c = field.indexOf("Second") + 3 // inside the word; a cursor on the boundary belongs to the sentence before
        val port = FakePort(buffer = field, selStart = c, selEnd = c, beforeText = field.substring(0, c), afterText = field.substring(c))
        val session = RefineSession(port, router(Counting(EngineId.GEMMA))) { emptyList() }
        val ready = session.prepare(req(selectionStart = c, selectionEnd = c, scope = RefineScope.SENTENCE)) as RefineOutcome.Ready
        assertEquals("Second thought.", ready.source?.text)
    }

    @Test fun the_no_model_refusal_does_not_happen_for_a_saved_prompt_that_forbids_the_cloud() = runTest {
        // The prompt keeps itself on the phone, so no model is needed and nothing is refused.
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(owui, gemma), cloudEverywhere = { true }, hasRemoteModel = { false }) { emptyList() }
        val ready = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = false)
                .copy(action = ImeAction.Saved("p"), engine = KeyboardEngine.OWUI)
        ) as RefineOutcome.Ready
        assertTrue(ready.request.private)
        session.run(ready.request).toList()
        assertEquals(0, owui.calls)
    }

    @Test fun the_no_model_refusal_does_not_happen_for_the_device_engine() = runTest {
        // The device engine never asks the server, so no model is needed.
        val port = FakePort(selStart = 0, selEnd = 5)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma), cloudEverywhere = { true }, hasRemoteModel = { false }) { emptyList() }
        val ready = session.prepare(req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true)) as RefineOutcome.Ready
        assertTrue(ready.request.private)
    }

    @Test fun the_closed_cloud_keeps_its_own_reason_even_when_no_model_is_set() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val session = RefineSession(port, router(Counting(EngineId.OWUI), Counting(EngineId.GEMMA)), hasRemoteModel = { false }) { emptyList() }
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, savedAllowsCloud = true).copy(engine = KeyboardEngine.OWUI)
        )
        assertEquals(RefineOutcome.Refused(RefineSession.CLOUD_OFF_REFUSAL), outcome)
    }

    @Test fun a_rerun_with_no_model_is_refused() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val owui = Counting(EngineId.OWUI)
        val session = RefineSession(port, router(owui, Counting(EngineId.GEMMA)), cloudEverywhere = { true }, hasRemoteModel = { false }) { emptyList() }
        val first = readyRun(session, KeyboardEngine.DEVICE)
        assertEquals(
            Rerun.Refused(RefineSession.NO_MODEL_REFUSAL),
            session.rerun(first.run, first.text, KeyboardEngine.OWUI, null, Sensitivity.NORMAL),
        )
        assertEquals(0, owui.calls)
    }
}
