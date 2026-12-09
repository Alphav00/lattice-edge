package dev.lattice.edge.tts

import dev.lattice.edge.net.CfAccess
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The health cache's old default clock was the wall clock (System.currentTimeMillis). When that clock
 * was set back (NTP correction, manual time change), `now - healthAt` went negative and stayed below
 * the TTL until the wall clock caught up, so a stale verdict was served for as long as the jump was.
 * The client now uses a monotonic clock, and a clock set back must not keep a stale verdict.
 */
class ChatterboxHealthClockBackwardTest {
    private lateinit var server: MockWebServer
    private var now = 10_000_000_000L

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun client() = ChatterboxClient(
        configProvider = {
            ChatterboxConfig(baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"))
        },
        client = CfAccess.noRedirectClientBuilder(connectTimeoutMs = 2_000, readTimeoutMs = 10_000)
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
        clock = { now },
    )

    @Test fun health_cache_expires_after_the_wall_clock_is_set_back() = runTest {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(MockResponse.Builder().code(200).body("{\"status\":\"healthy\"}").build())
        val c = client()
        assertEquals(ChatterboxFailure.Offline, c.health())

        // The phone's clock is corrected back by one hour, then a full TTL (and more) passes.
        now -= 3_600_000L
        now += 60_000L

        // Over a minute after the probe, the 30 s verdict must no longer be fresh.
        assertNull("stale cached verdict still served after clock went back", c.cachedHealth())
        assertEquals(ChatterboxOnline, c.health())
        assertEquals(2, server.requestCount)
    }
}
