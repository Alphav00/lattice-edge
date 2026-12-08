package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

/**
 * Cloudflare serves both its origin-down pages (502 / 530, tunnel or PC offline) and some Access
 * login pages as text/html. Only the Access pages may be reported as "Access rejected".
 */
class OwuiCloudflareHtmlPageTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun engine() = OwuiEngine(
        configProvider = {
            OwuiConfig(
                baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"),
                cfClientId = "test-id", cfClientSecret = "test-secret", apiKey = "test-key", model = "llama3",
            )
        },
        toolRunner = null,
        pollIntervalMs = 1,
        client = OwuiEngine.defaultClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
    )

    private fun htmlPage(code: Int) = MockResponse.Builder().code(code)
        .addHeader("Content-Type", "text/html; charset=UTF-8")
        .body("<!DOCTYPE html><html><title>Cloudflare</title></html>")
        .build()

    @Test fun test_connection_on_cloudflare_502_html_page_is_not_reported_as_access_rejection() = runTest {
        server.enqueue(htmlPage(502))
        val r = engine().testConnection()
        assertFalse(r.ok)
        assertNotEquals("origin-down 502 page misread as an Access rejection", OwuiEngine.ACCESS_REJECTED, r.message)
    }

    @Test fun chat_on_cloudflare_502_html_page_reports_the_http_status() = runTest {
        // Model lookup and the chat request both hit the down origin.
        server.enqueue(htmlPage(502))
        server.enqueue(htmlPage(502))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        val err = events.last() as ChatEvent.Error
        assertEquals("Open WebUI HTTP 502", err.message)
    }

    @Test fun test_connection_on_html_access_login_page_is_still_an_access_rejection() = runTest {
        server.enqueue(htmlPage(200))
        server.enqueue(htmlPage(403))
        val e = engine()
        for (code in listOf(200, 403)) {
            val r = e.testConnection()
            assertEquals(code, r.httpCode)
            assertEquals(OwuiEngine.ACCESS_REJECTED, r.message)
            assertFalse(r.ok)
        }
    }
}
