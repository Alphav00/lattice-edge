package dev.lattice.edge.router

/**
 * Lab switches (crunch builds only). Chi 2026-12-19 12:33Z (Option A, CRITICAL): TOOLS_BLOCKED stays ON, so Private,
 * screen and phone-only turns are never offered web or other off-device tools (621a987f). Only SCREEN_RULES_OFF is a
 * lab switch. PrivacyFilterLeakTest and OffDeviceBoundaryTest pin the gate.
 */
object PrivacyFilter {
    /**
     * Chi 2026-12-19: every screen-text rule is off for this test round (never-AI list, deny list, sensitive-field
     * refusal, number masking, password/sensitive node drops). Screen text still goes only to the on-device model.
     * Set to false to bring the rules back.
     */
    @JvmField var SCREEN_RULES_OFF: Boolean = true

    @JvmField var TOOLS_BLOCKED: Boolean = true
}
