package dev.lattice.edge.runner

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

/** T23 + T35 network half, offline: a loopback server stands in for the web; the test policy allows loopback only. */
class T23FetcherTest {
    private val loop = InetAddress.getByName("127.0.0.1")

    private fun serve(response: ByteArray, holdOpen: Boolean = false): ServerSocket {
        val server = ServerSocket(0, 1, loop)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    val input = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                    lastRequest = head.toString()
                    if (holdOpen) Thread.sleep(5_000) else s.getOutputStream().apply { write(response); flush() }
                }
            }
        }
        return server
    }

    @Volatile private var lastRequest = ""

    private fun fetcher(vararg addrs: InetAddress, total: Long = 3_000) =
        PinnedFetcher(resolve = { addrs.toList() }, isAllowed = { it.isLoopbackAddress }, connectTimeoutMs = 2_000, totalTimeoutMs = total)

    private fun http(server: ServerSocket, path: String = "/") = "http://example.test:${server.localPort}$path"

    @Test fun plain_200_with_content_length() {
        val s = serve("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello".toByteArray())
        val r = fetcher(loop).fetch(http(s, "/a?b=1#frag"))
        assertEquals(200, r.status); assertArrayEquals("hello".toByteArray(), r.body)
        assertTrue(lastRequest.startsWith("GET /a?b=1 HTTP/1.1\r\n"))
        assertTrue("Host: example.test:${s.localPort}\r\n" in lastRequest)
        assertTrue("Accept-Encoding: identity\r\n" in lastRequest)
    }

    @Test fun chunked_is_read_and_trailers_consumed() {
        val s = serve("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;x=y\r\nde\r\n0\r\nX-T: 1\r\n\r\n".toByteArray())
        assertArrayEquals("abcde".toByteArray(), fetcher(loop).fetch(http(s)).body)
    }

    private fun refused(resp: String) { val s = serve(resp.toByteArray()); assertThrows(FetchRefused::class.java) { fetcher(loop).fetch(http(s)) } }

    @Test fun redirect_refused() = refused("HTTP/1.1 302 Found\r\nLocation: http://10.0.0.1/\r\nContent-Length: 0\r\n\r\n")
    @Test fun informational_refused() = refused("HTTP/1.1 103 Early Hints\r\nLink: </a>\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
    @Test fun gzip_refused_case_insensitive() = refused("HTTP/1.1 200 OK\r\ncontent-encoding: identity, GZip\r\nContent-Length: 0\r\n\r\n")
    @Test fun gzip_chunked_transfer_refused() = refused("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip, chunked\r\n\r\n0\r\n\r\n")
    @Test fun te_with_content_length_refused() = refused("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Length: 3\r\n\r\n0\r\n\r\n")
    @Test fun conflicting_lengths_refused() = refused("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nContent-Length: 4\r\n\r\nabcd")
    @Test fun oversized_chunk_extension_refused() = refused("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n0;" + "a".repeat(20_000) + "\r\n\r\n")
    @Test fun body_over_2_mib_refused_while_reading() = refused("HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(PinnedFetcher.MAX_BODY + 1))

    @Test fun slow_server_hits_the_total_deadline() {
        val s = serve(ByteArray(0), holdOpen = true)
        val t0 = System.currentTimeMillis()
        assertThrows(FetchRefused::class.java) { fetcher(loop, total = 500).fetch(http(s)) }
        assertTrue(System.currentTimeMillis() - t0 < 3_000)
    }

    @Test fun tls_handshake_against_a_silent_server_times_out() {
        val s = serve(ByteArray(0), holdOpen = true)
        val f = PinnedFetcher(resolve = { listOf(loop) }, isAllowed = { it.isLoopbackAddress }, totalTimeoutMs = 500,
            sslFactory = { SSLContext.getDefault().socketFactory })
        val t0 = System.currentTimeMillis()
        assertThrows(Exception::class.java) { f.fetch("https://example.test:${s.localPort}/") }
        assertTrue(System.currentTimeMillis() - t0 < 3_000)
    }

    @Test fun dual_stack_falls_through_to_the_next_checked_address() {
        val s = serve("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
        val dead = InetAddress.getByName("127.0.0.2") // nothing listens on this loopback address's port
        val r = fetcher(dead, loop).fetch(http(s))
        assertArrayEquals("ok".toByteArray(), r.body)
    }

    @Test fun any_private_answer_refuses_the_whole_fetch_before_connecting() {
        val f = PinnedFetcher(resolve = { listOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.0.0.5")) })
        assertThrows(FetchRefused::class.java) { f.fetch("http://example.test/") }
    }

    @Test fun url_hygiene() {
        listOf("http://a.test/x\r\nHost: evil", "http://a.test/ x", "ftp://a.test/", "http://u:p@a.test/", "http://[fe80::1%25eth0]/", "http://a.test:0/")
            .forEach { assertThrows(it, FetchRefused::class.java) { Target.parse(it) } }
        assertEquals("/", Target.parse("https://a.test").pathAndQuery)
        assertFalse("Host: a.test:443" in Target.parse("https://a.test:443/").request())
        assertTrue("Host: [2606:4700::1111]\r\n" in Target.parse("https://[2606:4700::1111]/").request())
    }

    @Test fun sni_skipped_for_ip_literals_but_hostname_check_always_on() {
        val base = SSLContext.getDefault().defaultSSLParameters
        val ip = PinnedFetcher.sslParameters(base, "1.1.1.1")
        assertEquals("HTTPS", ip.endpointIdentificationAlgorithm); assertTrue(ip.serverNames.isEmpty())
        val v6 = PinnedFetcher.sslParameters(SSLContext.getDefault().defaultSSLParameters, "2606:4700::1111")
        assertTrue(v6.serverNames.isEmpty())
        val dns = PinnedFetcher.sslParameters(SSLContext.getDefault().defaultSSLParameters, "example.com")
        assertEquals(1, dns.serverNames.size)
    }

    @Test fun address_table() {
        fun pub(a: String) = AddressPolicy.isPublic(InetAddress.getByName(a))
        listOf("93.184.216.34", "1.1.1.1", "2606:4700:4700::1111", "2002:5db8:d822::1").forEach { assertTrue(it, pub(it)) }
        listOf("10.1.2.3", "127.0.0.1", "169.254.169.254", "100.64.0.1", "192.0.0.8", "192.88.99.1", "198.18.0.1", "255.255.255.255",
            "::1", "::", "fe80::1", "fc00::1", "ff02::1", "64:ff9b::a00:1", "100::1", "5f00::1", "3fff::1", "2001:db8::1",
            "2001::1", "2001:2::1", "2001:10::1", "2002:0a00:0001::1", "::ffff:10.0.0.1", "::10.0.0.1").forEach { assertFalse(it, pub(it)) }
    }

    // ---- R4-audit T23-1: chunk sizes cannot overflow the 2 MiB cap ----
    private fun refused(block: () -> Unit): String = try { block(); "" } catch (e: FetchRefused) { e.message ?: "refused" }

    @Test fun r4_huge_or_malformed_chunk_sizes_are_refused_not_crashed() {
        for (size in listOf("7fffffffffffffff", "8000000000000000", "-1", "zz", "ffffffffffffffffff")) {
            val s = serve("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n1\r\na\r\n$size\r\n".toByteArray())
            assertTrue(size, refused { fetcher(loop).fetch(http(s)) }.isNotEmpty())
        }
        val ok = serve("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n1\r\na\r\n2\r\nbc\r\n0\r\n\r\n".toByteArray())
        assertArrayEquals("abc".toByteArray(), fetcher(loop).fetch(http(ok)).body)
    }

    // ---- R4-audit T23-3a / n1: an exhausted deadline fails closed before connect ----
    @Test fun r4_deadline_spent_in_dns_fails_closed_and_a_fast_lookup_connects() {
        var now = 0L
        val slow = PinnedFetcher(resolve = { now += 10_000; listOf(loop) }, isAllowed = { it.isLoopbackAddress }, totalTimeoutMs = 5_000, clock = { now })
        assertTrue(refused { slow.fetch("http://example.test:1/") }.contains("time limit"))
        val s = serve("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
        val big = PinnedFetcher(resolve = { listOf(loop) }, isAllowed = { it.isLoopbackAddress }, connectTimeoutMs = Long.MAX_VALUE / 4, totalTimeoutMs = 3_000)
        assertArrayEquals("ok".toByteArray(), big.fetch(http(s)).body) // huge connect timeout is clamped, not wrapped negative
    }

    // ---- R4-audit T23-3b: address byte lengths ----
    @Test fun r4_wrong_length_addresses_are_not_public() {
        assertFalse(AddressPolicy.isPublicV4(ByteArray(3)))
        assertFalse(AddressPolicy.isPublicV4(ByteArray(16)))
        assertTrue(AddressPolicy.isPublicV4(byteArrayOf(8, 8, 8, 8)))
        assertFalse(AddressPolicy.isPublicV6(ByteArray(4)))
    }

    // ---- R4-audit T23-n3: malformed SNI names are refused, valid names pass ----
    @Test fun r4_bad_sni_name_is_a_fetch_refusal() {
        assertTrue(refused { PinnedFetcher.sslParameters(javax.net.ssl.SSLParameters(), "bad..name") }.isNotEmpty())
        assertEquals(1, PinnedFetcher.sslParameters(javax.net.ssl.SSLParameters(), "example.com").serverNames.size)
    }

    // ---- R4-audit T23-n2: a declared length larger than what arrives ends early, without a full pre-allocation ----
    @Test fun r4_short_body_is_refused() {
        val s = serve("HTTP/1.1 200 OK\r\nContent-Length: 2000000\r\n\r\nshort".toByteArray())
        assertTrue(refused { fetcher(loop).fetch(http(s)) }.isNotEmpty())
    }
}
