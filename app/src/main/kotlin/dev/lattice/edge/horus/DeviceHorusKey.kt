package dev.lattice.edge.horus

import android.content.Context
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.PublicKeySign
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.signature.Ed25519PublicKey
import com.google.crypto.tink.signature.SignatureConfig
import com.google.crypto.tink.subtle.Ed25519Verify

/**
 * This phone's own Horus agent key: Ed25519, made on first use by Tink, with the keyset sealed by an
 * Android Keystore master key, so the private key on disk is useless off this device.
 *
 * It is NOT a golden key. Golden K1/K2 stay on bld-golden; the phone only checks charts against their
 * public halves ([HorusTrust.GOLDEN_PUBKEYS]). Horus accepts this key's sightings once its public key
 * is registered as `agent:<name>` in the HORUS KV namespace (a step Chi does, not the app).
 */
class DeviceHorusKey(private val ctx: Context) : Ed25519Signer {

    private val handle by lazy {
        SignatureConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(ctx, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(KeyTemplates.get("ED25519_RAW"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
    }

    private val signer: PublicKeySign by lazy {
        handle.getPrimitive(RegistryConfiguration.get(), PublicKeySign::class.java)
    }

    override val publicKeyB64u: String by lazy {
        val pub = handle.publicKeysetHandle.primary.key as Ed25519PublicKey
        HorusTrust.b64u(pub.publicKeyBytes.toByteArray())
    }

    /** STAMP-style fingerprint of the public key, for reading it aloud or matching it in KV. */
    val fingerprint12: String by lazy { HorusTrust.sha256x12(HorusTrust.b64uDecode(publicKeyB64u)) }

    override fun sign(message: ByteArray): ByteArray = signer.sign(message)

    private companion object {
        const val KEYSET_NAME = "horus_agent_keyset"
        const val KEYSET_PREFS = "horus_agent_keyset_prefs"
        const val MASTER_KEY_URI = "android-keystore://horus_agent_master_key"
    }
}

/** Ed25519 verify on Tink's pure-Java code, so it works on every Android level the app supports. */
object TinkEd25519Verifier : Ed25519Verifier {
    override fun verify(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean =
        runCatching { Ed25519Verify(publicKey).verify(signature, message) }.isSuccess
}
