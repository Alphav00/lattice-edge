package dev.lattice.edge.defense

/**
 * One denial the app applies after an attack is seen. A strike is local only: it changes what this
 * app will do next. It never sends a message, blocks a network address or touches the attacker.
 */
sealed interface Strike {
    /** Adds [hostPackage] to the never-AI list, so Gate 0 refuses it from the next field on. */
    data class BlockHost(val hostPackage: String) : Strike

    /** Turns "Allow cloud everywhere" off and re-checks the rules. */
    data object CloseCloud : Strike

    /** Cancels the run that is on screen. */
    data object StopRun : Strike

    /** Drops the last run and its candidates, so Cycle cannot rerun the attack. */
    data object ForgetRun : Strike

    /** Keeps a rejected artifact's id out of every load path. */
    data class Quarantine(val artifactId: String) : Strike

    /** One Debug line, by threat word only. */
    data class Note(val code: String) : Strike
}
