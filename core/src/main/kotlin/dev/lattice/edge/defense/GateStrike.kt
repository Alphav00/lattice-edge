package dev.lattice.edge.defense

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.screen.ScreenRefusal

/**
 * Turns the keyboard gate's own refusals into strikes, so the Status row shows real denials.
 *
 * Gate 0 refusing a sensitive or never-AI field, the cloud gate refusing an Open WebUI run, and a
 * cloud run that is stopped when its permission closes are denials the user meets in normal use.
 * Before this, only the opt-in agent calls wrote a `defense` line, so the row showed nothing for
 * them. Each line holds one fixed threat word and nothing else: no field text, no package, no
 * reason sentence. [StrikeLog] accepts the same words from an agent call (`appfn:`) and from a
 * gate refusal (`gate:`).
 */
object GateStrike {
    /** The Debug kind the Status row reads. */
    const val KIND = "defense"

    /** Prefix for a strike the gate itself refused, so the Debug line says where it came from. */
    const val PREFIX = "gate:"

    /** The strike for a Gate 0 field decision; null when the field is allowed. */
    fun of(sensitivity: Sensitivity): Threat? =
        if (sensitivity == Sensitivity.SENSITIVE) Threat.SENSITIVE_FIELD_READ else null

    /**
     * The strike for a run refusal, by its Debug word
     * ([dev.lattice.edge.ime.RefineSession.refusalWord]). A moved field, a missing field or a
     * missing model is not a control refusal, so it is not a strike.
     */
    fun ofRunWord(word: String): Threat? = when (word) {
        "sensitive" -> Threat.SENSITIVE_FIELD_READ
        "cloud_off" -> Threat.CLOUD_LEAK
        else -> null
    }

    /** The strike for a refused field context. Only the sensitive-field refusal is a strike. */
    fun of(refusal: ScreenRefusal): Threat? =
        if (refusal == ScreenRefusal.SENSITIVE_FIELD) Threat.SENSITIVE_FIELD_READ else null

    /** The Debug detail for [threat]: the prefix and its word, never text or a package. */
    fun detail(threat: Threat): String = PREFIX + threat.word

    /** The event the Debug log holds for [threat]; [atMillis] is the denial's time. */
    fun event(threat: Threat, atMillis: Long): DebugEvent =
        DebugEvent(atMillis, KIND, detail = detail(threat))

    /** Writes one strike line through [add], which is the app's Debug log. */
    fun log(threat: Threat, add: (kind: String, detail: String) -> Unit) {
        add(KIND, detail(threat))
    }
}
