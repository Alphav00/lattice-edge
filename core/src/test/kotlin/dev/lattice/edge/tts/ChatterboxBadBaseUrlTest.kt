package dev.lattice.edge.tts

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A saved base URL that starts with "https://" but is not a valid URL (a stray space, a bad port)
 * must read as not configured. Before the fix it passed [ChatterboxConfig.configured], OkHttp threw
 * IllegalArgumentException while building the request, and the Status and Settings screens, which
 * call health() with no try/catch, crashed.
 */
class ChatterboxBadBaseUrlTest {
    private fun client(url: String) = ChatterboxClient(configProvider = { ChatterboxConfig(baseUrl = url) })

    @Test fun health_with_a_space_in_the_host_is_not_configured_not_a_crash() = runTest {
        val r = runCatching { client("https://voice pathofphi.com").health() }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as HealthResult), r)
    }

    @Test fun voices_with_a_bad_port_is_not_configured_not_a_crash() = runTest {
        val r = runCatching { client("https://voice.pathofphi.com:99999").voices() }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as VoicesResult), r)
    }

    @Test fun synthesize_with_a_space_in_the_host_is_not_configured_not_a_crash() = runTest {
        val r = runCatching { client("https://voice pathofphi.com").synthesize("Hi.", "") }
        assertEquals(Result.success(ChatterboxFailure.NotConfigured as SynthesisResult), r)
    }

    @Test fun settings_decode_keeps_the_bad_url_so_the_client_sees_it() {
        // normalizeBaseUrl only trims, so the bad value reaches the client unchanged.
        assertEquals("https://voice pathofphi.com", ChatterboxSettings.normalizeBaseUrl(" https://voice pathofphi.com/ "))
    }

    @Test fun valid_https_urls_are_still_configured_and_plain_http_is_not() {
        assertTrue(ChatterboxConfig(baseUrl = ChatterboxConfig.DEFAULT_BASE_URL).configured)
        assertTrue(ChatterboxConfig(baseUrl = "https://voice.pathofphi.com:8443/tts/").configured)
        assertFalse(ChatterboxConfig(baseUrl = "http://voice.pathofphi.com").configured)
    }

    @Test fun a_base_url_with_a_path_and_trailing_slash_still_reaches_the_right_path() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            // MockWebServer is plain http; the config must be https, so the client swaps it back.
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build()
            val base = server.url("/tts/").toString().replace("http://", "https://")
            val c = ChatterboxClient(configProvider = { ChatterboxConfig(baseUrl = base) }, client = http)
            assertEquals(ChatterboxOnline, c.health())
            assertEquals("/tts/health", server.takeRequest().url.encodedPath)
        }
    }

    @Test fun a_speech_path_with_a_query_string_reaches_the_server_unencoded() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse.Builder().code(200).addHeader("Content-Type", "audio/wav")
                    .body(Buffer().write(WavTest.simpleWav())).build(),
            )
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build()
            val base = server.url("/").toString().trimEnd('/').replace("http://", "https://")
            val c = ChatterboxClient(
                configProvider = { ChatterboxConfig(baseUrl = base, speechPath = "/v1/audio/speech?stream=false") },
                client = http,
            )
            assertTrue(c.synthesize("Hi.", "") is ChatterboxAudio)
            // The query must stay a query, not be encoded into the path as %3F.
            assertEquals("/v1/audio/speech?stream=false", server.takeRequest().target)
        }
    }
}
