package dev.lattice.edge.tools

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Allow always" (Chi 2026-12-19 12:17Z, lab build): tools the user approved for good from the Allow prompt. Each is
 * the user's own tap on that tool; the list shows in Settings > Consent and can be cleared there at any time.
 */
object AlwaysAllow {
    private var prefs: SharedPreferences? = null
    private val _tools = MutableStateFlow<Set<String>>(emptySet())
    val tools: StateFlow<Set<String>> = _tools

    fun init(ctx: Context) {
        if (prefs != null) return
        prefs = ctx.applicationContext.getSharedPreferences("always_allow_tools", Context.MODE_PRIVATE).also {
            _tools.value = it.getStringSet(KEY, emptySet()).orEmpty().toSet()
        }
    }

    fun has(tool: String): Boolean = tool in _tools.value

    @Synchronized fun add(tool: String) {
        if (tool.isBlank()) return
        _tools.value = _tools.value + tool
        prefs?.edit()?.putStringSet(KEY, _tools.value)?.apply()
    }

    @Synchronized fun remove(tool: String) {
        _tools.value = _tools.value - tool
        prefs?.edit()?.putStringSet(KEY, _tools.value)?.apply()
    }

    @Synchronized fun clear() {
        _tools.value = emptySet()
        prefs?.edit()?.remove(KEY)?.apply()
    }

    private const val KEY = "tools"
}
