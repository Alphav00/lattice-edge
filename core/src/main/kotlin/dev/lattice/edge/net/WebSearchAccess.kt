package dev.lattice.edge.net

import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.LocalTools
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** S2 policy for the network tools: which are offered, and when the user's Access token may go along. */
object WebSearchAccess {
    /** fetch_url always; web_search only once the user has set an https SearXNG address. */
    fun offered(searxngUrl: String): List<ToolSpec> = LocalTools.networkSpecs.filter {
        it.name != LocalTools.WEB_SEARCH || searxngUrl.trim().toHttpUrlOrNull()?.isHttps == true
    }

    /**
     * True when the search server's own Cloudflare Access token (Settings > Tools > Web search) may go with a
     * request: the address is https and both halves of the token are set. Nothing is borrowed from any other setting.
     */
    /** True for an https address, whatever the case of the scheme ("HTTPS://x" counts). */
    fun isHttpsAddress(searxngUrl: String): Boolean = searxngUrl.trim().toHttpUrlOrNull()?.isHttps == true

    fun sendsToken(searxngUrl: String, clientId: String, clientSecret: String): Boolean =
        isHttpsAddress(searxngUrl) && clientId.isNotBlank() && clientSecret.isNotBlank()
}
