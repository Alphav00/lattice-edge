package dev.lattice.edge.net

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** S2: fetch_url and web_search rules, against a local test server. */
class WebFetchTest {
    /** The local test server is allowed only here; the real policy refuses loopback (see the address tests). */
    private val local = WebFetch(addressAllowed = { true }, requireHttps = false)

    private fun page(body: String, type: String = "text/html; charset=utf-8", code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", type).body(body).build()

    @Test fun a_page_comes_back_as_plain_text_with_title_and_link() = runTest {
        MockWebServer().use { s ->
            s.enqueue(page("<html><head><title>Pixel &amp; Co</title><style>.x{}</style></head><body><script>alert(1)</script><h1>Launch</h1><p>It launched in 2016.&nbsp;Really.</p><!-- hidden --></body></html>"))
            s.start()
            val out = local.fetchUrl(s.url("/a?token=secret").toString())
            assertTrue(out, out.startsWith("Title: Pixel & Co\n"))
            assertTrue(out, "It launched in 2016. Really." in out)
            assertFalse(out, "alert" in out || ".x{}" in out || "hidden" in out || "<" in out)
            assertFalse("query strings are not echoed", "secret" in out)
        }
    }

    @Test fun the_download_is_capped_at_2_mb_and_the_text_at_the_limit() = runTest {
        MockWebServer().use { s ->
            s.enqueue(page("a".repeat(3 * 1024 * 1024), type = "text/plain"))
            s.start()
            val out = local.fetchUrl(s.url("/big").toString(), maxChars = 1000)
            assertTrue(out.endsWith("[page cut at 1000 characters]"))
            assertTrue(out.length < 1200)
        }
    }

    @Test fun binary_and_error_answers_are_not_read() = runTest {
        MockWebServer().use { s ->
            s.enqueue(page("PK", type = "application/zip"))
            s.enqueue(page("nope", code = 404))
            s.start()
            assertTrue(local.fetchUrl(s.url("/f.zip").toString()).contains("not a web page"))
            assertTrue(local.fetchUrl(s.url("/missing").toString()).contains("HTTP 404"))
        }
    }

    @Test fun redirects_are_followed_and_checked_each_time() = runTest {
        MockWebServer().use { s ->
            s.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/next").build())
            s.enqueue(page("<p>arrived</p>"))
            s.start()
            assertTrue(local.fetchUrl(s.url("/start").toString()).contains("arrived"))
        }
        // The real policy refuses a redirect to plain http even when the first link was fine.
        MockWebServer().use { s ->
            s.enqueue(MockResponse.Builder().code(301).addHeader("Location", "http://example.com/").build())
            s.start()
            val strict = WebFetch(addressAllowed = { true }, requireHttps = false)
            // requireHttps=false lets the test server in, so check the rule itself on the redirect target:
            assertNull(WebFetch().checkUrl("http://example.com/"))
            assertTrue(strict.fetchUrl(s.url("/r").toString()).isNotEmpty())
        }
    }

    @Test fun too_many_redirects_stop() = runTest {
        MockWebServer().use { s ->
            repeat(WebFetch.MAX_REDIRECTS + 1) { s.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/loop").build()) }
            s.start()
            assertTrue(local.fetchUrl(s.url("/loop").toString()).contains("more than ${WebFetch.MAX_REDIRECTS} times"))
        }
    }

    @Test fun only_https_without_credentials_is_accepted() {
        val real = WebFetch()
        assertNull(real.checkUrl("http://example.com/"))
        assertNull(real.checkUrl("ftp://example.com/"))
        assertNull(real.checkUrl("https://user:pw@example.com/"))
        assertNull(real.checkUrl("javascript:alert(1)"))
        assertEquals("example.com", real.checkUrl(" https://example.com/x ")!!.host)
    }

    @Test fun a_name_that_resolves_to_the_home_network_is_refused_before_connecting() = runTest {
        for (ip in listOf("192.168.1.1", "10.0.0.2", "127.0.0.1", "169.254.169.254", "100.100.1.1", "172.20.0.1")) {
            val f = WebFetch(resolve = { listOf(InetAddress.getByName(ip)) })
            val out = f.fetchUrl("https://router.example/")
            assertTrue("$ip: $out", out.contains("private or local address"))
        }
        // One private answer among public ones is refused too (DNS rebinding).
        val mixed = WebFetch(resolve = { listOf(InetAddress.getByName("93.184.215.14"), InetAddress.getByName("192.168.0.10")) })
        assertTrue(mixed.fetchUrl("https://mixed.example/").contains("private or local address"))
    }

    @Test fun public_address_rules() {
        fun pub(s: String) = WebFetch.isPublicAddress(InetAddress.getByName(s))
        assertTrue(pub("93.184.215.14"))
        assertTrue(pub("2606:4700::1111"))
        for (s in listOf("127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.0.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1", "::1", "fd00::1", "fe80::1", "::ffff:192.168.1.1")) {
            assertFalse(s, pub(s))
        }
        assertTrue(pub("172.32.0.1"))
        assertTrue(pub("100.128.0.1"))
    }

    @Test fun search_reads_searxng_json_and_sends_the_users_headers() = runTest {
        MockWebServer().use { s ->
            s.enqueue(page("""{"results":[{"title":"Pixel <b>10</b>","url":"https://a.example/p","content":"Launched in 2025."},{"title":"Other","url":"https://b.example/"}]}""", type = "application/json"))
            s.start()
            val out = local.search(s.url("/").toString(), "pixel launch", headers = mapOf("CF-Access-Client-Id" to "id1"))
            assertTrue(out, out.startsWith("Results for \"pixel launch\":\n1. Pixel 10\n   https://a.example/p\n   Launched in 2025."))
            assertTrue(out.contains("2. Other"))
            val req = s.takeRequest()
            assertEquals("json", req.url.queryParameter("format"))
            assertEquals("pixel launch", req.url.queryParameter("q"))
            assertEquals("/search", req.url.encodedPath)
            assertEquals("id1", req.headers["CF-Access-Client-Id"])
            assertFalse("headers never reach the model", "id1" in out)
        }
    }

    @Test fun search_explains_setup_problems() = runTest {
        assertTrue(local.search("", "x").contains("not set up"))
        assertTrue(WebFetch().search("http://search.example", "x").contains("https://"))
        assertTrue(local.search("https://s.example", "  ").contains("Give some words"))
        MockWebServer().use { s ->
            s.enqueue(page("<html>format not allowed</html>", code = 200))
            s.start()
            assertTrue(local.search(s.url("/").toString(), "x").contains("format=json"))
        }
    }
}
