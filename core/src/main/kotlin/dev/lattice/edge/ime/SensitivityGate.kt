package dev.lattice.edge.ime

/** Result of Gate 0 (KEYBOARD_SPEC 4.1). */
enum class Sensitivity { SENSITIVE, NORMAL }

/**
 * Gate 0: fail-closed classification of the focused field.
 * Constants mirror android.text.InputType / android.view.inputmethod.EditorInfo
 * (checked against android.jar in the app unit test `ImeConstantsTest`).
 */
object SensitivityGate {
    const val TYPE_NULL = 0
    const val TYPE_MASK_CLASS = 0x0000000f
    const val TYPE_MASK_VARIATION = 0x00000ff0
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0
    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010
    const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000

    /**
     * [hasEditorInfo] false means EditorInfo was null. [hostPackage] is checked against [neverAi].
     */
    fun classify(
        inputType: Int,
        imeOptions: Int,
        hasEditorInfo: Boolean = true,
        hostPackage: String? = null,
        neverAi: Set<String> = emptySet(),
    ): Sensitivity {
        if (!hasEditorInfo) return Sensitivity.SENSITIVE
        if (inputType == TYPE_NULL) return Sensitivity.SENSITIVE
        // crunch-v9: never-AI holds whatever the debug switches say (Chi 12:06Z 12-19).
        if (hostPackage != null && hostPackage in neverAi) return Sensitivity.SENSITIVE
        // Chi 2026-12-19: the other field rules are off for this test round (password, no-learning).
        if (dev.lattice.edge.router.PrivacyFilter.SCREEN_RULES_OFF) return Sensitivity.NORMAL
        if (imeOptions and IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return Sensitivity.SENSITIVE
        if (hostPackage != null && hostPackage in neverAi) return Sensitivity.SENSITIVE
        val cls = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        if (cls == TYPE_CLASS_TEXT && variation in setOf(
                TYPE_TEXT_VARIATION_PASSWORD,
                TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                TYPE_TEXT_VARIATION_WEB_PASSWORD,
            )
        ) return Sensitivity.SENSITIVE
        if (cls == TYPE_CLASS_NUMBER && variation == TYPE_NUMBER_VARIATION_PASSWORD) return Sensitivity.SENSITIVE
        return Sensitivity.NORMAL
    }
}
