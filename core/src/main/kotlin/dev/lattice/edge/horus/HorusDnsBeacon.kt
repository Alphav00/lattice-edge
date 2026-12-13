package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** One TXT lookup. Tests replace this; the default asks a DNS-over-HTTPS endpoint. */
fun interface TxtLookup {
    /** Returns the TXT records for [name]. Throws when the lookup fails. */
    fun lookup(name: String): List<String>
}

/**
 * The signed DNS beacon at `_horus.pathofphi.com`. The record is one TXT string with the fields
 * `v`, `seq`, `exp`, `light`, `period`, `range`, `use`, `map` and `h`. It ends with `; sig=` and a
 * base64url Ed25519 signature over the exact body before it. `h` is the first 16 bytes of the
 * SHA-256 of the exact chart bytes, base64url without padding. The signature is checked over the
 * bytes before `; sig=`, so the resolver cannot forge a beacon. It can only deny service.
 */
object HorusDnsBeacon {
    const val VERSION = "h3"

    /**
     * Returns null when [text] is one signed beacon for [chartBytes], else a short reason.
     * The caller checks this only for a FRESH chart, the only state that permits an install.
     */
    fun verify(
        text: String,
        chartBytes: ByteArray,
        nowS: Long,
        verifier: Ed25519Verifier,
        pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS,
    ): String? {
        val cut = text.lastIndexOf("; sig=")
        if (cut <= 0) return "missing signer part"
        val body = text.substring(0, cut)
        val sigText = text.substring(cut + 6).trim()
        val fields = parseFields(body) ?: return "not a v=h3 beacon"
        if (fields["v"] != VERSION) return "version ${fields["v"] ?: "missing"} is not $VERSION"

        val sig = runCatching { HorusTrust.b64uDecode(sigText) }.getOrNull()
        if (sig == null || sig.size != 64) return "signature is not 64 bytes"
        if (!verifier.verifyGolden(sig, body.toByteArray(), pubkeys)) {
            return "signature does not verify under golden K1/K2"
        }

        val seq = fields["seq"]?.toIntOrNull() ?: return "seq is missing or not a number"
        val exp = fields["exp"]?.toLongOrNull() ?: return "exp is missing or not a number"
        if (nowS >= exp) return "expired ${nowS - exp}s ago"
        val h = fields["h"] ?: return "h is missing"
        val want = HorusTrust.b64u(HorusTrust.sha256(chartBytes).copyOf(16))
        if (h != want) return "h does not match the chart bytes"

        val chart = HorusTelemetry.parse(chartBytes) ?: return "chart does not parse"
        if (seq != chart.seq) return "seq $seq != chart ${chart.seq}"
        if (exp != chart.exp) return "exp $exp != chart ${chart.exp}"
        if (fields["light"] != chart.light) return "light ${fields["light"]} != chart ${chart.light}"
        if (fields["range"] != chart.range) return "range ${fields["range"]} != chart ${chart.range}"
        return null
    }

    private fun parseFields(body: String): Map<String, String>? {
        if (!body.startsWith("v=")) return null
        return body.split("; ").mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i) to part.substring(i + 1)
        }.toMap()
    }
}

/**
 * DNS over HTTPS (Cloudflare). The record is signed, so this endpoint can only deny service; it
 * cannot forge a beacon. It is used only for the one small `_horus` TXT record.
 */
class DohTxtLookup(
    private val http: OkHttpClient,
    private val endpoint: String = "https://cloudflare-dns.com/dns-query",
) : TxtLookup {
    private val json = Json { ignoreUnknownKeys = true }

    override fun lookup(name: String): List<String> {
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("type", "TXT")
            .build()
        val req = Request.Builder().url(url).header("accept", "application/dns-json").get().build()
        http.newCall(req).execute().use { r ->
            require(r.code == 200) { "DoH HTTP ${r.code}" }
            val root = json.parseToJsonElement(r.body.string()).jsonObject
            val status = root["Status"]?.jsonPrimitive?.int ?: -1
            require(status == 0) { "DNS status $status" }
            val answers = root["Answer"]?.jsonArray ?: throw IllegalStateException("no TXT answer")
            val records = answers.mapNotNull { a ->
                val o = a.jsonObject
                if (o["type"]?.jsonPrimitive?.int != 16) null
                else decodeTxt(o["data"]?.jsonPrimitive?.content ?: "")
            }
            require(records.size == 1) { "expected one TXT record, got ${records.size}" }
            return records
        }
    }

    /** Joins the character-strings of one TXT value and unescapes `\"` and `\\`. */
    private fun decodeTxt(data: String): String {
        if (!data.contains('"')) return data
        val out = StringBuilder()
        var i = 0
        while (i < data.length) {
            if (data[i] != '"') { i++; continue }
            i++
            while (i < data.length && data[i] != '"') {
                if (data[i] == '\\' && i + 1 < data.length) i++
                out.append(data[i])
                i++
            }
            i++
        }
        return out.toString()
    }
}
