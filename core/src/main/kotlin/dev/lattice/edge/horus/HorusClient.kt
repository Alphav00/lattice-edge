package dev.lattice.edge.horus

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Result of an upload, with the Worker's own status word when it sent one. */
data class UploadResult(val httpCode: Int, val status: String) {
    val accepted: Boolean get() = httpCode == 202 || (httpCode == 200 && status == "duplicate")
}

/**
 * Blocking HTTP client for the Horus origin. Call it off the main thread. It talks to [origin] and
 * to one DNS-over-HTTPS endpoint for the signed _horus TXT record; redirects are not followed, so a
 * moved or hijacked path fails instead of being chased. It sends no Cloudflare Access headers and
 * no secret: uploads are authorised by signature alone.
 */
class HorusClient(
    val origin: String = HorusTrust.ORIGIN,
    private val http: OkHttpClient = defaultClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val txt: TxtLookup = DohTxtLookup(http),
    private val txtName: String = HorusTrust.TXT_NAME,
) {
    private class Fetched(val code: Int, val bytes: ByteArray)

    private fun get(path: String, maxBytes: Long = 4L * 1024 * 1024): Fetched {
        val req = Request.Builder().url(origin + path).get().build()
        http.newCall(req).execute().use { r ->
            val len = r.body.contentLength()
            require(len <= maxBytes) { "response too large" }
            val bytes = r.body.source().let { src ->
                src.request(maxBytes + 1)
                require(src.buffer.size <= maxBytes) { "response too large" }
                src.readByteArray()
            }
            return Fetched(r.code, bytes)
        }
    }

    /**
     * Fetches alias + epoch + signature, grades them against the golden keys, then checks the
     * signed _horus TXT record against the chart. A FRESH chart with no matching DNS record is
     * UNVERIFIED, so the skill gate fails closed.
     */
    fun readBeacon(verifier: Ed25519Verifier, pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS): BeaconReading {
        val t0 = clock()
        val alias = runCatching { get("/.well-known/horus.json", 64 * 1024) }.getOrElse {
            return BeaconReading(BeaconState.UNREACHABLE, detail = "origin unreachable: ${it.javaClass.simpleName}")
        }
        val latency = clock() - t0
        if (alias.code != 200) {
            return BeaconReading(BeaconState.UNREACHABLE, latencyMs = latency, detail = "alias HTTP ${alias.code}")
        }
        val seq = HorusTelemetry.parse(alias.bytes)?.seq
            ?: return BeaconReading(BeaconState.UNREACHABLE, latencyMs = latency, detail = "alias is not a chart")
        val epoch = runCatching { get("/.well-known/horus/$seq.json", 64 * 1024) }.getOrNull()?.takeIf { it.code == 200 }
        val sig = runCatching { get("/.well-known/horus/$seq.json.sig", 1024) }.getOrNull()?.takeIf { it.code == 200 }
        val nowS = clock() / 1000
        val reading = HorusTelemetry.grade(
            aliasBytes = alias.bytes,
            epochBytes = epoch?.bytes,
            sigText = sig?.bytes?.decodeToString()?.trim(),
            nowS = nowS,
            verifier = verifier,
            latencyMs = latency,
            pubkeys = pubkeys,
        )
        // Only FRESH permits an install; the other states already refuse for a stronger reason.
        if (reading.state != BeaconState.FRESH) return reading
        val text = runCatching { txt.lookup(txtName).single() }.getOrElse {
            return reading.copy(
                state = BeaconState.UNVERIFIED,
                detail = "DNS beacon unavailable: ${it.javaClass.simpleName}",
            )
        }
        val bad = HorusDnsBeacon.verify(text, alias.bytes, nowS, verifier, pubkeys)
        return if (bad == null) {
            reading.copy(detail = "signed by golden; DNS beacon matches")
        } else {
            reading.copy(state = BeaconState.UNVERIFIED, detail = "DNS beacon: $bad")
        }
    }

    /** POSTs a signed sighting. The Worker rejects it unless agent:<name> holds the device public key. */
    fun upload(req: SignedRequest): UploadResult {
        val call = Request.Builder()
            .url(origin + req.path)
            .post(req.body.toRequestBody(JSON))
            .apply { req.headers.forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(call).execute().use { r ->
            val text = r.body.string().take(512)
            val status = STATUS.find(text)?.groupValues?.get(2) ?: ""
            return UploadResult(r.code, status)
        }
    }

    /**
     * Fetches /skills.json and its detached /skills.json.sig, then verifies the signature over the
     * exact index bytes before parsing them. Throws [SkillIndexRejected] when the signature is
     * missing, malformed or not signed by a pinned key.
     */
    fun skillIndex(
        verifier: Ed25519Verifier,
        pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS,
    ): List<SkillEntry> {
        val f = get("/skills.json", 256 * 1024)
        require(f.code == 200) { "skills.json HTTP ${f.code}" }
        val sig = get("/skills.json.sig", 1024)
        if (sig.code != 200) throw SkillIndexRejected("skills index signature is missing (HTTP ${sig.code})")
        if (!SkillIndexSignature.verify(f.bytes, sig.bytes.decodeToString(), verifier, pubkeys)) {
            throw SkillIndexRejected("skills index signature does not verify under the pinned keys")
        }
        return SkillUpdates.parseIndex(f.bytes, origin)
    }

    /** Fetches a manifest by its exact manifest path. A bundle-shaped URL is refused before any request. */
    fun fetchManifest(url: String, maxBytes: Long = 256L * 1024): ByteArray =
        fetchVerified(url, maxBytes) { SkillUpdates.manifestShaFromUrl(it, origin) }

    /** Fetches a bundle by its exact artifact path, up to the manifest's total byte cap. */
    fun fetchArtifact(url: String, maxBytes: Long = SkillManifest.MAX_TOTAL_BYTES): ByteArray =
        fetchVerified(url, maxBytes) { SkillUpdates.artifactShaFromUrl(it, origin) }

    private fun fetchVerified(url: String, maxBytes: Long, shaFrom: (String) -> String?): ByteArray {
        require(url.startsWith("$origin/")) { "refusing a URL off the Horus origin" }
        val expected = shaFrom(url) ?: throw IllegalArgumentException("wrong Horus URL shape for this role")
        val f = get(url.removePrefix(origin), maxBytes)
        require(f.code == 200) { "HTTP ${f.code}" }
        require(expected == HorusTrust.sha256Hex(f.bytes)) { "bytes do not match the sha256 in the URL" }
        return f.bytes
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val STATUS = Regex("\"(status|error)\"\\s*:\\s*\"([a-z_]+)\"")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
