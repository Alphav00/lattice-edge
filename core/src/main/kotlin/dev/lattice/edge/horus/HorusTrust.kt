package dev.lattice.edge.horus

import dev.lattice.edge.hash.Hashing
import java.util.Base64

/**
 * Trust anchors for the Horus beacon (horus.pathofphi.com).
 *
 * The golden keys K1/K2 live on bld-golden and never leave it. This app only holds their PUBLIC
 * halves and uses them to check that a chart was signed by golden. The values below are copied
 * from Chi's boot contract; they are marked not_verified until someone compares them byte for byte
 * with /opt/bld-golden/horus/K1.pub and K2.pub on the host.
 */
object HorusTrust {
    const val ORIGIN = "https://horus.pathofphi.com"

    /** The signed DNS beacon for [ORIGIN]. It sits at the zone apex, not under the host. */
    const val TXT_NAME = "_horus.pathofphi.com"

    /** base64url, no padding, 32 raw bytes each. verification_state: not_verified. */
    val GOLDEN_PUBKEYS: List<String> = listOf(
        "Tn7w4tMXqhckbiOp3zi24sXqwgK9lWunXQJcnJLNeAc", // K1
        "Eu5UsiCbc6CWQ1u9qburyiv4fRMsravcrBqazfy1J08", // K2
    )

    fun b64u(raw: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

    fun b64uDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text.trim().trimEnd('='))

    fun sha256(bytes: ByteArray): ByteArray = Hashing.sha256(bytes)

    fun sha256Hex(bytes: ByteArray): String = Hashing.sha256Hex(bytes)

    /** First 12 hex chars of SHA-256, the parity tag the Lattice STAMP format uses. */
    fun sha256x12(bytes: ByteArray): String = Hashing.sha256x12(bytes)
}

/**
 * Checks one Ed25519 signature. Core stays free of any crypto provider: the app passes a Tink-based
 * verifier (works on every Android level) and the JVM tests pass the JDK's built-in Ed25519.
 */
fun interface Ed25519Verifier {
    fun verify(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean
}

/** Signs with the device's own Horus agent key. The private key never leaves the implementation. */
interface Ed25519Signer {
    /** base64url, unpadded, 32 bytes. Safe to show and to register on the Horus side. */
    val publicKeyB64u: String
    fun sign(message: ByteArray): ByteArray
}

/** True when [signature] verifies under any pinned golden key. */
fun Ed25519Verifier.verifyGolden(
    signature: ByteArray,
    message: ByteArray,
    pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS,
): Boolean = pubkeys.any { key ->
    runCatching { verify(HorusTrust.b64uDecode(key), signature, message) }.getOrDefault(false)
}
