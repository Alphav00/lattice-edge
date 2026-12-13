package dev.lattice.edge.assist

import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.screen.FocusedField
import dev.lattice.edge.screen.ScreenNode

/**
 * One view of the app in front, as the assist gesture hands it over (AssistStructure.ViewNode on the
 * phone). No Android types, so the JVM can test the flattening rules.
 */
interface AssistView {
    val text: String?
    val contentDescription: String?
    val className: String?
    val idEntry: String?
    /** EditorInfo-style input type; 0 for a view that takes no text. */
    val inputType: Int
    val visible: Boolean
    val focused: Boolean
    /** The app marked the view sensitive or excluded it from personalized learning. */
    val sensitive: Boolean
    val children: List<AssistView>
}

/**
 * Flattens the assist view tree into [ScreenNode]s in top-to-bottom order, for [dev.lattice.edge.screen.ScreenRedactor]
 * (#152). Hidden views and their subtrees are skipped; a password-type field is marked so the redactor drops it;
 * the walk stops at [MAX_NODES] and [MAX_DEPTH] so a huge or hostile tree cannot stall the assistant.
 */
object AssistNodes {
    const val MAX_NODES = 400
    const val MAX_DEPTH = 64

    fun flatten(roots: List<AssistView>): List<ScreenNode> {
        val out = ArrayList<ScreenNode>()
        fun walk(v: AssistView, depth: Int) {
            if (out.size >= MAX_NODES || depth > MAX_DEPTH || !v.visible) return
            val label = v.text?.toString()?.takeIf { it.isNotBlank() } ?: v.contentDescription?.takeIf { it.isNotBlank() }
            if (label != null) {
                out += ScreenNode(
                    text = label,
                    className = v.className,
                    viewIdName = v.idEntry,
                    editable = v.inputType != 0,
                    password = isPassword(v.inputType),
                    sensitive = v.sensitive,
                    focused = v.focused,
                )
            }
            for (c in v.children) walk(c, depth + 1)
        }
        roots.forEach { walk(it, 0) }
        return out
    }

    /** The focused text field, for the redactor's whole-screen refusal while a sensitive field is open. */
    fun focusedField(roots: List<AssistView>): FocusedField? {
        var seen = 0
        fun find(v: AssistView, depth: Int): AssistView? {
            if (++seen > MAX_NODES * 4 || depth > MAX_DEPTH || !v.visible) return null
            // A focused web password box often has input type 0 but is marked sensitive.
            if (v.focused && (v.inputType != 0 || v.sensitive)) return v
            for (c in v.children) find(c, depth + 1)?.let { return it }
            return null
        }
        val f = roots.firstNotNullOfOrNull { find(it, 0) } ?: return null
        return FocusedField(inputType = f.inputType, password = isPassword(f.inputType) || f.sensitive)
    }

    /** Password variations of text and number fields (the same set the keyboard's gate uses). */
    fun isPassword(inputType: Int): Boolean {
        if (inputType == 0) return false
        val cls = inputType and SensitivityGate.TYPE_MASK_CLASS
        val variation = inputType and SensitivityGate.TYPE_MASK_VARIATION
        return (cls == SensitivityGate.TYPE_CLASS_TEXT && variation in TEXT_PASSWORDS) ||
            (cls == SensitivityGate.TYPE_CLASS_NUMBER && variation == SensitivityGate.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private val TEXT_PASSWORDS = setOf(
        SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD,
        SensitivityGate.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        SensitivityGate.TYPE_TEXT_VARIATION_WEB_PASSWORD,
    )
}
