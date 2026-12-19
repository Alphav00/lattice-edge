package dev.lattice.edge.ime

import dev.lattice.edge.hash.sha256

/** The 12 built-in macros, in grid (row-major) order. Order here IS the composition order. */
enum class Macro(val fragment: String) {
    DECONSTRUCT("Break the text into its parts: claims, assumptions, and open questions."),
    AUDIT("Audit the text for errors, ambiguity, and unsupported claims. List each finding."),
    EXTRACT("Extract the key facts, names, numbers, and actions as a list."),
    COMPRESS("Compress the text to the fewest words that keep every fact."),
    TABLE("Format the result as a Markdown table."),
    YAML_SPEC("Format the result as a YAML spec."),
    DIFF_PATCH("Return only the minimal changes needed, as a patch."),
    RUNBOOK("Rewrite as a numbered runbook of concrete steps."),
    BUFFER_ONLY("Produce output for reference only; it will not replace the text."),
    VERIFY_COVE("Draft, list verification questions, answer them, then give the verified final."),
    SYNTHESIZE("Synthesize the points into one coherent summary."),
    THINK_THEN_LOCK("Reason briefly, then give one final locked answer with no hedging."),
}

/** A user macro (spec 3.8); appended after the built-ins in [gridOrder] order. */
data class CustomMacro(val id: String, val name: String, val fragment: String, val gridOrder: Int) {
    val sourceHash: String get() = sha256(fragment)
}

enum class Tone(val fragment: String?) {
    CASUAL("Use a casual tone."), NEUTRAL(null), FORMAL("Use a formal tone."),
    WARM("Use a warm tone."), DIRECT("Use a direct tone."),
    // Chi 2026-12-19 phone run: more tones. Added at the end so existing choices keep their place.
    PROFESSIONAL("Use a professional tone."), CONFIDENT("Use a confident tone."),
    EMPATHETIC("Use an empathetic tone."), PLAYFUL("Use a playful tone."),
    PERSUASIVE("Use a persuasive tone."),
}

enum class Length(val fragment: String?) {
    SHORTER("Make it shorter."), SAME(null), LONGER("Make it longer."),
}

/** Built-in refine pills. Deconstruct is an alias of the DECONSTRUCT macro (spec 3.1). */
enum class RefineAction(val fragment: String) {
    TIGHTEN("Tighten the text: remove filler, keep meaning and voice."),
    POLISH("Polish the text: fix grammar, spelling, and flow; keep meaning and voice."),
    DECONSTRUCT(Macro.DECONSTRUCT.fragment),
}
