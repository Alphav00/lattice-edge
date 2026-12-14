package dev.lattice.edge.defense

import kotlinx.coroutines.CancellationException

/**
 * The app functions that let the app strike back.
 *
 * Each [Strike] becomes one local action through the callback for it. The owner of a surface
 * supplies the callbacks: the keyboard blocks a host, stops its run and drops its candidates; a
 * screen with stored artifacts supplies [quarantine]. [strike] never throws, because a defence
 * that stops halfway is worse than the attack it answers: a failed action is logged by name, and
 * the rest of the plan still runs.
 */
class DefenseCenter(
    private val blockHost: suspend (String) -> Unit,
    private val closeCloud: suspend () -> Unit = {},
    private val stopRun: () -> Unit = {},
    private val forgetRun: () -> Unit = {},
    private val quarantine: suspend (String) -> Unit = {},
    private val log: (String) -> Unit = {},
) {

    /** Applies the strikes for [threat] in order and returns the ones that ran. Never text, never a throw. */
    suspend fun strike(
        threat: Threat,
        host: String? = null,
        artifact: String? = null,
        running: Boolean = true,
        cloudOpen: Boolean = false,
    ): List<Strike> {
        val plan = StrikeBack.plan(threat, host, artifact, running, cloudOpen)
        val applied = mutableListOf<Strike>()
        for (strike in plan) {
            try {
                apply(strike)
                applied += strike
                // One word per real step, so the Debug panel and the adb checklist can see it.
                if (strike !is Strike.Note && strike !is Strike.ForgetRun) log("done:" + strikeName(strike))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Name the failed step only. The attack's payload is never read or logged.
                log("failed:" + strikeName(strike))
            }
        }
        return applied
    }

    private suspend fun apply(strike: Strike) {
        when (strike) {
            is Strike.BlockHost -> blockHost(strike.hostPackage)
            Strike.CloseCloud -> closeCloud()
            Strike.StopRun -> stopRun()
            Strike.ForgetRun -> forgetRun()
            is Strike.Quarantine -> quarantine(strike.artifactId)
            is Strike.Note -> log(strike.code)
        }
    }

    private fun strikeName(strike: Strike): String = when (strike) {
        is Strike.BlockHost -> "block-host"
        Strike.CloseCloud -> "close-cloud"
        Strike.StopRun -> "stop-run"
        Strike.ForgetRun -> "forget-run"
        is Strike.Quarantine -> "quarantine"
        is Strike.Note -> "note"
    }
}
