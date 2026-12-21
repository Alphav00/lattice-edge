package dev.lattice.edge.router

/**
 * Lab switches (crunch builds only). Chi 2026-12-19 12:33Z (Option A, CRITICAL): TOOLS_BLOCKED stays ON, so Private,
 * screen and phone-only turns are never offered web or other off-device tools (621a987f). Only SCREEN_RULES_OFF is a
 * lab switch. PrivacyFilterLeakTest and OffDeviceBoundaryTest pin the gate.
 *
 * crunch-v9: SCREEN_RULES_OFF is a build choice now, not a constant. The default is the safe one
 * (the rules on); the lab build turns them off at start-up from BuildConfig (LatticeApp.onCreate).
 */
object PrivacyFilter {
    /**
     * The screen-text rules: the never-AI list, the deny list, the sensitive-field refusal, number
     * masking and the password/sensitive node drops.
     *
     * ON by default. The lab build turns them off at start-up (BuildConfig.SCREEN_RULES_OFF, see
     * LatticeApp.onCreate); every other build keeps them on. A compile-time `true` here put the
     * rules off in every build, CI included, and left the 30 screen-rule tests in :core red.
     *
     * Screen text still goes only to the on-device model, rules on or off.
     */
    @JvmField var SCREEN_RULES_OFF: Boolean = false

    @JvmField var TOOLS_BLOCKED: Boolean = true
}
