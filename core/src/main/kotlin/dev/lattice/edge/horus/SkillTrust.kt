package dev.lattice.edge.horus

/** Why an install was refused. Every value is distinct so the caller can show a specific reason. */
enum class SkillRefusal {
    BEACON_UNREACHABLE,
    BEACON_UNVERIFIED,
    GATE_EXPIRED,
    DANGER_LIGHT,
    RANGE_NOT_PERMITTED,
    INDEX_SIGNATURE,
    NOT_IN_SIGNED_INDEX,
}

/** The install path refused before it wrote anything. [detail] is safe to show to the user. */
class SkillInstallRefused(val reason: SkillRefusal, val detail: String) :
    IllegalStateException("install refused: $detail")

/** The detached signature for /skills.json is missing or does not verify under the pinned keys. */
class SkillIndexRejected(message: String) : IllegalStateException(message)

/**
 * Decides whether the beacon permits a local skill install. An install writes files on the phone,
 * so it is a side effect. The chart's `read` range explicitly allows no side-effect directives;
 * `node`, `mesh` and `18M` allow local state changes. A missing or other range is refused.
 */
object SkillInstallPolicy {
    val INSTALL_RANGES: Set<String> = setOf("node", "mesh", "18M")

    /** Returns the refusal, or null when the beacon permits an install. */
    fun refusal(beacon: BeaconReading): SkillInstallRefused? = when (beacon.state) {
        BeaconState.STALE -> SkillInstallRefused(
            SkillRefusal.GATE_EXPIRED,
            "beacon gate expired at ${beacon.exp ?: "unknown"}" +
                (beacon.secondsLeft?.let { " (${-it}s ago)" } ?: ""),
        )
        BeaconState.DANGER -> SkillInstallRefused(
            SkillRefusal.DANGER_LIGHT,
            "beacon light is ${beacon.light ?: HorusTelemetry.DANGER_LIGHT} (origin down)",
        )
        BeaconState.UNREACHABLE -> SkillInstallRefused(
            SkillRefusal.BEACON_UNREACHABLE,
            "beacon is unreachable: ${beacon.detail}",
        )
        BeaconState.UNVERIFIED -> SkillInstallRefused(
            SkillRefusal.BEACON_UNVERIFIED,
            "beacon is unverified: ${beacon.detail}",
        )
        BeaconState.FRESH -> {
            val range = beacon.range
            if (range != null && range in INSTALL_RANGES) {
                null
            } else {
                SkillInstallRefused(
                    SkillRefusal.RANGE_NOT_PERMITTED,
                    "beacon range '${range ?: "missing"}' does not permit install " +
                        "(needs ${INSTALL_RANGES.sorted().joinToString(", ")})",
                )
            }
        }
    }
}

/** Verifies the detached Ed25519 signature over the exact /skills.json bytes. */
object SkillIndexSignature {
    fun verify(
        indexBytes: ByteArray,
        signatureText: String?,
        verifier: Ed25519Verifier,
        pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS,
    ): Boolean {
        val sig = runCatching { HorusTrust.b64uDecode(signatureText ?: return false) }.getOrNull() ?: return false
        return sig.size == 64 && verifier.verifyGolden(sig, indexBytes, pubkeys)
    }
}
