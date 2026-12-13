package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** What the cockpit shows for the Horus beacon. Ordered from worst to best. */
enum class BeaconState {
    /** The origin did not answer or sent something that is not a chart. */
    UNREACHABLE,
    /** Bytes served for the epoch differ from the alias, or the signature fails under K1/K2. */
    UNVERIFIED,
    /** Signed by golden, but now >= exp (Chi's rule 2026-12-09). */
    STALE,
    /** Signed by golden and inside its expiry, but the light is FR (origin reported down). */
    DANGER,
    FRESH,
}

data class BeaconReading(
    val state: BeaconState,
    val seq: Int? = null,
    val exp: Long? = null,
    val light: String? = null,
    val range: String? = null,
    val use: String? = null,
    val periodS: Int? = null,
    /** Seconds until exp; negative once stale. */
    val secondsLeft: Long? = null,
    /** sha256_12 of the chart bytes, for STAMP parity. */
    val chartSha12: String? = null,
    val latencyMs: Long? = null,
    val detail: String = "",
) {
    /** The sighting this reading supports: ok means the beacon was signed by golden and fresh. */
    fun toSighting(node: String): Sighting? = seq?.let {
        Sighting(ok = state == BeaconState.FRESH, seq = it, latencyMs = latencyMs ?: 0, node = node, horusSeq = it)
    }
}

object HorusTelemetry {
    const val DANGER_LIGHT = "FR"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Grades one epoch. [aliasBytes] is /.well-known/horus.json, [epochBytes] and [sigText] are
     * /.well-known/horus/{seq}.json and its .sig. The alias may lag one epoch, so the caller
     * fetches the epoch named in the alias.
     */
    fun grade(
        aliasBytes: ByteArray,
        epochBytes: ByteArray?,
        sigText: String?,
        nowS: Long,
        verifier: Ed25519Verifier,
        latencyMs: Long? = null,
        pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS,
    ): BeaconReading {
        val chart = parse(aliasBytes)
            ?: return BeaconReading(BeaconState.UNREACHABLE, latencyMs = latencyMs, detail = "alias is not a chart")
        val base = BeaconReading(
            state = BeaconState.UNVERIFIED,
            seq = chart.seq, exp = chart.exp, light = chart.light, range = chart.range, use = chart.use,
            periodS = chart.periodS,
            secondsLeft = chart.exp - nowS,
            chartSha12 = HorusTrust.sha256x12(aliasBytes),
            latencyMs = latencyMs,
        )
        if (epochBytes == null || sigText == null) return base.copy(detail = "epoch ${chart.seq} or its signature missing")
        if (!epochBytes.contentEquals(aliasBytes)) return base.copy(detail = "epoch bytes differ from alias")
        val sig = runCatching { HorusTrust.b64uDecode(sigText) }.getOrNull()
        if (sig == null || sig.size != 64 || !verifier.verifyGolden(sig, epochBytes, pubkeys)) {
            return base.copy(detail = "signature does not verify under golden K1/K2")
        }
        return when {
            nowS >= chart.exp -> base.copy(state = BeaconState.STALE, detail = "expired ${nowS - chart.exp}s ago")
            chart.light == DANGER_LIGHT -> base.copy(state = BeaconState.DANGER, detail = "beacon reports origin down")
            else -> base.copy(state = BeaconState.FRESH, detail = "signed by golden")
        }
    }

    internal data class Chart(
        val seq: Int,
        val exp: Long,
        val light: String,
        val periodS: Int,
        val range: String? = null,
        val use: String? = null,
    )

    internal fun parse(bytes: ByteArray): Chart? = runCatching {
        val root = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        val gate = root["gate"]!!.jsonObject
        val character = root["character"] as? JsonObject
        Chart(
            seq = gate["seq"]!!.jsonPrimitive.int,
            exp = gate["exp"]!!.jsonPrimitive.long,
            light = character?.get("light")?.jsonPrimitive?.content ?: "",
            range = character?.get("range")?.jsonPrimitive?.content,
            use = character?.get("use")?.jsonPrimitive?.content,
            periodS = character?.get("period_s")?.jsonPrimitive?.int ?: 0,
        )
    }.getOrNull()?.takeIf { it.seq in 1..999_999 }
}
