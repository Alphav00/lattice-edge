package dev.lattice.edge.tts

import dev.lattice.edge.net.CfAccess
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * A Cloudflare service-token id or secret, or an API key, pasted with a character OkHttp will not
 * put in a header (a zero-width space or a typographic quote from a chat app or a PDF) must read as
 * not configured. Before the fix OkHttp's header() threw IllegalArgumentException while the request
 * was built, outside execute()'s error handling, and the Status and Settings screens, which call
 * health() with no try/catch, crashed.
 */
class ChatterboxHeaderValueTest {
    private lateinit var server: MockWebServer

    // Test-only dummy values; not real credentials.
    private val cfId = "test-client-id.access"
    private val cfSecret = "test-client-secret"
    private val apiKey = "test-chatterbox-key"

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun client(cfId: String = this.cfId, cfSecret: String = this.cfSecret, apiKey: String = this.apiKey) =
        ChatterboxClient(
            configProvider = {
                ChatterboxConfig(
                    // MockWebServer is plain http; the config must be https, so the client swaps it back.
                    baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"),
                    cfClientId = cfId, cfClientSecret = cfSecret, apiKey = apiKey,
                )
            },
            client = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
        )

    @Test fun health_with_a_zero_width_space_in_the_access_client_id_is_not_configured_not_a_crash() = runTest {
        val r = runCatching { client(cfId = "$cfId​").health() }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as HealthResult), r)
        assertEquals(0, server.requestCount)
    }

    @Test fun voices_with_a_typographic_quote_in_the_access_secret_is_not_configured_not_a_crash() = runTest {
        val r = runCatching { client(cfSecret = "“$cfSecret”").voices() }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as VoicesResult), r)
        assertEquals(0, server.requestCount)
    }

    @Test fun synthesize_with_a_zero_width_space_in_the_api_key_is_not_configured_not_a_crash() = runTest {
        val r = runCatching { client(apiKey = "​$apiKey").synthesize("Hi.", "") }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as SynthesisResult), r)
        assertEquals(0, server.requestCount)
    }

    @Test fun ascii_tokens_and_key_are_still_sent_as_headers() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        assertEquals(ChatterboxOnline, client().health())
        val req = server.takeRequest()
        assertEquals(cfId, req.headers[CfAccess.HEADER_CF_ID])
        assertEquals(cfSecret, req.headers[CfAccess.HEADER_CF_SECRET])
        assertEquals("Bearer $apiKey", req.headers["Authorization"])
    }

    @Test fun a_tab_inside_a_value_is_allowed_and_the_headers_are_sent() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        assertEquals(ChatterboxOnline, client(cfSecret = "test\tsecret", apiKey = "test\tkey").health())
        val req = server.takeRequest()
        assertEquals("test\tsecret", req.headers[CfAccess.HEADER_CF_SECRET])
        assertEquals("Bearer test\tkey", req.headers["Authorization"])
    }

    @Test fun a_del_character_in_a_value_is_not_configured() = runTest {
        val r = runCatching { client(apiKey = "$apiKey\u007F").health() }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as HealthResult), r)
        assertEquals(0, server.requestCount)
    }

    @Test fun a_non_ascii_api_key_with_blank_access_values_is_not_configured() = runTest {
        val r = runCatching { client(cfId = "", cfSecret = "", apiKey = "$apiKey\u200B").health() }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as HealthResult), r)
        assertEquals(0, server.requestCount)
    }

    @Test fun a_non_ascii_access_id_is_ignored_when_the_secret_is_blank_because_neither_is_sent() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        assertEquals(ChatterboxOnline, client(cfId = "$cfId​", cfSecret = "").health())
        assertEquals(null, server.takeRequest().headers[CfAccess.HEADER_CF_ID])
    }
}
