package dev.lattice.edge.screen

/** Where a context block came from: the accessibility guard, the assistant, or the keyboard field ([FieldTurn]). */
enum class ScreenSource(val logWord: String) {
    ACCESSIBILITY("a11y"),
    ASSIST("assist"),
    IME("ime"),
}

/** One piece of visible text, as the capture adapter read it. No Android types, so the JVM can test it. */
data class ScreenNode(
    val text: String,
    val className: String? = null,
    val viewIdName: String? = null,
    val editable: Boolean = false,
    val password: Boolean = false,
    /** The app marked the view sensitive (`isAccessibilityDataSensitive`, Android 16 and later). */
    val sensitive: Boolean = false,
    /** The view holds input focus. */
    val focused: Boolean = false,
)

/** The field that holds input focus, when there is one. [inputType] and [imeOptions] are the EditorInfo values (0 when unknown). */
data class FocusedField(
    val inputType: Int = 0,
    val imeOptions: Int = 0,
    val password: Boolean = false,
)

/**
 * The visible text of the app in front, read once on demand. Nodes are in top-to-bottom order.
 * It lives in memory for one panel session and is never stored.
 */
data class ScreenSnapshot(
    val source: ScreenSource,
    /** The package of the window that was read; null when it could not be told (the snapshot is then refused). */
    val hostPackage: String?,
    val appLabel: String? = null,
    val windowTitle: String? = null,
    val nodes: List<ScreenNode> = emptyList(),
    val focusedField: FocusedField? = null,
    val capturedAtMillis: Long = 0L,
)
