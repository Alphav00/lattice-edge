package dev.lattice.edge.harness

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class SignedBenchmarkReceipt(
    val canonicalJson: String,
    val payloadSha256: String,
    val signatureBase64: String,
    val keyAlias: String,
    val hardwareBacked: Boolean,
    val publicKeySpkiBase64: String = "",
    val envelopeJson: String,
)

/**
 * Produces canonical `agent-dispatch-contracts.v2.2` benchmark receipts signed with an
 * Android Keystore hardware-backed EC key (`PURPOSE_SIGN`, `DIGEST_SHA256`).
 *
 * Always emits `verdict: "HOLD"` — self-certification to `PASS` is forbidden.
 */
class BenchmarkReceiptSigner(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) {
    fun buildAndSign(
        commitSha: String,
        parentTraceSha256: String,
        thermal: ThermalSummary,
        frames: FrameMetricsSnapshot,
        soak: SoakRunResult,
    ): SignedBenchmarkReceipt {
        // Zero Gradle edits: fallback honestly to UNSUPPLIED_SENTINEL when commit SHA is not injected.
        val validCommit = if (commitSha == AutonomousBenchmarkService.UNSUPPLIED_SENTINEL) {
            AutonomousBenchmarkService.UNSUPPLIED_SENTINEL
        } else {
            HarnessDigest.requireCommitSha40(commitSha)
        }
        val validTrace = if (parentTraceSha256 == AutonomousBenchmarkService.UNSUPPLIED_SENTINEL) {
            AutonomousBenchmarkService.UNSUPPLIED_SENTINEL
        } else {
            HarnessDigest.requireTraceSha64(parentTraceSha256)
        }
        val timestampUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val canonicalObject = buildJsonObject {
            put("agent_role", "S1_BUILDER")
            put(
                "bold_move",
                "Hardware-signed offline benchmark receipt locked at HOLD pending independent S4_AUDITOR review."
            )
            put("commit_sha", validCommit)
            put("dag_node", "L1-BENCHMARK-HARNESS")
            put(
                "issued_tools",
                JsonArray(listOf(JsonPrimitive("android.os.PowerManager"), JsonPrimitive("android.view.FrameMetrics"), JsonPrimitive("android.security.keystore")))
            )
            put(
                "key_entities",
                JsonArray(listOf(JsonPrimitive("Alphav00/lattice-edge"), JsonPrimitive("dev.lattice.edge.harness"), JsonPrimitive(soak.mode)))
            )
            put("loop_stage", "loop1_build")
            put("max_retries", 2)
            put("parent_trace_sha256", validTrace)
            put("schema_version", "agent-dispatch-contracts.v2.2")
            put("timestamp", timestampUtc)
            put("frames_summary", formatFramesSummary(frames))
            put("verdict", "HOLD")
            put(
                "winning_strategy",
                "Convert offline mobile constraints into deterministic hardware-signed telemetry receipts with zero network egress."
            )
        }

        val canonicalJson = canonicalObject.toString()
        val payloadBytes = canonicalJson.toByteArray(Charsets.UTF_8)
        val payloadSha256 = HarnessDigest.sha256Hex(payloadBytes)

        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(keyAlias)) {
            generateSigningKey(preferStrongBox = true)
        }
        val entry = keyStore.getEntry(keyAlias, null) as KeyStore.PrivateKeyEntry
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(entry.privateKey)
            update(payloadBytes)
        }.sign()
        val signatureBase64 = Base64.encodeToString(signature, Base64.NO_WRAP)
        val publicKeySpkiBase64 = Base64.encodeToString(entry.certificate.publicKey.encoded, Base64.NO_WRAP)
        val hardwareBacked = isHardwareBacked(entry)

        val envelopeJson = buildJsonObject {
            put("payload_sha256", payloadSha256)
            put("signature_alg", "SHA256withECDSA")
            put("signature_base64", signatureBase64)
            put("public_key_spki_base64", publicKeySpkiBase64)
            put("key_alias", keyAlias)
            put("hardware_backed", hardwareBacked)
            put("receipt", canonicalObject)
        }.toString()

        return SignedBenchmarkReceipt(
            canonicalJson = canonicalJson,
            payloadSha256 = payloadSha256,
            signatureBase64 = signatureBase64,
            keyAlias = keyAlias,
            hardwareBacked = hardwareBacked,
            publicKeySpkiBase64 = publicKeySpkiBase64,
            envelopeJson = envelopeJson,
        )
    }

    private fun generateSigningKey(preferStrongBox: Boolean) {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)

        if (preferStrongBox) {
            runCatching {
                builder.setIsStrongBoxBacked(true)
                generator.initialize(builder.build())
                generator.generateKeyPair()
                return
            }
        }
        val fallbackSpec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.initialize(fallbackSpec)
        generator.generateKeyPair()
    }

    private fun isHardwareBacked(entry: KeyStore.PrivateKeyEntry): Boolean = runCatching {
        val factory = KeyFactory.getInstance(entry.privateKey.algorithm, ANDROID_KEYSTORE)
        val keyInfo = factory.getKeySpec(entry.privateKey, KeyInfo::class.java)
        keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
            keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
    }.getOrDefault(false)

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "lattice_edge_benchmark_v1"

        fun formatFramesSummary(frames: FrameMetricsSnapshot): String {
            return if (frames.totalFramesObserved == 0L) {
                "frames=0 (UNOBSERVED_BACKGROUND)"
            } else {
                "frames=${frames.totalFramesObserved}; p99Us=${frames.p99Us}; " +
                    "jitterUs=${"%.1f".format(Locale.US, frames.vsyncJitterUs)}; " +
                    "dropped=${frames.droppedFrames}"
            }
        }
    }
}
