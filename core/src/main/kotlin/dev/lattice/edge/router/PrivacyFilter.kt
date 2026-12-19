package dev.lattice.edge.router

/**
 * Lab switches (crunch builds only). Chi 2026-12-19 12:15Z "its supposed to be off ... lab testing": TOOLS_BLOCKED is
 * OFF, so a Private or screen turn may be offered web tools; each call still asks Allow first. Known leak path: an
 * Allow tap can send private text in a search. Set true to bring the gate back; PrivacyFilterLeakTest proves the gate
 * still works when on, and OffDeviceBoundaryTest's table fails while it is off (expected for the lab build).
 */
object PrivacyFilter {
    /**
     * Chi 2026-12-19: every screen-text rule is off for this test round (never-AI list, deny list, sensitive-field
     * refusal, number masking, password/sensitive node drops). Screen text still goes only to the on-device model.
     * Set to false to bring the rules back.
     */
    @JvmField var SCREEN_RULES_OFF: Boolean = true

    @JvmField var TOOLS_BLOCKED: Boolean = false
}
