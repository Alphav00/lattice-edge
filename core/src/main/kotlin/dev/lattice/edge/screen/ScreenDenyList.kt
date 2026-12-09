package dev.lattice.edge.screen

/**
 * Apps whose screen text is never read, on top of the never-AI list: banking and payments, health,
 * password managers and authenticators. An entry is a package name, or a prefix ending in `.*`
 * (`com.example.*` matches `com.example` and everything under it). The list is a starting point, not a
 * promise to know every such app: the user edits it ([parse], [render]) and the never-AI list still applies.
 */
object ScreenDenyList {
    val DEFAULT: Set<String> = linkedSetOf(
        // Password managers and authenticators
        "com.bitwarden.*", "com.x8bit.bitwarden", "com.agilebits.onepassword", "com.onepassword.*",
        "com.lastpass.*", "com.keepersecurity.passwordmanager", "com.kunzisoft.keepass.*",
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
        "com.proton.pass.*", "proton.android.pass", "com.dashlane",
        // Banking and payments
        "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile", "com.citi.citimobile",
        "com.usaa.mobile.android.usaa", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash",
        "com.revolut.revolut", "co.uk.getmondo", "com.starlingbank.android", "de.number26.android",
        "com.google.android.apps.walletnfcrel", "com.coinbase.android", "com.ally.MobileBanking",
        "com.konylabs.capitalone", "com.td", "com.schwab.mobile", "com.fidelity.android",
        // Health
        "com.google.android.apps.healthdata", "com.samsung.android.shealth", "epic.mychart.android",
        "com.teladoc.members", "com.myfitnesspal.android", "com.flo.*", "com.clue.android",
        "com.fitbit.FitbitMobile",
    )

    /** True when [pkg] is covered by an entry of [list]. A null or blank package is never covered here (the redactor refuses it). */
    fun matches(list: Set<String>, pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return list.any { e ->
            if (e.endsWith(".*")) {
                val base = e.removeSuffix(".*")
                pkg == base || pkg.startsWith("$base.")
            } else pkg == e
        }
    }

    /** One entry per line (or comma); blank lines and `#` comments are skipped; entries are trimmed and lower case is not forced. */
    fun parse(text: String): Set<String> = text.split('\n', ',')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .toCollection(linkedSetOf())

    fun render(list: Set<String>): String = list.joinToString("\n")
}
