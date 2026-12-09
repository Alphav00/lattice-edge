package dev.lattice.edge.engine

import android.util.Log

/**
 * Sets LiteRT-LM's process-global speculative decoding switch, `ExperimentalFlags.enableSpeculativeDecoding`
 * (Google's Android docs, #148), before an Engine is initialised.
 *
 * The symbol could not be compile-checked against litertlm 0.20.1 from the build sandbox, so it is
 * reached by reflection and any mismatch (class, field or setter missing) degrades to off with a log
 * line instead of breaking the build or the load. This is the only place that touches the flag.
 */
object GemmaSpeculativeFlag {
    private const val TAG = "GemmaEngine"
    private const val CLASS_NAME = "com.google.ai.edge.litertlm.ExperimentalFlags"
    private const val FIELD = "enableSpeculativeDecoding"
    private const val SETTER = "setEnableSpeculativeDecoding"

    /** Sets the flag to [on]; true when it now holds that value, false when it could not be set. */
    fun apply(on: Boolean): Boolean {
        val outcome = ReflectiveFlag.set(CLASS_NAME, FIELD, SETTER, on)
        if (outcome == ReflectiveFlag.Outcome.Set) return true
        val why = when (outcome) {
            is ReflectiveFlag.Outcome.MissingClass -> "class not found"
            ReflectiveFlag.Outcome.MissingMember -> "symbol not found"
            is ReflectiveFlag.Outcome.Failed -> "${outcome.cause.javaClass.simpleName}: ${outcome.cause.message}"
            ReflectiveFlag.Outcome.Set -> ""
        }
        // Only worth a warning when the user asked for the flag; the default-off path stays quiet.
        if (on) Log.w(TAG, "speculative decoding flag not set ($why); running without it")
        else Log.d(TAG, "speculative decoding flag not cleared ($why)")
        return false
    }
}
