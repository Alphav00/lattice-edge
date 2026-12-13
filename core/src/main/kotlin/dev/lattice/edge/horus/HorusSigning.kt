package dev.lattice.edge.horus

import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.ZeroPlaceholderGate
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One sighting for POST /api/horus/sighting. Field rules mirror the deployed Worker
 * (horus live/worker.bundle.js, sighting()), so a request this class accepts is one the Worker accepts.
 */
data class Sighting(
    val ok: Boolean,
    val seq: Int,
    val latencyMs: Long,
    val node: String,
    val horusSeq: Int? = null,
) {
    fun problems(): List<String> = buildList {
        if (seq !in 0..999_999) add("seq must be 0..999999")
        if (latencyMs !in 0..60_000) add("latency_ms must be 0..60000")
        if (!NODE.matches(node)) add("node must match [A-Za-z0-9_-]{1,16}")
        if (horusSeq != null && horusSeq !in 0..999_999) add("horus_seq must be 0..999999")
    }

    /** Compact JSON. These exact bytes are hashed into the signature. */
    fun body(): ByteArray = buildJsonObject {
        put("ok", ok)
        put("seq", seq)
        put("latency_ms", latencyMs)
        put("node", node)
        horusSeq?.let { put("horus_seq", it) }
    }.toString().encodeToByteArray()

    companion object {
        val NODE = Regex("^[A-Za-z0-9_-]{1,16}$")
    }
}

/** A sighting ready to send: body bytes plus the three x-horus-* headers. */
data class SignedRequest(
    val path: String,
    val body: ByteArray,
    val agent: String,
    val ts: Long,
    val sig: String,
) {
    val headers: Map<String, String>
        get() = mapOf("x-horus-agent" to agent, "x-horus-ts" to ts.toString(), "x-horus-sig" to sig)
}

/**
 * A signed note: free text the user writes in the cockpit, signed with the device's Horus agent key,
 * so anyone holding the registered public key can check who wrote it and that it was not changed.
 */
data class SignedNote(
    val agent: String,
    val ts: Long,
    val text: String,
    val sha256x12: String,
    val sig: String,
) {
    /** Plain text block, safe to paste into a handoff. Holds no secret: only the public signature. */
    fun render(): String = buildString {
        appendLine("HORUS-SIGNED-NOTE v1")
        appendLine("agent: $agent")
        appendLine("ts: $ts")
        appendLine("sha256_12: $sha256x12")
        appendLine("byte_count: ${text.encodeToByteArray().size}")
        appendLine("sig: $sig")
        appendLine("---")
        append(text)
    }
}

object HorusSigning {
    const val SIGHTING_PATH = "/api/horus/sighting"
    val AGENT = Regex("^[A-Za-z0-9_-]{1,32}$")
    private const val NOTE_MAX_BYTES = 8_192

    /** The exact message the Worker verifies: "ts|POST|path|sha256hex(body)". */
    fun canonical(ts: Long, method: String, path: String, body: ByteArray): ByteArray =
        "$ts|$method|$path|${HorusTrust.sha256Hex(body)}".encodeToByteArray()

    fun signSighting(s: Sighting, agent: String, signer: Ed25519Signer, nowS: Long): SignedRequest {
        require(AGENT.matches(agent)) { "agent must match [A-Za-z0-9_-]{1,32}" }
        ZeroPlaceholderGate.scanText(agent, "horus.agent")?.let { f ->
            throw IllegalArgumentException("${f.gateId}/${f.code}: ${f.message}")
        }
        ZeroPlaceholderGate.scanText(s.node, "horus.node")?.let { f ->
            throw IllegalArgumentException("${f.gateId}/${f.code}: ${f.message}")
        }
        val problems = s.problems()
        require(problems.isEmpty()) { problems.joinToString("; ") }
        val body = s.body()
        val sig = signer.sign(canonical(nowS, "POST", SIGHTING_PATH, body))
        check(sig.size == 64) { "Ed25519 signature must be 64 bytes" }
        return SignedRequest(SIGHTING_PATH, body, agent, nowS, HorusTrust.b64u(sig))
    }

    fun signNote(text: String, agent: String, signer: Ed25519Signer, nowS: Long): SignedNote {
        require(AGENT.matches(agent)) { "agent must match [A-Za-z0-9_-]{1,32}" }
        ZeroPlaceholderGate.scanText(agent, "horus.agent")?.let { f ->
            throw IllegalArgumentException("${f.gateId}/${f.code}: ${f.message}")
        }
        when (val gate = ZeroPlaceholderGate.validatePreDispatch(text, "horus.note")) {
            is GateResult.HardStop -> throw IllegalArgumentException("${gate.failure.gateId}/${gate.failure.code}: ${gate.failure.message}")
            is GateResult.Pass -> Unit
        }
        val bytes = text.encodeToByteArray()
        require(bytes.isNotEmpty() && bytes.size <= NOTE_MAX_BYTES) { "note must be 1..$NOTE_MAX_BYTES bytes" }
        val sig = signer.sign(noteMessage(agent, nowS, bytes))
        return SignedNote(agent, nowS, text, HorusTrust.sha256x12(bytes), HorusTrust.b64u(sig))
    }

    fun verifyNote(note: SignedNote, publicKey: ByteArray, verifier: Ed25519Verifier): Boolean = runCatching {
        verifier.verify(publicKey, HorusTrust.b64uDecode(note.sig), noteMessage(note.agent, note.ts, note.text.encodeToByteArray()))
    }.getOrDefault(false)

    private fun noteMessage(agent: String, ts: Long, bytes: ByteArray): ByteArray =
        "horus-note-v1|$agent|$ts|${HorusTrust.sha256Hex(bytes)}".encodeToByteArray()
}
