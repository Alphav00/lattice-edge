package dev.lattice.edge.horus

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/** Test-only Ed25519 on the JDK's own provider (JDK 15+). The app uses Tink instead. */
object JdkEd25519 : Ed25519Verifier {
    private val X509_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

    override fun verify(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean {
        val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(X509_PREFIX + publicKey))
        return Signature.getInstance("Ed25519").run { initVerify(key); update(message); verify(signature) }
    }

    class TestSigner : Ed25519Signer {
        private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        private val priv: PrivateKey = kp.private
        val rawPublic: ByteArray = kp.public.encoded.takeLast(32).toByteArray()
        override val publicKeyB64u: String = HorusTrust.b64u(rawPublic)
        override fun sign(message: ByteArray): ByteArray =
            Signature.getInstance("Ed25519").run { initSign(priv); update(message); sign() }
    }
}
