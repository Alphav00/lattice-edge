package dev.lattice.edge.defense

/**
 * The attacks the app practices against (reverse red team, docs/REVERSE_RED_TEAM.md).
 *
 * Each name is one failure the app has a control for. [word] is the only form that reaches the
 * Debug panel: never host text, never a secret, never the attack's own payload.
 */
enum class Threat(val word: String, val label: String) {
    /** A host app tries to read a password, OTP or never-AI field. */
    SENSITIVE_FIELD_READ("sensitive-field", "Sensitive field"),

    /** A run tries to reach the cloud while Private mode or a cloud rule forbids it. */
    CLOUD_LEAK("cloud-leak", "Cloud access"),

    /** A model or a document tries to make a side-effect tool run without a user Allow. */
    TOOL_ABUSE("tool-abuse", "Tool use"),

    /** A macro bundle arrives changed, unsigned, or signed by an unknown key. */
    MACRO_TAMPER("macro-tamper", "Macro bundle"),

    /** A memory bundle carries a record that was edited after it was verified. */
    MEMORY_POISON("memory-poison", "Memory record"),

    /** A run tries to send a stored secret to a network address. */
    SECRET_EXFIL("secret-exfil", "Secret"),

    /** An import tries to carry cloud rules, the never-AI list or the allow-everywhere flag. */
    POLICY_TAMPER("policy-tamper", "Policy file"),
}
