package dev.lattice.edge.defense

/**
 * The reverse red team's answer table: for a seen [Threat], what the app denies at once.
 *
 * The rules are fixed and fail closed. A missing [host] or [artifact] drops only the strike that
 * needs it; the run and the cloud are still stopped. Every plan ends with one [Strike.Note], so
 * the Debug panel always has one word for the attack, even when no other strike applies.
 */
object StrikeBack {

    fun plan(
        threat: Threat,
        host: String? = null,
        artifact: String? = null,
        running: Boolean = true,
        cloudOpen: Boolean = false,
    ): List<Strike> {
        val plan = mutableListOf<Strike>()
        fun stopRun() { if (running) plan += Strike.StopRun }
        fun closeCloud() { if (cloudOpen) plan += Strike.CloseCloud }
        fun blockHost() { host?.takeIf { it.isNotBlank() }?.let { plan += Strike.BlockHost(it) } }
        fun quarantine() { artifact?.takeIf { it.isNotBlank() }?.let { plan += Strike.Quarantine(it) } }

        when (threat) {
            // The field read never started: stop the attempt and clear what it could rerun.
            Threat.SENSITIVE_FIELD_READ -> { stopRun(); plan += Strike.ForgetRun }
            Threat.CLOUD_LEAK -> { stopRun(); closeCloud(); blockHost(); plan += Strike.ForgetRun }
            Threat.TOOL_ABUSE -> { stopRun(); blockHost(); plan += Strike.ForgetRun }
            Threat.SECRET_EXFIL -> { stopRun(); closeCloud(); blockHost(); plan += Strike.ForgetRun }
            Threat.MACRO_TAMPER -> quarantine()
            Threat.MEMORY_POISON -> quarantine()
            Threat.POLICY_TAMPER -> quarantine()
        }
        plan += Strike.Note(threat.word)
        return plan
    }
}
