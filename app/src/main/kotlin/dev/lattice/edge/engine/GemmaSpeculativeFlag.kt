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
        val result = runCatching { set(on) }
        val ok = result.getOrDefault(false)
        if (!ok) {
            val why = result.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "symbol not found"
            Log.w(TAG, "speculative decoding flag not set to $on ($why); running without it")
        }
        return ok
    }

    private fun set(on: Boolean): Boolean {
        val cls = Class.forName(CLASS_NAME)
        val instance = runCatching { cls.getField("INSTANCE").get(null) }.getOrNull()
        // Kotlin object or companion with a property setter.
        val setter = cls.methods.firstOrNull { it.name == SETTER && it.parameterTypes.size == 1 }
        if (setter != null) {
            setter.invoke(if (java.lang.reflect.Modifier.isStatic(setter.modifiers)) null else instance, on)
            return true
        }
        // A plain field, static or on the object instance.
        val field = runCatching { cls.getField(FIELD) }.getOrNull()
            ?: runCatching { cls.getDeclaredField(FIELD).also { it.isAccessible = true } }.getOrNull()
            ?: return false
        field.set(if (java.lang.reflect.Modifier.isStatic(field.modifiers)) null else instance, on)
        return true
    }
}
