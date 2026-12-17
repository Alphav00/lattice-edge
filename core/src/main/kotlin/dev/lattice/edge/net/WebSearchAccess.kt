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
     * True when [searxngUrl] and [owuiBaseUrl] are https on the same site (the same last two host labels, for
     * example search.example.com and webui.example.com), so the Cloudflare Access token saved for Open WebUI
     * may be sent to the search server. Any other address gets no token.
     */
    fun sameSite(searxngUrl: String, owuiBaseUrl: String): Boolean {
        val a = searxngUrl.trim().toHttpUrlOrNull() ?: return false
        val b = owuiBaseUrl.trim().toHttpUrlOrNull() ?: return false
        if (!a.isHttps || !b.isHttps) return false
        fun site(h: String) = h.lowercase().trimEnd('.').split('.').takeLast(2).joinToString(".")
        val sa = site(a.host)
        return sa.contains('.') && sa == site(b.host)
    }
}
