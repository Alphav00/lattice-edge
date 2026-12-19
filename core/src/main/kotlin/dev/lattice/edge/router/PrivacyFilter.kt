package dev.lattice.edge.router

/**
 * Chi 2026-12-19 (crunch build): the Private and screen-text filter on TOOLS is off. A Private chat or a screen turn
 * still answers with an on-device model only; web and other off-device tools may be offered, and each still asks
 * the user first (every side-effect tool shows Allow). Turning Private or screen reading on shows a one-time warning.
 * Set true to bring the old gate back; the code behind it is unchanged.
 */
object PrivacyFilter {
    /**
     * Chi 2026-12-19: every screen-text rule is off for this test round (never-AI list, deny list, sensitive-field
     * refusal, number masking, password/sensitive node drops). Screen text still goes only to the on-device model.
     * Set to false to bring the rules back.
     */
    @JvmField var SCREEN_RULES_OFF: Boolean = true

    const val TOOLS_BLOCKED = false
}
