package dev.lattice.edge.router

/**
 * Crunch switches. TOOLS_BLOCKED is back ON (Chi 2026-12-19 12:06Z, crunch-v9): with it off, a Private or screen turn
 * was offered web tools and one Allow tap could send private text off the phone. Private turns, screen turns and
 * phone-only rows get no off-device tool, open_url is refused in Private, and phone-only values are masked per call.
 * Pinned by PrivacyFilterLeakTest and OffDeviceBoundaryTest; never turn it off again for a build.
 */
object PrivacyFilter {
    /**
     * Chi 2026-12-19: every screen-text rule is off for this test round (never-AI list, deny list, sensitive-field
     * refusal, number masking, password/sensitive node drops). Screen text still goes only to the on-device model.
     * Set to false to bring the rules back.
     */
    @JvmField var SCREEN_RULES_OFF: Boolean = true

    const val TOOLS_BLOCKED = true
}
