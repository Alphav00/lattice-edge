package dev.lattice.edge.horus

import android.content.Context

/**
 * The two names the cockpit needs. Neither is secret: the agent name is the KV key suffix Horus looks
 * up (`agent:<name>`), the node name is a label inside each sighting. Both start blank so nothing is
 * uploaded under a guessed name.
 */
class CockpitPrefs(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("horus_cockpit", Context.MODE_PRIVATE)

    var agent: String
        get() = prefs.getString(KEY_AGENT, "").orEmpty()
        set(v) { prefs.edit().putString(KEY_AGENT, v.trim()).apply() }

    var node: String
        get() = prefs.getString(KEY_NODE, "").orEmpty()
        set(v) { prefs.edit().putString(KEY_NODE, v.trim()).apply() }

    private companion object {
        const val KEY_AGENT = "agent"
        const val KEY_NODE = "node"
    }
}
