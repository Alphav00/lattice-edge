package dev.lattice.edge.tts

import dev.lattice.edge.net.CfAccess
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ChatterboxClientTest {
    private lateinit var server: MockWebServer

    // Test-only dummy values; not real credentials.
    private val cfId = "test-client-id.access"
    private val cfSecret = "test-client-secret"
    private val apiKey = "test-chatterbox-key"

    private var online = true
    private var now = 1_000_000L

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun config(
        apiKey: String = this.apiKey,
        cfId: String = this.cfId,
        cfSecret: String = this.cfSecret,
        privateMode: Boolean = false,
        model: String? = null,
    ) = ChatterboxConfig(
        // MockWebServer is plain http; ChatterboxConfig.configured demands https, so the test client swaps it back.
        baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"),
        cfClientId = cfId, cfClientSecret = cfSecret, apiKey = apiKey,
        privateMode = privateMode, model = model,
    )

    /** [unknownLength] drops the body's Content-Length, as a chunked or streamed reply would. */
    private fun httpClient(readTimeoutMs: Long = 60_000, unknownLength: Boolean = false): OkHttpClient =
        CfAccess.noRedirectClientBuilder(connectTimeoutMs = 2_000, readTimeoutMs = readTimeoutMs)
            .addInterceptor { chain ->
                val req = chain.request()
                val resp = chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
                if (!unknownLength) resp else resp.newBuilder()
                    .removeHeader("Content-Length")
                    .body(resp.body.source().asResponseBody(resp.body.contentType(), -1L))
                    .build()
            }.build()

    private fun client(
        cfg: ChatterboxConfig = config(),
        readTimeoutMs: Long = 60_000,
        unknownLength: Boolean = false,
        maxAudioBytes: Long = ChatterboxClient.MAX_AUDIO_BYTES,
        maxJsonBytes: Long = ChatterboxClient.MAX_JSON_BYTES,
    ) = ChatterboxClient(
        configProvider = { cfg },
        network = { online },
        client = httpClient(readTimeoutMs, unknownLength),
        clock = { now },
        maxAudioBytes = maxAudioBytes,
        maxJsonBytes = maxJsonBytes,
    )

    private fun wavResp(bytes: ByteArray = WavTest.simpleWav(), delaySeconds: Long = 0): MockResponse {
        val b = MockResponse.Builder().code(200)
            .addHeader("Content-Type", "audio/wav").body(Buffer().write(bytes))
        if (delaySeconds > 0) b.headersDelay(delaySeconds, TimeUnit.SECONDS)
        return b.build()
    }

    private fun jsonResp(body: String, code: Int = 200) = MockResponse.Builder().code(code)
        .addHeader("Content-Type", "application/json").body(body).build()

    private fun status(code: Int, contentType: String? = null): MockResponse {
        val b = MockResponse.Builder().code(code)
        if (contentType != null) b.addHeader("Content-Type", contentType).body("<html>x</html>")
        return b.build()
    }

    @Test fun synthesize_posts_openai_body_with_access_and_bearer_headers() = runTest {
        server.enqueue(wavResp())
        val r = client().synthesize("Hello there", "Emily")
        assertTrue(r.toString(), r is ChatterboxAudio)
        r as ChatterboxAudio
        assertEquals(24_000, r.sampleRate)
        assertEquals(1, r.channels)
        assertArrayEquals(WavTest.SAMPLES, r.pcm)

        val rec = server.takeRequest()
        assertEquals("POST", rec.method)
        assertEquals("/v1/audio/speech", rec.url.encodedPath)
        assertEquals(cfId, rec.headers[CfAccess.HEADER_CF_ID])
        assertEquals(cfSecret, rec.headers[CfAccess.HEADER_CF_SECRET])
        assertEquals("Bearer $apiKey", rec.headers["Authorization"])
        val body = rec.body!!.utf8()
        assertTrue(body, body.contains("\"input\":\"Hello there\""))
        assertTrue(body, body.contains("\"voice\":\"Emily\""))
        assertFalse(body, body.contains("\"model\""))
    }

    @Test fun model_is_sent_only_when_configured() = runTest {
        server.enqueue(wavResp())
        client(config(model = "chatterbox")).synthesize("hi", "Emily")
        assertTrue(server.takeRequest().body!!.utf8().contains("\"model\":\"chatterbox\""))
    }

    @Test fun no_bearer_when_key_empty_and_no_cf_headers_when_token_unset() = runTest {
        server.enqueue(wavResp())
        client(config(apiKey = "", cfId = "", cfSecret = "")).synthesize("hi", "Emily")
        val rec = server.takeRequest()
        assertNull(rec.headers["Authorization"])
        assertNull(rec.headers[CfAccess.HEADER_CF_ID])
        assertNull(rec.headers[CfAccess.HEADER_CF_SECRET])
    }

    @Test fun custom_speech_path_is_used() = runTest {
        server.enqueue(wavResp())
        val cfg = ChatterboxConfig(
            baseUrl = config().baseUrl + "/", speechPath = "tts/speak",
        )
        client(cfg).synthesize("hi", "")
        val rec = server.takeRequest()
        assertEquals("/tts/speak", rec.url.encodedPath)
        assertFalse(rec.body!!.utf8().contains("\"voice\""))
    }

    @Test fun private_mode_sends_nothing_at_all() = runTest {
        val c = client(config(privateMode = true))
        assertEquals(ChatterboxFailure.BlockedPrivate, c.synthesize("secret text", "Emily"))
        assertEquals(ChatterboxFailure.BlockedPrivate, c.voices())
        assertEquals(ChatterboxFailure.BlockedPrivate, c.health())
        assertEquals(0, server.requestCount)
    }

    @Test fun private_mode_wins_over_missing_config() = runTest {
        val c = ChatterboxClient(
            configProvider = { ChatterboxConfig(baseUrl = "", privateMode = true) },
            client = httpClient(),
        )
        assertEquals(ChatterboxFailure.BlockedPrivate, c.synthesize("hi", "Emily"))
        assertEquals(0, server.requestCount)
    }

    @Test fun unconfigured_or_plain_http_sends_nothing() = runTest {
        val none = ChatterboxClient(configProvider = { null }, client = httpClient())
        assertEquals(ChatterboxFailure.NotConfigured, none.synthesize("hi", "Emily"))
        val http = ChatterboxClient(
            configProvider = { ChatterboxConfig(baseUrl = server.url("/").toString()) },
            client = httpClient(),
        )
        assertEquals(ChatterboxFailure.NotConfigured, http.health())
        assertEquals(0, server.requestCount)
    }

    @Test fun offline_network_sends_nothing() = runTest {
        online = false
        val c = client()
        assertEquals(ChatterboxFailure.Offline, c.synthesize("hi", "Emily"))
        assertEquals(ChatterboxFailure.Offline, c.health())
        assertEquals(0, server.requestCount)
    }

    @Test fun unreachable_host_is_offline() = runTest {
        val dead = MockWebServer().also { it.start() }
        val url = dead.url("/").toString().trimEnd('/').replace("http://", "https://")
        dead.close()
        val c = ChatterboxClient(
            configProvider = { ChatterboxConfig(baseUrl = url) },
            client = httpClient(),
        )
        assertEquals(ChatterboxFailure.Offline, c.synthesize("hi", "Emily"))
    }

    @Test fun access_redirect_and_html_are_access_rejected() = runTest {
        server.enqueue(
            MockResponse.Builder().code(302)
                .addHeader("Location", "https://example.cloudflareaccess.com/cdn-cgi/access/login").build(),
        )
        server.enqueue(status(200, "text/html; charset=utf-8"))
        server.enqueue(status(403, "text/html"))
        val c = client()
        assertEquals(ChatterboxFailure.AccessRejected, c.synthesize("hi", "Emily"))
        assertEquals(ChatterboxFailure.AccessRejected, c.synthesize("hi", "Emily"))
        assertEquals(ChatterboxFailure.AccessRejected, c.synthesize("hi", "Emily"))
    }

    @Test fun status_codes_map_to_typed_failures() = runTest {
        server.enqueue(jsonResp("""{"detail":"bad key"}""", 401))
        server.enqueue(jsonResp("""{"detail":"forbidden"}""", 403))
        server.enqueue(jsonResp("""{"detail":"boom"}""", 500))
        server.enqueue(jsonResp("""{"detail":"bad"}""", 422))
        server.enqueue(status(530, "text/html"))
        val c = client()
        assertEquals(ChatterboxFailure.Unauthorized(401), c.synthesize("hi", "Emily"))
        assertEquals(ChatterboxFailure.Unauthorized(403), c.synthesize("hi", "Emily"))
        assertEquals(ChatterboxFailure.HttpError(500), c.synthesize("hi", "Emily"))
        assertEquals(ChatterboxFailure.HttpError(422), c.synthesize("hi", "Emily"))
        // Cloudflare's origin-down page is HTML but means the server is down, not Access.
        assertEquals(ChatterboxFailure.Offline, c.synthesize("hi", "Emily"))
    }

    @Test fun slow_server_times_out() = runTest {
        server.enqueue(wavResp(delaySeconds = 3))
        assertEquals(ChatterboxFailure.Timeout, client(readTimeoutMs = 300).synthesize("hi", "Emily"))
    }

    @Test fun cancel_stops_a_stalled_call_promptly() = runBlocking {
        server.enqueue(wavResp(delaySeconds = 8))
        val c = client()
        val job = async(Dispatchers.Default, start = CoroutineStart.DEFAULT) { c.synthesize("hi", "Emily") }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val start = System.nanoTime()
        job.cancel()
        withTimeout(3_000) { job.join() }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(job.isCancelled)
        assertTrue("cancel took $ms ms", ms < 3_000)
    }

    @Test fun non_wav_body_is_bad_audio() = runTest {
        server.enqueue(jsonResp("""{"audio":"base64..."}"""))
        server.enqueue(wavResp(WavTest.riff(WavTest.fmt())))
        val c = client()
        assertTrue(c.synthesize("hi", "Emily") is ChatterboxFailure.BadAudio)
        assertTrue(c.synthesize("hi", "Emily") is ChatterboxFailure.BadAudio)
    }

    @Test fun wav_with_extra_chunks_decodes() = runTest {
        val bytes = WavTest.riff(
            WavTest.chunk("LIST", byteArrayOf(1, 2, 3)),
            WavTest.fmt(sampleRate = 22_050),
            WavTest.chunk("data", WavTest.SAMPLES),
        )
        server.enqueue(wavResp(bytes))
        val r = client().synthesize("hi", "Emily") as ChatterboxAudio
        assertEquals(22_050, r.sampleRate)
        assertArrayEquals(WavTest.SAMPLES, r.pcm)
    }

    @Test fun voices_object_shape_from_first_path() = runTest {
        server.enqueue(jsonResp("""{"voices":[{"name":"Emily","path":"x.wav"},{"name":"Ash"}],"count":2}"""))
        val r = client().voices()
        assertEquals(ChatterboxVoices(listOf("Emily", "Ash")), r)
        val rec = server.takeRequest()
        assertEquals("/v1/audio/voices", rec.url.encodedPath)
        assertEquals("Bearer $apiKey", rec.headers["Authorization"])
        assertEquals(cfId, rec.headers[CfAccess.HEADER_CF_ID])
    }

    @Test fun voices_falls_back_to_second_path_and_reads_plain_list() = runTest {
        server.enqueue(jsonResp("""{"detail":"Not Found"}""", 404))
        server.enqueue(jsonResp("""["Emily", {"voice_id":"Ash"}, {"id":"Bo"}]"""))
        assertEquals(ChatterboxVoices(listOf("Emily", "Ash", "Bo")), client().voices())
        assertEquals("/v1/audio/voices", server.takeRequest().url.encodedPath)
        assertEquals("/v1/voices", server.takeRequest().url.encodedPath)
    }

    @Test fun voices_unknown_shape_or_both_missing_is_typed_failure() = runTest {
        server.enqueue(jsonResp("""{"speakers":{"a":1}}"""))
        assertTrue(client().voices() is ChatterboxFailure.BadResponse)
        server.enqueue(jsonResp("{}", 404))
        server.enqueue(jsonResp("{}", 404))
        assertEquals(ChatterboxFailure.HttpError(404), client().voices())
        server.enqueue(status(302))
        assertEquals(ChatterboxFailure.AccessRejected, client().voices())
    }

    @Test fun health_is_cached_for_ttl_and_invalidated_on_demand() = runTest {
        server.enqueue(jsonResp("""{"status":"healthy"}"""))
        server.enqueue(status(503))
        server.enqueue(jsonResp("""{"status":"healthy"}"""))
        val c = client()
        assertEquals(ChatterboxOnline, c.health())
        val rec = server.takeRequest()
        assertEquals("GET", rec.method)
        assertEquals("/health", rec.url.encodedPath)
        assertEquals(cfId, rec.headers[CfAccess.HEADER_CF_ID])

        now += 10_000
        assertEquals(ChatterboxOnline, c.health())
        assertEquals(1, server.requestCount)

        now += 25_000 // past the 30 s TTL
        assertEquals(ChatterboxFailure.Offline, c.health())
        assertEquals(2, server.requestCount)

        c.invalidateHealth()
        assertEquals(ChatterboxOnline, c.health())
        assertEquals(3, server.requestCount)
    }

    @Test fun cached_health_reads_without_a_request_and_follows_ttl_and_invalidate() = runTest {
        server.enqueue(status(503))
        val c = client()
        assertEquals(null, c.cachedHealth())
        assertEquals(ChatterboxFailure.Offline, c.health())
        assertEquals(ChatterboxFailure.Offline, c.cachedHealth())
        now += 35_000 // past the 30 s TTL
        assertEquals(null, c.cachedHealth())
        assertEquals(1, server.requestCount)
        now -= 35_000
        assertEquals(ChatterboxFailure.Offline, c.cachedHealth())
        c.invalidateHealth()
        assertEquals(null, c.cachedHealth())
        assertEquals(1, server.requestCount)
    }

    @Test fun timed_out_health_probe_is_cached_as_timeout() = runTest {
        // A hung server: the probe hits its own limit, so it ends and is stored for the TTL.
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                .body("{}").headersDelay(5, TimeUnit.SECONDS).build(),
        )
        val c = ChatterboxClient(
            configProvider = { config() },
            network = { online },
            client = httpClient(),
            clock = { now },
            healthTimeoutMs = 300,
        )
        assertEquals(ChatterboxFailure.Timeout, c.health())
        assertEquals(1, server.requestCount)
        now += 10_000
        // Still within the TTL: answered from the cache, nothing sent.
        assertEquals(ChatterboxFailure.Timeout, c.health())
        assertEquals(1, server.requestCount)
    }

    @Test fun oversized_audio_is_bad_audio_with_and_without_content_length() = runTest {
        val wav = WavTest.simpleWav()
        val cap = wav.size.toLong() - 1
        server.enqueue(wavResp(wav))
        assertEquals(
            ChatterboxFailure.BadAudio("too large"),
            client(maxAudioBytes = cap).synthesize("hi", "Emily"),
        )
        server.enqueue(wavResp(wav))
        assertEquals(
            ChatterboxFailure.BadAudio("too large"),
            client(maxAudioBytes = cap, unknownLength = true).synthesize("hi", "Emily"),
        )
        // Exactly at the cap is fine, with or without a length.
        server.enqueue(wavResp(wav))
        assertTrue(client(maxAudioBytes = wav.size.toLong(), unknownLength = true).synthesize("hi", "Emily") is ChatterboxAudio)
        server.enqueue(wavResp(wav))
        assertTrue(client(maxAudioBytes = wav.size.toLong()).synthesize("hi", "Emily") is ChatterboxAudio)
    }

    @Test fun oversized_voices_body_is_bad_response() = runTest {
        val body = """["Emily","Ash"]"""
        server.enqueue(jsonResp(body))
        assertEquals(
            ChatterboxFailure.BadResponse("voices: too large"),
            client(maxJsonBytes = 4).voices(),
        )
        server.enqueue(jsonResp(body))
        assertEquals(
            ChatterboxFailure.BadResponse("voices: too large"),
            client(maxJsonBytes = 4, unknownLength = true).voices(),
        )
        assertEquals(2, server.requestCount)
    }

    @Test fun html_404_is_http_error_so_voices_falls_back() = runTest {
        server.enqueue(status(404, "text/html"))
        server.enqueue(jsonResp("""["Emily"]"""))
        assertEquals(ChatterboxVoices(listOf("Emily")), client().voices())
        assertEquals(2, server.requestCount)
        server.enqueue(status(405, "text/html; charset=utf-8"))
        assertEquals(ChatterboxFailure.HttpError(405), client().synthesize("hi", "Emily"))
        server.enqueue(status(401, "text/html"))
        assertEquals(ChatterboxFailure.AccessRejected, client().synthesize("hi", "Emily"))
    }

    @Test fun probe_in_flight_during_invalidate_is_not_cached() = runBlocking {
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                .body("""{"status":"healthy"}""").headersDelay(1, TimeUnit.SECONDS).build(),
        )
        server.enqueue(jsonResp("""{"status":"healthy"}"""))
        val c = client()
        val probe = async(Dispatchers.Default) { c.health() }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        c.invalidateHealth()
        assertEquals(ChatterboxOnline, probe.await())
        // The stale probe answered its caller but did not fill the cache: this one goes out.
        assertEquals(ChatterboxOnline, c.health())
        assertEquals(2, server.requestCount)
        // And the fresh result is cached as usual.
        assertEquals(ChatterboxOnline, c.health())
        assertEquals(2, server.requestCount)
    }

    @Test fun config_to_string_hides_secrets() {
        val s = config().toString()
        assertFalse(s.contains(cfSecret))
        assertFalse(s.contains(apiKey))
        assertFalse(s.contains(cfId))
    }
}
