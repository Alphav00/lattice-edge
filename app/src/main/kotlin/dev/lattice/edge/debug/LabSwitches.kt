package dev.lattice.edge.debug

import android.content.Context
import android.content.pm.ApplicationInfo
import dev.lattice.edge.router.PrivacyFilter

/**
 * Debug builds only: arms [PrivacyFilter.SCREEN_RULES_OFF] for the crunch lab test round. Release and qa are not
 * debuggable, so they always keep every screen rule on and cannot change the switch.
 *
 * [apply] takes the build's lab flag (BuildConfig.SCREEN_RULES_OFF) as the default until the user moves the debug-only
 * toggle; the saved value lives in the existing "debug" preferences.
 */
object LabSwitches {
    private const val PREFS = "debug"
    private const val KEY_SCREEN_RULES_OFF = "screen_rules_off"

    /** Called first in LatticeApp.onCreate(), before the app graph reads any screen text. */
    fun apply(ctx: Context, buildLab: Boolean) {
        val prefs = prefs(ctx)
        val saved = if (prefs.contains(KEY_SCREEN_RULES_OFF)) prefs.getBoolean(KEY_SCREEN_RULES_OFF, false) else buildLab
        PrivacyFilter.setScreenRulesOffForLab(screenRulesOff(isDebuggable(ctx), saved))
    }

    /** Debug builds only; release and qa ignore it. Takes effect on the next gate read. */
    fun setScreenRulesOff(ctx: Context, off: Boolean) {
        if (!isDebuggable(ctx)) return
        prefs(ctx).edit().putBoolean(KEY_SCREEN_RULES_OFF, off).apply()
        PrivacyFilter.setScreenRulesOffForLab(off)
    }

    internal fun screenRulesOff(debuggable: Boolean, prefOn: Boolean): Boolean = debuggable && prefOn

    private fun isDebuggable(ctx: Context): Boolean =
        (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
