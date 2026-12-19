package dev.lattice.edge.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Checks a web address a model handed to open_url or fetch_url, before the user is asked to approve it
 * (Chi 2026-12-19: a malformed address must never reach the approval prompt). Strict on purpose: a space
 * or a hidden character anywhere is refused rather than quietly encoded, so the address the user approves
 * is exactly the one that is opened or read.
 */
object UrlCheck {
    /** Why [raw] may not be used, in plain words; null when it may. [httpsOnly] for pages that are read. */
    fun problem(raw: String?, httpsOnly: Boolean): String? {
        val s = raw.orEmpty()
        if (s.isBlank()) return "No web address was given."
        if (s.any { it.isWhitespace() || it.isISOControl() || it == '\u00A0' }) {
            return "The web address has a space or a hidden character in it."
        }
        val url = s.toHttpUrlOrNull() ?: return "That is not a full web address. It must start with https://."
        if (httpsOnly && !url.isHttps) return "Only https addresses can be read."
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return "Web addresses with a user name or password are not allowed."
        if (url.host.isBlank()) return "The web address has no site name."
        return null
    }
}
