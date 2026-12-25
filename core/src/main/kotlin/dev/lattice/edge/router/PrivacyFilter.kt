package dev.lattice.edge.router

/**
 * Off-device privacy gates. [TOOLS_BLOCKED] stays on: Private, screen and phone-only turns are never offered web
 * or other off-device tools (621a987f). The screen rules (never-AI list, deny list, sensitive-field refusal,
 * number masking and password/sensitive node drops) are always on; there is no lab switch.
 * PrivacyFilterLeakTest and OffDeviceBoundaryTest pin the gate.
 */
object PrivacyFilter {
    @JvmField var TOOLS_BLOCKED: Boolean = true
}
