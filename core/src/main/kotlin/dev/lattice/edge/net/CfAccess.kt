package dev.lattice.edge.net

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Cloudflare Access helpers shared by every client that reaches a self-hosted service through
 * Access with a service token (Open WebUI, Chatterbox). Never log the values passed in here.
 */
object CfAccess {
    const val HEADER_CF_ID = "CF-Access-Client-Id"
    const val HEADER_CF_SECRET = "CF-Access-Client-Secret"

    /** Adds the service-token headers to [builder]. */
    fun applyHeaders(builder: Request.Builder, clientId: String, clientSecret: String): Request.Builder =
        builder
            .header(HEADER_CF_ID, clientId)
            .header(HEADER_CF_SECRET, clientSecret)

    /**
     * Cloudflare Access answers a request it does not accept with a 302 to its login host
     * (or, behind some proxies, a 200 HTML login page) instead of JSON or audio.
     */
    fun isAccessRejection(r: Response): Boolean =
        r.isRedirect || r.header("Content-Type").orEmpty().startsWith("text/html")

    /**
     * OkHttp builder with the defaults every Access-routed client needs: redirects are never
     * followed, because a redirect means Access wants an interactive login.
     */
    fun noRedirectClientBuilder(
        connectTimeoutMs: Long = 10_000,
        readTimeoutMs: Long = 120_000,
    ): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(false)
}
