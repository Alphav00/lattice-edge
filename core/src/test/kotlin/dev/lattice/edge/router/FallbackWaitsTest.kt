@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.GemmaBackend
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackWaitsTest {

    private class Fake(override val id: EngineId, val delayMs: Long = 0) : ChatEngine {
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            delay(delayMs)
            emit(ChatEvent.Token("hi from ${id.name}"))
            emit(ChatEvent.Done)
        }
    }

    private val hi = listOf(ChatMsg(Role.USER, "hello"))
    private fun router(vararg e: Fake) = Router(e.associateBy { it.id }, { true }, emptyList())
    private fun request(policy: FallbackPolicy) = RouteRequest(hi, fallback = policy.copy(pin = EngineId.GEMMA))

    @Test fun gemma_on_npu_waits_60s_while_the_next_engine_waits_the_configured_wait() = runTest {
        val gemma = Fake(EngineId.GEMMA, delayMs = 100_000)
        val nano = Fake(EngineId.NANO, delayMs = 100_000)
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 20_000), GemmaBackend.NPU, false)
        val events = router(gemma, nano, Fake(EngineId.GGUF)).run(request(policy)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>()
        assertEquals(listOf(EngineId.NANO, EngineId.GGUF), fb.map { it.to })
        assertTrue(fb[0].reason, fb[0].reason.contains("no reply within 60 s"))
        assertTrue(fb[1].reason, fb[1].reason.contains("no reply within 20 s"))
        assertEquals(80_000, currentTime)
    }

    @Test fun gemma_on_gpu_keeps_the_configured_wait() = runTest {
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 20_000), GemmaBackend.GPU, false)
        val events = router(Fake(EngineId.GEMMA, delayMs = 100_000), Fake(EngineId.NANO)).run(request(policy)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason, fb.reason.contains("no reply within 20 s"))
        assertEquals(20_000, currentTime)
    }

    @Test fun a_longer_user_wait_wins_over_the_npu_wait() = runTest {
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 90_000), GemmaBackend.NPU, false)
        assertEquals(90_000L, policy.waitFor(EngineId.GEMMA))
        assertEquals(90_000L, policy.waitFor(EngineId.NANO))
        val events = router(Fake(EngineId.GEMMA, delayMs = 200_000), Fake(EngineId.NANO)).run(request(policy)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason, fb.reason.contains("no reply within 90 s"))
        assertEquals(90_000, currentTime)
    }

    @Test fun a_shorter_user_wait_is_raised_for_gemma_only() {
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 5_000), GemmaBackend.NPU, false)
        assertEquals(FallbackWaits.GEMMA_NPU_WAIT_MILLIS, policy.waitFor(EngineId.GEMMA))
        assertEquals(5_000L, policy.waitFor(EngineId.NANO))
        assertEquals(5_000L, policy.waitFor(EngineId.GGUF))
        assertEquals(5_000L, policy.waitMillis)
    }

    @Test fun healthy_gpu_keeps_the_normal_wait() {
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 20_000), GemmaBackend.GPU, onCpuFallback = false)
        assertEquals(20_000L, policy.waitFor(EngineId.GEMMA))
        assertTrue(policy.engineWaitMillis.isEmpty())
    }

    @Test fun gpu_configured_but_on_cpu_fallback_gets_the_long_wait() = runTest {
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 20_000), GemmaBackend.GPU, onCpuFallback = true)
        assertEquals(FallbackWaits.GEMMA_NPU_WAIT_MILLIS, policy.waitFor(EngineId.GEMMA))
        assertEquals(20_000L, policy.waitFor(EngineId.NANO))
        val events = router(Fake(EngineId.GEMMA, delayMs = 100_000), Fake(EngineId.NANO)).run(request(policy)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason, fb.reason.contains("no reply within 60 s"))
    }

    @Test fun a_longer_user_wait_wins_on_cpu_fallback() {
        val policy = FallbackWaits.forGemma(FallbackPolicy(waitMillis = 120_000), GemmaBackend.GPU, onCpuFallback = true)
        assertEquals(120_000L, policy.waitFor(EngineId.GEMMA))
    }

    @Test fun without_an_override_every_engine_uses_the_single_wait() {
        val policy = FallbackPolicy(waitMillis = 7_000)
        EngineId.entries.forEach { assertEquals(7_000L, policy.waitFor(it)) }
    }

    @Test fun failure_text_reports_the_wait_that_applied_in_milliseconds_too() = runTest {
        val policy = FallbackPolicy(waitMillis = 1_500, engineWaitMillis = mapOf(EngineId.GEMMA to 2_500))
        val events = router(Fake(EngineId.GEMMA, delayMs = 100_000), Fake(EngineId.NANO)).run(request(policy)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason, fb.reason.contains("no reply within 2500 ms"))
    }

    @Test fun stored_cpu_reads_as_gpu() {
        assertEquals(GemmaBackend.GPU, GemmaBackend.fromStored("CPU"))
    }

    @Test fun stored_values_map_and_unknown_or_missing_read_as_default() {
        assertEquals(GemmaBackend.GPU, GemmaBackend.fromStored("GPU"))
        assertEquals(GemmaBackend.NPU, GemmaBackend.fromStored("NPU"))
        assertEquals(GemmaBackend.GPU, GemmaBackend.fromStored(null))
        assertEquals(GemmaBackend.GPU, GemmaBackend.fromStored("TPU"))
        assertEquals(GemmaBackend.GPU, GemmaBackend.DEFAULT)
        assertEquals(listOf("GPU", "NPU"), GemmaBackend.entries.map { it.name })
    }
}
