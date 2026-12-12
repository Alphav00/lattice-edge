package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

enum class ApprovalState {
    PENDING,
    APPROVED,
    DENIED,
    EXPIRED;

    companion object {
        fun fromWire(raw: String?): ApprovalState? = when (raw?.trim()?.uppercase()) {
            "PENDING" -> PENDING
            "APPROVED" -> APPROVED
            "DENIED" -> DENIED
            "EXPIRED" -> EXPIRED
            else -> null
        }
    }
}

data class ApprovalRequest(
    val id: String,
    val repo: String,
    val prNumber: Int,
    val sha256x12: String,
    val requesterSeat: String,
    val summary: String,
    val ttlSec: Int,
    val state: ApprovalState,
    val createdAt: Long,
    val expiresAt: Long,
)

data class ApprovalDecisionResult(
    val httpCode: Int,
    val state: ApprovalState? = null,
    val receiptId: String? = null,
    val error: String? = null,
) {
    val accepted: Boolean get() = httpCode in 200..299 && (state == ApprovalState.APPROVED || state == ApprovalState.DENIED)
}

/**
 * Blocking HTTP client for the Horus Approval Handshake endpoints (`/v1/approvals/pending`
 * and `/v1/approvals/<id>/decide`). All requests are signed with the device's Ed25519 key
 * using [HorusSigning.canonical] (`ts|METHOD|path|sha256hex(body)`). Call off the main thread.
 */
class HorusApprovalClient(
    private val origin: String = HorusTrust.ORIGIN,
    private val http: OkHttpClient = HorusClient.defaultClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun fetchPending(
        agent: String,
        signer: Ed25519Signer,
        nowS: Long = clock() / 1000,
    ): List<ApprovalRequest> {
        require(HorusSigning.AGENT.matches(agent)) { "agent must match [A-Za-z0-9_-]{1,32}" }
        val path = PENDING_PATH
        val sig = signer.sign(HorusSigning.canonical(nowS, "GET", path, ByteArray(0)))
        check(sig.size == 64) { "Ed25519 signature must be 64 bytes" }
        val req = Request.Builder()
            .url(origin + path)
            .get()
            .header("x-horus-agent", agent)
            .header("x-horus-ts", nowS.toString())
            .header("x-horus-sig", HorusTrust.b64u(sig))
            .build()
        http.newCall(req).execute().use { r ->
            val raw = readBounded(r, MAX_PENDING_BYTES)
            check(r.code == 200) { "pending HTTP ${r.code}" }
            val root = json.parseToJsonElement(raw).jsonObject
            val arr = root["pending"]?.jsonArray ?: return emptyList()
            return arr.mapNotNull { parseRequest(it.jsonObject) }
        }
    }

    fun submitDecision(
        id: String,
        decision: ApprovalState,
        agent: String,
        signer: Ed25519Signer,
        note: String? = null,
        nowS: Long = clock() / 1000,
    ): ApprovalDecisionResult {
        require(HSK_ID.matches(id)) { "id must match hsk_<12..24 hex>" }
        require(decision == ApprovalState.APPROVED || decision == ApprovalState.DENIED) {
            "decision must be APPROVED or DENIED"
        }
        require(HorusSigning.AGENT.matches(agent)) { "agent must match [A-Za-z0-9_-]{1,32}" }

        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }?.take(512)
        val bodyBytes = buildJsonObject {
            put("decision", decision.name)
            cleanNote?.let { put("note", it) }
        }.toString().encodeToByteArray()

        val path = "/v1/approvals/$id/decide"
        val sig = signer.sign(HorusSigning.canonical(nowS, "POST", path, bodyBytes))
        check(sig.size == 64) { "Ed25519 signature must be 64 bytes" }

        val req = Request.Builder()
            .url(origin + path)
            .post(bodyBytes.toRequestBody(JSON_MEDIA))
            .header("x-horus-agent", agent)
            .header("x-horus-ts", nowS.toString())
            .header("x-horus-sig", HorusTrust.b64u(sig))
            .build()

        http.newCall(req).execute().use { r ->
            val raw = readBounded(r, MAX_DECIDE_BYTES)
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            val state = ApprovalState.fromWire(obj?.get("state")?.jsonPrimitive?.content)
            val receipt = r.header("x-horus-audit-receipt")
                ?: obj?.get("decision")?.jsonObject?.get("receipt_id")?.jsonPrimitive?.content
            val error = obj?.get("error")?.jsonPrimitive?.content
            return ApprovalDecisionResult(
                httpCode = r.code,
                state = state,
                receiptId = receipt,
                error = error,
            )
        }
    }

    private fun readBounded(r: Response, maxBytes: Long): String {
        val len = r.body.contentLength()
        require(len <= maxBytes) { "response too large" }
        val bytes = r.body.source().let { src ->
            src.request(maxBytes + 1)
            require(src.buffer.size <= maxBytes) { "response too large" }
            src.readByteArray()
        }
        return bytes.decodeToString()
    }

    private fun parseRequest(obj: JsonObject): ApprovalRequest? {
        val id = obj["id"]?.jsonPrimitive?.content ?: return null
        val repo = obj["repo"]?.jsonPrimitive?.content ?: return null
        val prNumber = obj["pr_number"]?.jsonPrimitive?.intOrNull ?: return null
        val sha = obj["sha256_12"]?.jsonPrimitive?.content ?: return null
        val seat = obj["requester_seat"]?.jsonPrimitive?.content ?: return null
        val summary = obj["summary"]?.jsonPrimitive?.content ?: return null
        val ttlSec = obj["ttl_sec"]?.jsonPrimitive?.intOrNull ?: return null
        val state = ApprovalState.fromWire(obj["state"]?.jsonPrimitive?.content) ?: return null
        val createdAt = obj["created_at"]?.jsonPrimitive?.longOrNull ?: return null
        val expiresAt = obj["expires_at"]?.jsonPrimitive?.longOrNull ?: return null
        if (!HSK_ID.matches(id)) return null
        return ApprovalRequest(
            id = id,
            repo = repo,
            prNumber = prNumber,
            sha256x12 = sha,
            requesterSeat = seat,
            summary = summary,
            ttlSec = ttlSec,
            state = state,
            createdAt = createdAt,
            expiresAt = expiresAt,
        )
    }

    companion object {
        const val PENDING_PATH = "/v1/approvals/pending"
        private const val MAX_PENDING_BYTES = 256L * 1024
        private const val MAX_DECIDE_BYTES = 64L * 1024
        private val HSK_ID = Regex("^hsk_[0-9a-f]{12,24}$")
        private val JSON_MEDIA = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
