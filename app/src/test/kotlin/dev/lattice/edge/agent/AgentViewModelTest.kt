package dev.lattice.edge.agent

import androidx.test.core.app.ApplicationProvider
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentViewModelTest {
    private fun newVm() = AgentViewModel(
        deps = AgentDeps(
            context = ApplicationProvider.getApplicationContext(),
            engine = object : ChatEngine {
                override val id = EngineId.GEMMA
                override suspend fun available() = true
                override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                    kotlinx.coroutines.flow.emptyFlow<ChatEvent>()
            },
            runner = ToolRunner { _, _ -> "ok" },
            templates = InMemoryTemplateStore(emptyList()),
            embedder = AicoreEmbedder(),
        ),
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
    )

    @Test fun starts_on_summary_task() = runBlocking {
        val vm = newVm()
        assertEquals(AgentTask.SUMMARY, vm.task.first())
        assertEquals("", vm.input.first())
        assertNull(vm.picked.first())
        assertTrue(!vm.running.first())
        assertTrue(vm.steps.first().isEmpty())
        assertTrue(vm.history.first().isEmpty())
    }

    @Test fun select_task_changes_task_and_clears_steps() = runBlocking {
        val vm = newVm()
        vm.selectTask(AgentTask.NOTES)
        assertEquals(AgentTask.NOTES, vm.task.first())
        assertTrue(vm.steps.first().isEmpty())
        assertEquals("", vm.reply.first())
        assertNull(vm.failure.first())
    }

    @Test fun set_input_updates_input() = runBlocking {
        val vm = newVm()
        vm.setInput("hello")
        assertEquals("hello", vm.input.first())
    }

    @Test fun clear_resets_all_state() = runBlocking {
        val vm = newVm()
        vm.selectTask(AgentTask.NOTES)
        vm.setInput("hello")
        vm.clear()
        assertEquals(AgentTask.NOTES, vm.task.first()) // task stays
        assertEquals("", vm.input.first())
        assertNull(vm.picked.first())
        assertEquals("", vm.reply.first())
        assertNull(vm.failure.first())
        assertTrue(vm.steps.first().isEmpty())
        assertTrue(!vm.running.first())
    }

    @Test fun stop_cancels_the_running_loop() = runBlocking {
        val vm = AgentViewModel(
            deps = AgentDeps(
                context = ApplicationProvider.getApplicationContext(),
                engine = object : ChatEngine {
                    override val id = EngineId.GEMMA
                    override suspend fun available() = true
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                        kotlinx.coroutines.flow.flow<ChatEvent> { kotlinx.coroutines.delay(Long.MAX_VALUE) }
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>, turn: dev.lattice.edge.engine.TurnContext) =
                        kotlinx.coroutines.flow.flow<ChatEvent> { kotlinx.coroutines.delay(Long.MAX_VALUE) }
                },
                runner = ToolRunner { _, _ -> "ok" },
                templates = InMemoryTemplateStore(StarterTemplates.all),
                embedder = AicoreEmbedder(),
            ),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
        )
        vm.selectTask(AgentTask.NOTES)
        vm.setInput("hi")
        vm.run()
        kotlinx.coroutines.withTimeout(2000) { while (!vm.running.value) kotlinx.coroutines.delay(10) }
        vm.cancel()
        kotlinx.coroutines.withTimeout(2000) { while (vm.running.value) kotlinx.coroutines.delay(10) }
        assertTrue(!vm.running.value)
    }

    @Test fun a_pending_approval_step_line_appears_once_and_changes_text() = runBlocking {
        val vm = AgentViewModel(
            deps = AgentDeps(
                context = ApplicationProvider.getApplicationContext(),
                engine = object : ChatEngine {
                    override val id = EngineId.GEMMA
                    override suspend fun available() = true
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                        kotlinx.coroutines.flow.flow<ChatEvent> {
                            emit(ChatEvent.Token("Buy oat milk."))
                            emit(ChatEvent.Done)
                        }
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>, turn: dev.lattice.edge.engine.TurnContext) =
                        kotlinx.coroutines.flow.flow<ChatEvent> {
                            emit(ChatEvent.Token("Buy oat milk."))
                            emit(ChatEvent.Done)
                        }
                },
                runner = object : ToolRunner {
                    override suspend fun run(name: String, argumentsJson: String): String =
                        "PENDING_APPROVAL: tool=$name requestId=42 status=QUEUED receipt=r"
                    override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
                    override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
                },
                templates = InMemoryTemplateStore(StarterTemplates.all),
                embedder = AicoreEmbedder(),
            ),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        )
        vm.selectTask(AgentTask.DRAFT)
        vm.setInput("milk")
        vm.run()
        kotlinx.coroutines.withTimeout(5000) { while (vm.running.value) kotlinx.coroutines.delay(10) }
        val steps = vm.steps.value
        val pending = vm.pendingApproval.value
        org.junit.Assert.assertNotNull(pending)
        assertTrue(!pending!!.superseded)
        assertEquals(1, steps.count { it.startsWith("Waiting for your approval") })
        vm.approvePending()
        assertNull(vm.pendingApproval.value)
        assertTrue(vm.steps.value.any { it.startsWith("Allowed ") })
    }

    @Test fun deny_pending_clears_approval_and_answers_broker_false() = runBlocking {
        val broker = dev.lattice.edge.tools.ConfirmationBroker(approvalTtlMs = 60_000L)
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("remember", "Save oat milk note", "default", rpcWaitMs = 5L)
        val reqId = asked.requestId!!
        val vm = AgentViewModel(
            deps = AgentDeps(
                context = ApplicationProvider.getApplicationContext(),
                engine = object : ChatEngine {
                    override val id = EngineId.GEMMA
                    override suspend fun available() = true
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                        kotlinx.coroutines.flow.flow<ChatEvent> {
                            emit(ChatEvent.Token("Buy oat milk."))
                            emit(ChatEvent.Done)
                        }
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>, turn: dev.lattice.edge.engine.TurnContext) =
                        kotlinx.coroutines.flow.flow<ChatEvent> {
                            emit(ChatEvent.Token("Buy oat milk."))
                            emit(ChatEvent.Done)
                        }
                },
                runner = object : ToolRunner {
                    override suspend fun run(name: String, argumentsJson: String): String =
                        "PENDING_APPROVAL: tool=$name requestId=$reqId status=QUEUED receipt=r"
                    override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
                    override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
                },
                templates = InMemoryTemplateStore(StarterTemplates.all),
                embedder = AicoreEmbedder(),
                broker = broker,
            ),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        )
        vm.selectTask(AgentTask.DRAFT)
        vm.setInput("milk")
        vm.run()
        kotlinx.coroutines.withTimeout(5000) { while (vm.running.value) kotlinx.coroutines.delay(10) }
        vm.denyPending()
        assertNull(vm.pendingApproval.value)
        assertTrue(vm.steps.value.any { it.startsWith("Denied ") })
        assertTrue(broker.queuedRequests.value.isEmpty())
    }

    @Test fun cancel_supersedes_pending_broker_request() = runBlocking {
        val broker = dev.lattice.edge.tools.ConfirmationBroker(approvalTtlMs = 60_000L)
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("remember", "Save draft note", "default", rpcWaitMs = 5L)
        val reqId = asked.requestId!!
        val vm = AgentViewModel(
            deps = AgentDeps(
                context = ApplicationProvider.getApplicationContext(),
                engine = object : ChatEngine {
                    override val id = EngineId.GEMMA
                    override suspend fun available() = true
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                        kotlinx.coroutines.flow.flow<ChatEvent> {
                            emit(ChatEvent.Token("Draft note."))
                            emit(ChatEvent.Done)
                        }
                    override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>, turn: dev.lattice.edge.engine.TurnContext) =
                        kotlinx.coroutines.flow.flow<ChatEvent> {
                            emit(ChatEvent.Token("Draft note."))
                            emit(ChatEvent.Done)
                        }
                },
                runner = object : ToolRunner {
                    override suspend fun run(name: String, argumentsJson: String): String =
                        "PENDING_APPROVAL: tool=$name requestId=$reqId status=QUEUED receipt=r"
                    override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
                    override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
                },
                templates = InMemoryTemplateStore(StarterTemplates.all),
                embedder = AicoreEmbedder(),
                broker = broker,
            ),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        )
        vm.selectTask(AgentTask.DRAFT)
        vm.setInput("note")
        vm.run()
        kotlinx.coroutines.withTimeout(5000) { while (vm.running.value) kotlinx.coroutines.delay(10) }
        assertTrue(broker.queuedRequests.value.isNotEmpty())
        vm.cancel()
        assertNull(vm.pendingApproval.value)
        assertTrue(broker.queuedRequests.value.isEmpty())
    }

    @Test fun summarise_chain_uses_topK_2_and_trimmed_prompt() {
        val retrieve = AgentTasks.SUMMARY.steps.filterIsInstance<ChainStep.Retrieve>().single()
        assertEquals(2, retrieve.topK)
        val body = StarterTemplates.SUMMARY.body
        assertTrue(body.contains("[[document]]"))
        assertTrue(body.contains("[[question]]"))
        assertTrue("Expected trimmed summary template (< 300 chars), got ${body.length}", body.length < 300)
    }
}
