package dev.lattice.edge.net

import dev.lattice.edge.gate.GateFailure
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.ZeroPlaceholderGate
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Cloudflare Access helpers shared by every client that reaches a self-hosted service through
 * Access with a service token (the SearXNG web search server). Never log the values passed in here.
 */
object CfAccess {
    const val HEADER_CF_ID = "CF-Access-Client-Id"
    const val HEADER_CF_SECRET = "CF-Access-Client-Secret"
    const val HEADER_HANDSHAKE_PROTOCOL = "X-Lattice-Protocol-Version"
    const val HEADER_HANDSHAKE_NONCE = "X-Lattice-Handshake-Nonce"
    const val PROTOCOL_VERSION = "1.0"
    const val MIN_HANDSHAKE_NONCE_LENGTH = 8

    /**
     * Enforces [ZeroPlaceholderGate] (ZP-01..06) on Cloudflare Access service token credentials
     * so blank or placeholder secrets fail closed.
     */
    fun validateCredentials(clientId: String?, clientSecret: String?): GateResult<Pair<String, String>> {
        val id = clientId?.trim().orEmpty()
        val secret = clientSecret?.trim().orEmpty()
        if (id.isEmpty()) {
            return GateResult.HardStop(
                GateFailure("ZP-04", "ERR_EMPTY_DISPATCH", "Missing Cloudflare Access client ID", listOf("cf_access.client_id"))
            )
        }
        if (secret.isEmpty()) {
            return GateResult.HardStop(
                GateFailure("ZP-04", "ERR_EMPTY_DISPATCH", "Missing Cloudflare Access client secret", listOf("cf_access.client_secret"))
            )
        }
        ZeroPlaceholderGate.scanText(id, "cf_access.client_id")?.let { return GateResult.HardStop(it) }
        ZeroPlaceholderGate.scanText(secret, "cf_access.client_secret")?.let { return GateResult.HardStop(it) }
        return GateResult.Pass(id to secret)
    }

    /**
     * Fails closed unless handshake protocol version matches [PROTOCOL_VERSION] and nonce is
     * non-placeholder, at least [MIN_HANDSHAKE_NONCE_LENGTH] characters, and free of whitespace
     * or control characters.
     */
    fun validateHandshakeHeaders(protocolVersion: String?, nonce: String?): GateResult<Pair<String, String>> {
        val version = protocolVersion?.trim().orEmpty()
        val cleanNonce = nonce?.trim().orEmpty()
        if (version != PROTOCOL_VERSION) {
            return GateResult.HardStop(
                GateFailure(
                    "HS-01",
                    "ERR_PROTOCOL_MISMATCH",
                    "Unsupported or missing handshake protocol version (expected $PROTOCOL_VERSION)",
                    listOf("handshake.protocol_version"),
                )
            )
        }
        if (cleanNonce.length < MIN_HANDSHAKE_NONCE_LENGTH || cleanNonce.any { it.isWhitespace() || it.code < 0x21 || it.code > 0x7E }) {
            return GateResult.HardStop(
                GateFailure(
                    "HS-02",
                    "ERR_MALFORMED_NONCE",
                    "Missing or malformed handshake nonce",
                    listOf("handshake.nonce"),
                )
            )
        }
        ZeroPlaceholderGate.scanText(cleanNonce, "handshake.nonce")?.let { return GateResult.HardStop(it) }
        return GateResult.Pass(version to cleanNonce)
    }

    /** Adds the service-token headers to [builder]. Callers check [validateCredentials] first. */
    fun applyHeaders(builder: Request.Builder, clientId: String, clientSecret: String): Request.Builder =
        builder
            .header(HEADER_CF_ID, clientId)
            .header(HEADER_CF_SECRET, clientSecret)

    /**
     * Cloudflare Access answers a request it does not accept with a 302 to its login host
     * (or, behind some proxies, an HTML login page on 2xx/401/403) instead of JSON or audio.
     * HTML on any other status, such as Cloudflare's 502/530 origin-down page, is not Access.
     */
    fun isAccessRejection(r: Response): Boolean =
        r.isRedirect || ((r.isSuccessful || r.code == 401 || r.code == 403) &&
            r.header("Content-Type").orEmpty().startsWith("text/html"))

    /**
     * OkHttp builder with the defaults every Access-routed client needs: redirects are never
     * followed, because a redirect means Access wants an interactive login.
     */
    fun noRedirectClientBuilder(
        connectTimeoutMs: Long = 10_000,
        readTimeoutMs: Long = 120_000,
        callTimeoutMs: Long = 120_000,
    ): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(false)
}
