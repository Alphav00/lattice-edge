package dev.lattice.edge.net

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseStripTest {
    @Test
    fun `detects endpoint families and injects endpoint-correct no-think fields`() {
        assertEquals(
            ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS,
            NoThinkGuard.detectEndpoint("https://api.example.com/v1/chat/completions"),
        )
        assertEquals(
            ChatThinkEndpoint.OLLAMA_API_CHAT,
            NoThinkGuard.detectEndpoint("http://127.0.0.1:11434/api/chat"),
        )
        assertNull(NoThinkGuard.detectEndpoint("https://api.example.com/v1/models"))

        val basePayload = buildJsonObject {
            put("model", JsonPrimitive("test-model"))
            put("think", JsonPrimitive(true))
            put("reasoning_effort", JsonPrimitive("high"))
        }

        val openAiPayload = NoThinkGuard.applyNoThinkFields(basePayload, ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS)
        assertEquals("none", openAiPayload["reasoning_effort"]?.toString()?.trim('"'))
        assertFalse(openAiPayload.containsKey("think"))
        assertEquals(
            ThinkGuardStatus.CLEAN,
            NoThinkGuard.verifyOutboundPayload(openAiPayload, ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS),
        )
        assertEquals(
            ThinkGuardStatus.LEAK,
            NoThinkGuard.verifyOutboundPayload(openAiPayload, ChatThinkEndpoint.OLLAMA_API_CHAT),
        )

        val ollamaPayload = NoThinkGuard.applyNoThinkFields(basePayload, ChatThinkEndpoint.OLLAMA_API_CHAT)
        assertEquals("false", ollamaPayload["think"]?.toString())
        assertFalse(ollamaPayload.containsKey("reasoning_effort"))
        assertEquals(
            ThinkGuardStatus.CLEAN,
            NoThinkGuard.verifyOutboundPayload(ollamaPayload, ChatThinkEndpoint.OLLAMA_API_CHAT),
        )
        assertEquals(
            ThinkGuardStatus.LEAK,
            NoThinkGuard.verifyOutboundPayload(ollamaPayload, ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS),
        )
    }

    @Test
    fun `inspects responses for THK_0 and THK_LEAK markers`() {
        val clean = """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
        assertEquals(ThinkGuardStatus.CLEAN, NoThinkGuard.inspectResponse(clean))
        assertEquals("THK:0", NoThinkGuard.inspectResponse(clean).label)

        val leakedTag = """{"choices":[{"message":{"role":"assistant","content":"<think>secret</think>ok"}}]}"""
        assertEquals(ThinkGuardStatus.LEAK, NoThinkGuard.inspectResponse(leakedTag))
        assertEquals("THK:LEAK", NoThinkGuard.inspectResponse(leakedTag).label)

        val leakedReasoning = """{"choices":[{"message":{"role":"assistant","content":"ok","reasoning_content":"step 1"}}]}"""
        assertEquals(ThinkGuardStatus.LEAK, NoThinkGuard.inspectResponse(leakedReasoning))

        val leakedOllama = """{"message":{"role":"assistant","content":"ok","thinking":"internal"}}"""
        assertEquals(ThinkGuardStatus.LEAK, NoThinkGuard.inspectResponse(leakedOllama))
    }

    @Test
    fun `separates conflated telemetry from ordered bounded verdict snapshots with DROP count`() {
        val buffer = PulseStripBuffer(
            maxVerdicts = 2,
            freeStorageProvider = FreeStoragePercentProvider { 42 },
        )

        val wifi = NetworkLinkSnapshot(
            networkId = 10L,
            transport = NetworkTransport.WIFI,
            hasInternet = true,
            validated = true,
        )
        buffer.updateTelemetry(
            linkSnapshot = wifi,
            pingHealth = PingHealth.HEALTHY,
            thinkStatus = ThinkGuardStatus.CLEAN,
        )

        val v1 = VerdictSnapshot(1L, "HOLD", 1_000L, "111111111111")
        val v2 = VerdictSnapshot(2L, "HOLD", 2_000L, "222222222222")
        val v3 = VerdictSnapshot(3L, "PASS", 3_000L, "333333333333")

        buffer.recordVerdict(v1)
        buffer.recordVerdict(v2)
        assertEquals(listOf(v1, v2), buffer.verdicts.value)
        assertEquals(0L, buffer.droppedCount.value)

        buffer.recordVerdict(v3)
        assertEquals(listOf(v2, v3), buffer.verdicts.value)
        assertEquals(1L, buffer.droppedCount.value)

        val state = buffer.snapshot()
        assertEquals(NetworkLinkSnapshot.INDICATOR_WIFI_VAL, state.linkIndicator)
        assertEquals("PING:12s", state.pingLabel)
        assertEquals("THK:0", state.thinkLabel)
        assertEquals("FREE:42%", state.freeLabel)
        assertEquals("DROP:1", state.dropLabel)
        assertEquals("WIFI·VAL | PING:12s | THK:0 | FREE:42% | DROP:1", state.toCompactBanner())

        val cell = NetworkLinkSnapshot(
            networkId = 20L,
            transport = NetworkTransport.CELLULAR,
            hasInternet = true,
            validated = true,
        )
        buffer.updateTelemetry(
            linkSnapshot = cell,
            pingHealth = PingHealth.STALE,
            thinkStatus = ThinkGuardStatus.LEAK,
            freeStoragePercent = 120,
        )
        assertEquals("CELL·VAL | STALE | THK:LEAK | FREE:100% | DROP:1", buffer.snapshot().toCompactBanner())
        assertEquals(listOf(v2, v3), buffer.verdicts.value)
        assertTrue(buffer.snapshot().freeLabel == "FREE:100%")
    }
}
