package dev.lattice.edge.ime

/** Deterministic prompt assembly (spec 2.1, 3.3, 3.5). Same inputs give byte-identical output. */
object PromptBuilder {
    const val HEADER = "Rewrite the user's text. Return only the rewritten text: no preamble, quotes, commentary, or leading blank lines."
    const val PLACEHOLDER = "{{text}}"

    /** TABLE and YAML_SPEC are mutually exclusive: selecting one replaces the other. */
    fun toggle(selected: Set<Macro>, m: Macro): Set<Macro> = when {
        m in selected -> selected - m
        m == Macro.TABLE -> selected - Macro.YAML_SPEC + m
        m == Macro.YAML_SPEC -> selected - Macro.TABLE + m
        else -> selected + m
    }

    data class Spec(
        val refine: RefineAction? = null,
        val macros: Set<Macro> = emptySet(),
        val custom: List<CustomMacro> = emptyList(),
        val tone: Tone = Tone.NEUTRAL,
        val length: Length = Length.SAME,
        val translateTo: String? = null,
        val savedBody: String? = null,
    )

    /** System prompt only (no field text). */
    fun system(spec: Spec): String {
        val parts = mutableListOf(HEADER)
        spec.refine?.let { parts += it.fragment }
        Macro.entries.filter { it in spec.macros }.forEach { parts += it.fragment }
        spec.custom.sortedWith(compareBy({ it.gridOrder }, { it.id })).forEach { parts += it.fragment }
        spec.translateTo?.let { parts += "Translate the text into $it." }
        spec.tone.fragment?.let { parts += it }
        spec.length.fragment?.let { parts += it }
        return parts.joinToString("\n")
    }

    /** User message: saved prompt body with {{text}} replaced, or text appended once. */
    fun user(spec: Spec, text: String): String {
        val body = spec.savedBody ?: return text
        return if (body.contains(PLACEHOLDER)) body.replace(PLACEHOLDER, text) else "$body\n\n$text"
    }

    /** Preview string shown in the macro grid, with its hash for the footer. */
    fun preview(spec: Spec, text: String): String = system(spec) + "\n---\n" + user(spec, text)
}
