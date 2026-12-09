package dev.lattice.edge.ime

/** Deterministic prompt assembly (spec 2.1, 3.3, 3.5). Same inputs give byte-identical output. */
object PromptBuilder {
    /** Neutral for every action: analysis, saved and custom prompts all start here. */
    const val HEADER = "Follow the instruction on the user's text. Reply with the result only, no preamble."
    const val SAME_LANGUAGE = "Reply in the same language as the text."
    const val TIGHTEN_LENGTH = "Never make it longer than the original."
    const val POLISH_LENGTH = "Keep about the same length."
    /** Only where the reply replaces the user's text and nothing asks for analysis. */
    const val REWRITE_ONLY = "Return only the rewritten text. Do not wrap it in quotes. No commentary, no leading blank lines."
    const val STRUCTURED_JSON_INSTRUCTION =
        "Return ONLY a single valid JSON object matching schema_version \"$TONE_ADJUSTMENT_SCHEMA_VERSION\". " +
            "Output raw JSON only: no markdown fences, no prose preamble, and no trailing commentary. " +
            "Required keys: \"tone\", \"target_register\" (\"casual\"|\"neutral\"|\"formal\"|\"warm\"|\"direct\"), " +
            "\"rewritten_text\", \"schema_version\" (\"$TONE_ADJUSTMENT_SCHEMA_VERSION\"), and \"constraints\" (string array)."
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
        val structuredJson: Boolean = false,
    )

    /** System prompt only (no field text). */
    fun system(spec: Spec): String {
        val parts = mutableListOf(HEADER)
        spec.refine?.let { parts += it.fragment }
        val rewrite = spec.refine == RefineAction.TIGHTEN || spec.refine == RefineAction.POLISH
        if (rewrite && spec.translateTo == null) parts += SAME_LANGUAGE
        if (rewrite && spec.length == Length.SAME) parts += if (spec.refine == RefineAction.TIGHTEN) TIGHTEN_LENGTH else POLISH_LENGTH
        Macro.entries.filter { it in spec.macros }.forEach { parts += it.fragment }
        spec.custom.sortedWith(compareBy({ it.gridOrder }, { it.id })).forEach { parts += it.fragment }
        spec.translateTo?.let { parts += "Translate the text into $it." }
        spec.tone.fragment?.let { parts += it }
        spec.length.fragment?.let { parts += it }
        if (spec.structuredJson) {
            parts += STRUCTURED_JSON_INSTRUCTION
        } else if (replacesText(spec)) {
            parts += REWRITE_ONLY
        }
        return parts.joinToString("\n")
    }

    /** True when the reply replaces the text and no analysis macro, custom macro, saved body or JSON schema is involved. */
    fun replacesText(spec: Spec): Boolean =
        !spec.structuredJson && spec.savedBody == null && spec.macros.isEmpty() && spec.custom.isEmpty() &&
            (spec.refine == RefineAction.TIGHTEN || spec.refine == RefineAction.POLISH ||
                spec.tone != Tone.NEUTRAL || spec.length != Length.SAME || spec.translateTo != null)

    /** True when the run rewrites the user's own text in place; a translation or an analysis action does not. */
    fun isRewrite(spec: Spec): Boolean = replacesText(spec) && spec.translateTo == null

    /** User message: saved prompt body with {{text}} replaced, or text appended once. */
    fun user(spec: Spec, text: String): String {
        val body = spec.savedBody ?: return text
        return if (body.contains(PLACEHOLDER)) body.replace(PLACEHOLDER, text) else "$body\n\n$text"
    }

    /** Preview string shown in the macro grid, with its hash for the footer. */
    fun preview(spec: Spec, text: String): String = system(spec) + "\n---\n" + user(spec, text)
}
