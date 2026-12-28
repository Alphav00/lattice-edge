package dev.lattice.edge.net

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.screen.AuditReceiptStatus
import dev.lattice.edge.screen.ConfirmationBroker
import dev.lattice.edge.screen.UserConfirmationPrompt
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class OpenAiCompatChatTransportTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val fixedBroker = ConfirmationBroker(
        clockMs = { 1_700_000_000_000L },
        idGenerator = { "receipt-fixed-1" },
    )
    private val allowAllPrompt = UserConfirmationPrompt { _, _, _ -> true }
    private val denyAllPrompt = UserConfirmationPrompt { _, _, _ -> false }

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private fun loopbackTransport(
        baseUrl: String,
        secretHandle: String? = "openai_primary_key",
        secretValue: String? = "sk-test-opaque-98765",
        requireAuth: Boolean = secretHandle != null,
        readTimeoutMs: Long = 2_000L,
        callTimeoutMs: Long = 3_000L,
        maxResponseBytes: Long = 64L * 1024,
        policy: OutboundChatConfirmationPolicy = OutboundChatConfirmationPolicy(
            broker = fixedBroker,
            prompt = allowAllPrompt,
        ),
    ): OpenAiCompatChatTransport = OpenAiCompatChatTransport(
        config = OpenAiCompatEndpointConfig(
            baseUrl = baseUrl,
            model = "gpt-test-mini",
            secretHandle = secretHandle,
            requireAuth = requireAuth,
            allowLocalLoopback = true,
            connectTimeoutMs = 1_000L,
            readTimeoutMs = readTimeoutMs,
            callTimeoutMs = callTimeoutMs,
            maxResponseBytes = maxResponseBytes,
        ),
        secretResolver = SecretHandleResolver { handle ->
            if (handle == secretHandle) secretValue else null
        },
        confirmationPolicy = policy,
        resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
        clockMs = { 1_700_000_000_000L },
    )

    @Test
    fun `serializes request to POST v1 chat completions and scopes auth off network interceptors`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": "chatcmpl-1",
                      "model": "gpt-test-mini",
                      "choices": [
                        {
                          "index": 0,
                          "message": { "role": "assistant", "content": "Hello from transport" },
                          "finish_reason": "stop"
                        }
                      ],
                      "usage": { "prompt_tokens": 10, "completion_tokens": 4, "total_tokens": 14 }
                    }
                    """.trimIndent(),
                ),
            )
            server.start()

            val transport = loopbackTransport(baseUrl = server.url("/").toString())
            assertTrue(
                "Auth headers must stay off OkHttp network interceptors",
                transport.client.networkInterceptors.isEmpty(),
            )
            assertFalse(
                "toString must never leak secret handle value",
                transport.toString().contains("sk-test-opaque-98765"),
            )

            val result = transport.complete(
                history = listOf(
                    ChatMsg(Role.SYSTEM, "Be concise."),
                    ChatMsg(Role.USER, "Ping"),
                ),
                maxTokens = 64,
                temperature = 0.2,
            )

            assertTrue("Expected Success, got $result", result is OpenAiChatResult.Success)
            val success = result as OpenAiChatResult.Success
            assertEquals("Hello from transport", success.content)
            assertEquals("gpt-test-mini", success.model)
            assertEquals("stop", success.finishReason)
            assertEquals(14, success.usage?.totalTokens)
            assertEquals(AuditReceiptStatus.CONFIRMED, success.auditReceipt.status)

            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("/v1/chat/completions", recorded.url.encodedPath)
            assertEquals("Bearer sk-test-opaque-98765", recorded.headers["Authorization"])
            assertEquals("application/json", recorded.headers["Accept"])

            val bodyObj = json.parseToJsonElement(recorded.body?.utf8().orEmpty()).jsonObject
            assertEquals("gpt-test-mini", bodyObj["model"]!!.jsonPrimitive.content)
            assertEquals(64, bodyObj["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(0.2, bodyObj["temperature"]!!.jsonPrimitive.double, 0.0001)
            assertFalse(bodyObj["stream"]!!.jsonPrimitive.boolean)
            assertEquals(2, bodyObj["messages"]!!.jsonArray.size)
            assertEquals("system", bodyObj["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("user", bodyObj["messages"]!!.jsonArray[1].jsonObject["role"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `normalizes base urls and refuses non-https remote or credentialed urls`() {
        val strict = OpenAiCompatChatTransport(
            config = OpenAiCompatEndpointConfig(
                baseUrl = "https://api.example.com",
                model = "gpt-test",
                allowLocalLoopback = false,
            ),
            confirmationPolicy = OutboundChatConfirmationPolicy(prompt = allowAllPrompt),
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            strict.resolveCompletionsUrl("https://api.example.com").first?.toString(),
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            strict.resolveCompletionsUrl("https://api.example.com/v1").first?.toString(),
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            strict.resolveCompletionsUrl("https://api.example.com/v1/chat/completions").first?.toString(),
        )
        assertNull(strict.resolveCompletionsUrl("http://api.example.com").first)
        assertNull(strict.resolveCompletionsUrl("http://127.0.0.1:8080").first)
        assertNull(strict.resolveCompletionsUrl("https://user:pass@api.example.com").first)
        assertNull(strict.resolveCompletionsUrl("https://api.example.com/has space").first)

        val loopbackOptIn = OpenAiCompatChatTransport(
            config = OpenAiCompatEndpointConfig(
                baseUrl = "http://127.0.0.1:8080",
                model = "local-model",
                allowLocalLoopback = true,
            ),
            confirmationPolicy = OutboundChatConfirmationPolicy(prompt = allowAllPrompt),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1/chat/completions",
            loopbackOptIn.resolveCompletionsUrl("http://127.0.0.1:8080").first?.toString(),
        )
        assertNull(
            "allowLocalLoopback must never allow plain http to non-loopback hosts",
            loopbackOptIn.resolveCompletionsUrl("http://example.com").first,
        )
    }

    @Test
    fun `fails closed on private and link-local addresses when loopback opt-in is disabled`() = runTest {
        for (ip in listOf("192.168.1.1", "10.0.0.5", "169.254.169.254", "127.0.0.1")) {
            val transport = OpenAiCompatChatTransport(
                config = OpenAiCompatEndpointConfig(
                    baseUrl = "https://router.example",
                    model = "gpt-test",
                    allowLocalLoopback = false,
                ),
                confirmationPolicy = OutboundChatConfirmationPolicy(broker = fixedBroker, prompt = allowAllPrompt),
                resolve = { listOf(InetAddress.getByName(ip)) },
            )
            val result = transport.complete(listOf(ChatMsg(Role.USER, "hello")))
            assertTrue("Expected NetworkError for $ip, got $result", result is OpenAiChatResult.Failure.NetworkError)
        }
    }

    @Test
    fun `denies outbound call when confirmation gate rejects or private mode is active`() = runTest {
        MockWebServer().use { server ->
            server.start()

            val privateModeTransport = loopbackTransport(
                baseUrl = server.url("/").toString(),
                policy = OutboundChatConfirmationPolicy(
                    privateMode = true,
                    broker = fixedBroker,
                    prompt = allowAllPrompt,
                ),
            )
            val privateResult = privateModeTransport.complete(listOf(ChatMsg(Role.USER, "secret")))
            assertTrue(privateResult is OpenAiChatResult.Denied)
            assertEquals(
                AuditReceiptStatus.DENIED_PRIVATE_MODE,
                (privateResult as OpenAiChatResult.Denied).auditReceipt.status,
            )

            val declinedTransport = loopbackTransport(
                baseUrl = server.url("/").toString(),
                policy = OutboundChatConfirmationPolicy(
                    broker = fixedBroker,
                    prompt = denyAllPrompt,
                ),
            )
            val declinedResult = declinedTransport.complete(listOf(ChatMsg(Role.USER, "hello")))
            assertTrue(declinedResult is OpenAiChatResult.Denied)
            assertEquals(
                AuditReceiptStatus.DENIED_UNCONFIRMED,
                (declinedResult as OpenAiChatResult.Denied).auditReceipt.status,
            )

            val neverAiTransport = loopbackTransport(
                baseUrl = server.url("/").toString(),
                policy = OutboundChatConfirmationPolicy(
                    sourcePackage = "com.bank.app",
                    neverAiPackages = setOf("com.bank.app"),
                    broker = fixedBroker,
                    prompt = allowAllPrompt,
                ),
            )
            val neverAiResult = neverAiTransport.complete(listOf(ChatMsg(Role.USER, "balance")))
            assertTrue(neverAiResult is OpenAiChatResult.Denied)
            assertEquals(
                AuditReceiptStatus.DENIED_NEVER_AI,
                (neverAiResult as OpenAiChatResult.Denied).auditReceipt.status,
            )

            assertEquals("Zero HTTP requests may be sent when denied", 0, server.requestCount)
        }
    }

    @Test
    fun `fails closed when required secret handle resolves blank`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val transport = loopbackTransport(
                baseUrl = server.url("/").toString(),
                secretHandle = "missing_key",
                secretValue = "",
                requireAuth = true,
            )
            val result = transport.complete(listOf(ChatMsg(Role.USER, "hello")))
            assertTrue(result is OpenAiChatResult.Failure.MissingSecret)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `redacts echoed secret on http error and refuses redirects`() = runTest {
        MockWebServer().use { server ->
            val secret = "sk-leak-probe-424242"
            server.enqueue(jsonResponse("""{"error":"bad key $secret"}""", code = 401))
            server.enqueue(
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", "/other")
                    .build(),
            )
            server.start()

            val transport = loopbackTransport(baseUrl = server.url("/").toString(), secretValue = secret)
            val err = transport.complete(listOf(ChatMsg(Role.USER, "hi")))
            assertTrue(err is OpenAiChatResult.Failure.HttpError)
            val httpErr = err as OpenAiChatResult.Failure.HttpError
            assertEquals(401, httpErr.code)
            assertFalse("Secret must be redacted from error detail", httpErr.detail.contains(secret))
            assertTrue(httpErr.detail.contains("[REDACTED]"))

            val redirect = transport.complete(listOf(ChatMsg(Role.USER, "hi")))
            assertTrue(redirect is OpenAiChatResult.Failure.HttpError)
            assertEquals(302, (redirect as OpenAiChatResult.Failure.HttpError).code)
        }
    }

    @Test
    fun `fails closed on oversized response body`() = runTest {
        MockWebServer().use { server ->
            val huge = "x".repeat(2048)
            server.enqueue(jsonResponse("""{"choices":[{"message":{"role":"assistant","content":"$huge"}}]}"""))
            server.start()

            val transport = loopbackTransport(
                baseUrl = server.url("/").toString(),
                maxResponseBytes = 256L,
            )
            val result = transport.complete(listOf(ChatMsg(Role.USER, "hi")))
            assertTrue("Expected ResponseTooLarge, got $result", result is OpenAiChatResult.Failure.ResponseTooLarge)
        }
    }

    @Test
    fun `reports timeout when server delays past readTimeout`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .headersDelay(1_200, TimeUnit.MILLISECONDS)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"choices":[{"message":{"role":"assistant","content":"late"}}]}""")
                    .build(),
            )
            server.start()

            val transport = loopbackTransport(
                baseUrl = server.url("/").toString(),
                readTimeoutMs = 200L,
                callTimeoutMs = 500L,
            )
            val result = transport.complete(listOf(ChatMsg(Role.USER, "hi")))
            assertTrue("Expected Timeout, got $result", result is OpenAiChatResult.Failure.Timeout)
        }
    }

    @Test
    fun `fails closed on malformed json and empty choices`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("not-json"))
            server.enqueue(jsonResponse("""{"choices":[]}"""))
            server.start()

            val transport = loopbackTransport(baseUrl = server.url("/").toString())
            assertTrue(transport.complete(listOf(ChatMsg(Role.USER, "hi"))) is OpenAiChatResult.Failure.InvalidResponse)
            assertTrue(transport.complete(listOf(ChatMsg(Role.USER, "hi"))) is OpenAiChatResult.Failure.InvalidResponse)
        }
    }
}
