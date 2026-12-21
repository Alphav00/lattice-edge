package dev.lattice.edge.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * S2: the two built-in tools that use the network, run on the phone with no server in between.
 *
 * fetch_url: one https page, read on the phone and turned into plain text for the model. https only, public
 * addresses only (checked when the name resolves, so a redirect or a DNS answer cannot point it at the
 * home network), at most [MAX_REDIRECTS] redirects (each checked again), [MAX_BYTES] read, [TIMEOUT_MS] in all.
 *
 * web_search: the user's own SearXNG instance (its JSON API), at the address the user set. The model never
 * picks the server. Results come back as a short numbered list of title, link and snippet.
 *
 * Both are refused in Private mode and in turns that must stay on the phone (the caller checks that, see
 * [dev.lattice.edge.router.OffDeviceToolGate]); this class only fetches. Output is plain text the caller
 * fences as data.
 */
class WebFetch(
    /** Public addresses only by default; tests pass a policy that lets the local test server through. */
    private val addressAllowed: (InetAddress) -> Boolean = ::isPublicAddress,
    /** False only in tests (the local test server has no TLS). */
    private val requireHttps: Boolean = true,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    base: OkHttpClient = OkHttpClient(),
) {
    private val client: OkHttpClient = base.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        // Direct only: through a proxy the proxy would resolve the name, and the address check below would not run.
        .proxy(java.net.Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = resolve(hostname)
                val ok = all.filter(addressAllowed)
                if (ok.isEmpty() || ok.size != all.size) throw IOException("$hostname points to a private or local address")
                return ok
            }
        })
        .build()

    /** The user-facing text for one fetch: title, final link and the page text, or a plain refusal. */
    suspend fun fetchUrl(raw: String, maxChars: Int = MAX_TEXT_CHARS): String = withContext(Dispatchers.IO) {
        var url = checkUrl(raw) ?: return@withContext refusal(raw)
        try {
            repeat(MAX_REDIRECTS + 1) {
                val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "text/html,text/plain;q=0.9,*/*;q=0.1").build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isRedirect) {
                        val next = resp.header("Location")?.let { url.resolve(it) }
                            ?: return@withContext "The page redirected without a target. Nothing was read."
                        url = checkUrl(next.toString()) ?: return@withContext "The page redirected to ${next.redact()}, which is not allowed (https and public addresses only). Nothing was read."
                        return@repeat
                    }
                    if (!resp.isSuccessful) return@withContext "The site answered HTTP ${resp.code}. Nothing was read."
                    val type = resp.body.contentType()
                    val kind = "${type?.type}/${type?.subtype}".lowercase()
                    if (type != null && type.type != "text" && kind != "application/xhtml+xml" && kind != "application/json") {
                        return@withContext "That link is $kind, not a web page. Nothing was read."
                    }
                    val bytes = resp.body.source().let { src ->
                        src.request(MAX_BYTES + 1)
                        val n = minOf(src.buffer.size, MAX_BYTES)
                        src.buffer.readByteArray(n)
                    }
                    val charset = type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                    val body = String(bytes, charset)
                    val (title, text) = if (kind == "text/html" || kind == "application/xhtml+xml" || type == null) HtmlText.extract(body) else null to body.trim()
                    return@withContext buildString {
                        title?.takeIf { it.isNotBlank() }?.let { append("Title: ").append(it).append('\n') }
                        append("Link: ").append(url.redact()).append("\n\n")
                        append(text.take(maxChars))
                        if (text.length > maxChars) append(" [page cut at ${maxChars} characters]")
                    }
                }
            }
            "The page redirected more than $MAX_REDIRECTS times. Nothing was read."
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            "Could not read the page: ${e.message ?: e.javaClass.simpleName}."
        }
    }

    /**
     * One search on the user's SearXNG at [endpoint] (its base address). [headers] are the user's own
     * (for example a Cloudflare Access service token); they are never shown to the model.
     */
    suspend fun search(endpoint: String, query: String, headers: Map<String, String> = emptyMap(), maxResults: Int = 5): String = withContext(Dispatchers.IO) {
        val q = query.trim().take(MAX_QUERY_CHARS)
        if (q.isEmpty()) return@withContext "Give some words to search for."
        val base = endpoint.trim().toHttpUrlOrNull()
            ?: return@withContext "Web search is not set up: add your SearXNG address in Settings > Tools."
        if (requireHttps && !base.isHttps) return@withContext "The SearXNG address must start with https://."
        val url = base.newBuilder().addPathSegment("search").addQueryParameter("q", q).addQueryParameter("format", "json").build()
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        try {
            // The user's own server may sit on their home network, so it is not held to the public-address
            // rule that protects fetch_url; it is still https and still never chosen by the model.
            searchClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext "The search server answered HTTP ${resp.code}."
                val bytes = resp.body.source().let { src -> src.request(MAX_BYTES + 1); src.buffer.readByteArray(minOf(src.buffer.size, MAX_BYTES)) }
                val results = (runCatching { JSON.parseToJsonElement(String(bytes, Charsets.UTF_8)) }.getOrNull() as? JsonObject)?.get("results") as? JsonArray
                    ?: return@withContext "The search server did not send results (is format=json enabled in its settings.yml?)."
                val lines = results.mapNotNull { it as? JsonObject }.take(maxResults).mapIndexedNotNull { i, r ->
                    val title = r["title"]?.jsonPrimitive?.contentOrNull?.let(HtmlText::oneLine) ?: return@mapIndexedNotNull null
                    val link = r["url"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                    val snippet = r["content"]?.jsonPrimitive?.contentOrNull?.let(HtmlText::oneLine)?.take(MAX_SNIPPET_CHARS).orEmpty()
                    "${i + 1}. $title\n   $link" + if (snippet.isNotEmpty()) "\n   $snippet" else ""
                }
                if (lines.isEmpty()) "No results for \"$q\"." else "Results for \"$q\":\n" + lines.joinToString("\n")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Search failed: ${e.message ?: e.javaClass.simpleName}."
        }
    }

    private val searchClient: OkHttpClient = base.newBuilder().callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()

    /** [raw] as a fetchable URL, or null: absolute, https (unless tests allow http), no user:password part. */
    fun checkUrl(raw: String): HttpUrl? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        if (requireHttps && !url.isHttps) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.host.isBlank()) return null
        return url
    }

    private fun refusal(raw: String): String =
        "Only https links to public sites can be fetched. \"${raw.take(120)}\" was not read."

    companion object {
        const val MAX_BYTES = 2L * 1024 * 1024
        const val TIMEOUT_MS = 10_000L
        const val MAX_REDIRECTS = 5
        /** Page text handed back; the turn's tool budget may cut it further. */
        const val MAX_TEXT_CHARS = 6_000
        const val MAX_QUERY_CHARS = 300
        const val MAX_SNIPPET_CHARS = 240
        const val USER_AGENT = "LatticeEdge/1.0 (on-device assistant; one page at a time)"
        private val JSON = Json { ignoreUnknownKeys = true }

        /** A link for display without its query string, which can carry tokens. */
        private fun HttpUrl.redact(): String = newBuilder().query(null).fragment(null).build().toString()

        /**
         * True for an address on the public internet. False for loopback, private, link-local, carrier NAT
         * (100.64/10), unique-local IPv6 (fc00::/7), multicast, unspecified and IPv4-mapped forms of those.
         */
        fun isPublicAddress(a: InetAddress): Boolean {
            if (a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
            val b = a.address
            if (a is Inet4Address) {
                val o0 = b[0].toInt() and 0xff
                val o1 = b[1].toInt() and 0xff
                if (o0 == 0 || o0 == 10 || o0 == 127) return false
                if (o0 == 100 && o1 in 64..127) return false
                if (o0 == 169 && o1 == 254) return false
                if (o0 == 172 && o1 in 16..31) return false
                if (o0 == 192 && o1 == 168) return false
                if (o0 == 192 && o1 == 0 && (b[2].toInt() and 0xff) == 0) return false
                if (o0 >= 224) return false
                return true
            }
            if (a is Inet6Address) {
                val first = b[0].toInt() and 0xff
                if (first and 0xfe == 0xfc) return false
                // ::ffff:a.b.c.d is checked as the IPv4 address it carries.
                val mapped = (0 until 10).all { b[it].toInt() == 0 } && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff
                if (mapped) return isPublicAddress(InetAddress.getByAddress(b.copyOfRange(12, 16)))
                return true
            }
            return false
        }
    }
}

/** Page text from HTML: no scripts, styles or markup, entities decoded, whitespace collapsed. */
object HtmlText {
    private val DROP = Regex("(?is)<(script|style|noscript|template|svg|head)\\b.*?</\\1\\s*>")
    private val COMMENT = Regex("(?s)<!--.*?-->")
    private val BLOCK = Regex("(?i)</?(p|div|br|li|ul|ol|h[1-6]|tr|table|section|article|header|footer|blockquote|pre)\\b[^>]*>")
    private val TAG = Regex("(?s)<[^>]+>")
    private val TITLE = Regex("(?is)<title[^>]*>(.*?)</title>")
    private val SPACES = Regex("[ \\t\\u00a0]+")
    private val BLANK_LINES = Regex("\\n\\s*\\n+")
    private val NUMERIC = Regex("&#(x?)([0-9a-fA-F]+);")
    private val NAMED = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&nbsp;" to " ", "&mdash;" to "\u2014", "&ndash;" to "\u2013", "&hellip;" to "\u2026", "&rsquo;" to "\u2019", "&lsquo;" to "\u2018", "&rdquo;" to "\u201d", "&ldquo;" to "\u201c")

    fun extract(html: String): Pair<String?, String> {
        val title = TITLE.find(html)?.groupValues?.get(1)?.let(::oneLine)
        var t = COMMENT.replace(html, " ")
        t = DROP.replace(t, " ")
        t = BLOCK.replace(t, "\n")
        t = TAG.replace(t, " ")
        t = decode(t)
        t = t.lines().joinToString("\n") { SPACES.replace(it, " ").trim() }
        t = BLANK_LINES.replace(t, "\n\n").trim()
        return title to t
    }

    fun oneLine(s: String): String = SPACES.replace(decode(TAG.replace(s, " ")).replace('\n', ' '), " ").trim()

    fun decode(s: String): String {
        var t = NUMERIC.replace(s) { m ->
            val cp = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
            if (cp != null && Character.isValidCodePoint(cp) && cp != 0) String(Character.toChars(cp)) else " "
        }
        for ((k, v) in NAMED) t = t.replace(k, v)
        return t
    }
}
