package dev.lattice.edge.runner

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** A fetch the runner refuses, with a plain reason. */
class FetchRefused(message: String) : IOException(message)

data class FetchResult(val status: Int, val body: ByteArray)

/**
 * T23 + T35 (network half): the `fetch_url` tool's only HTTP path. Zero dependencies, JVM 17+ and Android.
 * One DNS lookup; every answer must be public; connect only to those literal addresses (no proxy, no
 * second lookup, so no DNS rebinding); TLS keeps the hostname for SNI and certificate checks; HTTP/1.1
 * GET with no redirects, no compression and a 2^21-byte body cap enforced while reading.
 * Never used for seat transports.
 */
class PinnedFetcher(
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val isAllowed: (InetAddress) -> Boolean = AddressPolicy::isPublic,
    private val connectTimeoutMs: Long = 10_000,
    private val totalTimeoutMs: Long = 20_000,
    private val sslFactory: () -> SSLSocketFactory = { SSLSocketFactory.getDefault() as SSLSocketFactory },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun fetch(raw: String): FetchResult {
        val target = Target.parse(raw)
        val start = clock() // T23-n1: the deadline covers the DNS lookup too
        val deadline = start + totalTimeoutMs
        val addresses = try { resolve(target.host) } catch (e: IOException) { throw FetchRefused("fetch_url: ${target.host} did not resolve.") }
        if (addresses.isEmpty()) throw FetchRefused("fetch_url: ${target.host} did not resolve.")
        addresses.firstOrNull { !isAllowed(it) }?.let { throw FetchRefused("fetch_url refused: ${target.host} resolves to a private or reserved address (${it.hostAddress}).") }

        if (clock() >= deadline) throw FetchRefused("fetch_url: time limit reached.")
        val socket = connect(addresses, target.port, start + connectTimeoutMs)
        try {
            val s: Socket = if (target.https) tls(socket, target, deadline) else socket
            s.soTimeout = remaining(deadline)
            s.getOutputStream().apply { write(target.request().toByteArray(Charsets.US_ASCII)); flush() }
            return HttpResponseReader(DeadlineInput(s, deadline, clock)).read()
        } finally {
            runCatching { socket.close() }
        }
    }

    /** Tries each already-checked address from the single lookup, inside one connect deadline. */
    private fun connect(addresses: List<InetAddress>, port: Int, connectDeadline: Long): Socket {
        var last: IOException? = null
        for (a in addresses) {
            val left = connectDeadline - clock()
            if (left <= 0) break
            val s = Socket(Proxy.NO_PROXY)
            try {
                // T23-3a: left > 0 here (0 would mean "no timeout" to Java); clamp to Int.
                s.connect(InetSocketAddress(a, port), left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                return s
            } catch (e: IOException) {
                runCatching { s.close() }
                last = e
            }
        }
        throw FetchRefused("fetch_url: could not connect (${last?.message ?: "connect deadline passed"}).")
    }

    private fun tls(raw: Socket, target: Target, deadline: Long): SSLSocket {
        val ssl = sslFactory().createSocket(raw, target.host, target.port, true) as SSLSocket
        ssl.sslParameters = sslParameters(ssl.sslParameters, target.host)
        ssl.soTimeout = remaining(deadline) // before the handshake, so a tarpit cannot hang it
        ssl.startHandshake()
        return ssl
    }

    private fun remaining(deadline: Long): Int {
        val left = deadline - clock()
        if (left <= 0) throw FetchRefused("fetch_url: time limit reached.")
        return left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    companion object {
        const val MAX_BODY = 1 shl 21
        const val MAX_HEAD = 16 * 1024

        /** SNI only for DNS names (JDK 17+ throws on IP literals); certificate hostname checks always on. */
        fun sslParameters(base: SSLParameters, host: String): SSLParameters = base.apply {
            endpointIdentificationAlgorithm = "HTTPS"
            serverNames = if (Target.isIpLiteral(host)) emptyList() else listOf(
                try { SNIHostName(host) } catch (e: IllegalArgumentException) { throw FetchRefused("fetch_url refused: $host is not a valid host name.") }, // T23-n3
            )
        }
    }
}

/** A checked URL. */
internal data class Target(val https: Boolean, val host: String, val port: Int, val pathAndQuery: String) {
    fun request(): String {
        val hostHeader = (if (':' in host) "[$host]" else host) + if (port == (if (https) 443 else 80)) "" else ":$port"
        return "GET $pathAndQuery HTTP/1.1\r\nHost: $hostHeader\r\nAccept-Encoding: identity\r\nConnection: close\r\nUser-Agent: lattice-runner\r\n\r\n"
    }

    companion object {
        private fun bad(c: Char) = c.code <= 0x20 || c.code == 0x7f

        fun parse(raw: String): Target {
            if (raw.any(::bad)) throw FetchRefused("fetch_url refused: the address has spaces or control characters.")
            val uri = try { URI(raw.substringBefore('#')) } catch (e: Exception) { throw FetchRefused("fetch_url refused: not a valid address.") }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") throw FetchRefused("fetch_url refused: only http and https.")
            if (uri.rawUserInfo != null) throw FetchRefused("fetch_url refused: no user names in addresses.")
            var host = uri.host ?: throw FetchRefused("fetch_url refused: the address has no host.")
            if (host.startsWith("[")) host = host.removePrefix("[").removeSuffix("]")
            if ('%' in host) throw FetchRefused("fetch_url refused: zone ids are not allowed.")
            host = host.trimEnd('.').lowercase()
            if (host.isEmpty()) throw FetchRefused("fetch_url refused: the address has no host.")
            val port = if (uri.port == -1) (if (scheme == "https") 443 else 80) else uri.port
            if (port !in 1..65535) throw FetchRefused("fetch_url refused: bad port.")
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val pq = if (uri.rawQuery != null) "$path?${uri.rawQuery}" else path
            return Target(scheme == "https", host, port, pq)
        }

        fun isIpLiteral(host: String): Boolean =
            ':' in host || host.split('.').let { p -> p.size == 4 && p.all { it.isNotEmpty() && it.all(Char::isDigit) } }
    }
}

/**
 * Public-address check on raw bytes. IPv4: RFC 6890 special-purpose ranges refused. IPv6: fail closed
 * outside 2000::/3 (covers ::/96, ::ffff:0:0/96, ::ffff:0:0:0/96, 64:ff9b::/96, 100::/64, 5f00::/16, ULA,
 * link-local, multicast), then refuse 2001::/23, 2001:db8::/32, 3fff::/20, and 2002::/16 unless its
 * embedded IPv4 is public. Java returns IPv4-mapped answers as Inet4Address, which the IPv4 table checks.
 */
object AddressPolicy {
    private val v4Blocked = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
        "192.0.0.0/24", "192.0.2.0/24", "192.31.196.0/24", "192.52.193.0/24", "192.88.99.0/24", "192.168.0.0/16",
        "192.175.48.0/24", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4",
    ).map { cidr -> cidr.substringBefore('/').split('.').fold(0L) { a, o -> a * 256 + o.toLong() } to cidr.substringAfter('/').toInt() }

    fun isPublicV4(b: ByteArray): Boolean {
        if (b.size != 4) return false // T23-3b
        val v = b.fold(0L) { a, x -> a * 256 + (x.toLong() and 0xff) }
        return v4Blocked.none { (net, bits) -> (v ushr (32 - bits)) == (net ushr (32 - bits)) }
    }

    fun isPublic(a: InetAddress): Boolean {
        val b = a.address
        return when (a) {
            is Inet4Address -> isPublicV4(b)
            is Inet6Address -> isPublicV6(b)
            else -> false
        }
    }

    fun isPublicV6(b: ByteArray): Boolean {
        if (b.size != 16) return false
        val w0 = ((b[0].toInt() and 0xff) shl 8) or (b[1].toInt() and 0xff)
        val w1 = ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
        if ((w0 and 0xe000) != 0x2000) return false // outside 2000::/3
        if ((w0 == 0x2001) && (w1 and 0xfe00) == 0) return false // 2001::/23
        if (w0 == 0x2001 && w1 == 0x0db8) return false // 2001:db8::/32
        if (w0 == 0x3fff && (w1 and 0xf000) == 0) return false // 3fff::/20
        if (w0 == 0x2002) return isPublicV4(b.copyOfRange(2, 6)) // 6to4: embedded IPv4
        return true
    }
}

/** Every read resets soTimeout to what is left of the total deadline, so a slow trickle cannot outlive it. */
internal class DeadlineInput(private val socket: Socket, private val deadline: Long, private val clock: () -> Long) : InputStream() {
    private val inner = socket.getInputStream()
    private fun arm() {
        val left = deadline - clock()
        if (left <= 0) throw FetchRefused("fetch_url: time limit reached.")
        socket.soTimeout = left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    override fun read(): Int { arm(); return try { inner.read() } catch (e: SocketTimeoutException) { throw FetchRefused("fetch_url: time limit reached.") } }
    override fun read(b: ByteArray, off: Int, len: Int): Int { arm(); return try { inner.read(b, off, len) } catch (e: SocketTimeoutException) { throw FetchRefused("fetch_url: time limit reached.") } }
}

/** Strict HTTP/1.1 response reader: one header budget for status, headers, chunk lines and trailers. */
internal class HttpResponseReader(private val input: InputStream) {
    private var headBudget = PinnedFetcher.MAX_HEAD

    private fun line(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c == -1) throw FetchRefused("fetch_url: the response ended early.")
            if (--headBudget < 0) throw FetchRefused("fetch_url refused: response headers are over 16 KiB.")
            if (c == '\n'.code) break
            out.write(c)
        }
        return out.toString(Charsets.ISO_8859_1).removeSuffix("\r")
    }

    fun read(): FetchResult {
        val status = line().split(' ').getOrNull(1)?.toIntOrNull() ?: throw FetchRefused("fetch_url: not an HTTP response.")
        if (status in 100..199) throw FetchRefused("fetch_url refused: informational ($status) responses are not accepted.")
        if (status in 300..399) throw FetchRefused("fetch_url refused: redirects are not followed ($status).")
        val headers = mutableListOf<Pair<String, String>>()
        while (true) {
            val l = line()
            if (l.isEmpty()) break
            headers += l.substringBefore(':').trim().lowercase() to l.substringAfter(':', "").trim()
        }
        fun all(name: String) = headers.filter { it.first == name }.map { it.second }
        val encodings = all("content-encoding").flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (encodings.any { it != "identity" }) throw FetchRefused("fetch_url refused: compressed responses are not accepted.")
        val te = all("transfer-encoding").flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val lengths = all("content-length").flatMap { it.split(',') }.map { it.trim() }.distinct()
        if (te.isNotEmpty() && all("content-length").isNotEmpty()) throw FetchRefused("fetch_url refused: Transfer-Encoding with Content-Length.")
        if (lengths.size > 1) throw FetchRefused("fetch_url refused: conflicting Content-Length.")
        if (te.isNotEmpty() && te != listOf("chunked")) throw FetchRefused("fetch_url refused: only plain chunked transfer is accepted.")
        val body = when {
            te.isNotEmpty() -> chunked()
            lengths.isNotEmpty() -> {
                val n = lengths.single().toLongOrNull()?.takeIf { it >= 0 } ?: throw FetchRefused("fetch_url refused: bad Content-Length.")
                if (n > PinnedFetcher.MAX_BODY) throw FetchRefused("fetch_url stopped: the page is over 2 MiB.")
                exactly(n.toInt())
            }
            else -> toEnd()
        }
        return FetchResult(status, body)
    }

    /** T23-n2: reads n bytes through an 8 KiB buffer, so memory grows only as bytes arrive. */
    private fun exactly(n: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(n, 8192))
        val buf = ByteArray(8192)
        var left = n
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size))
            if (r == -1) throw FetchRefused("fetch_url: the response ended early.")
            out.write(buf, 0, r)
            left -= r
        }
        return out.toByteArray()
    }

    private fun toEnd(): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val r = input.read(buf)
            if (r == -1) return out.toByteArray()
            if (out.size() + r > PinnedFetcher.MAX_BODY) throw FetchRefused("fetch_url stopped: the page is over 2 MiB.")
            out.write(buf, 0, r)
        }
    }

    private fun chunked(): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = line().substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw FetchRefused("fetch_url refused: bad chunk size.")
            if (size == 0L) break
            if (size > PinnedFetcher.MAX_BODY - out.size()) throw FetchRefused("fetch_url stopped: the page is over 2 MiB.")
            out.write(exactly(size.toInt()))
            if (line().isNotEmpty()) throw FetchRefused("fetch_url refused: bad chunk framing.")
        }
        while (line().isNotEmpty()) Unit // trailers, inside the header budget
        return out.toByteArray()
    }
}
