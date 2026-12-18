package dev.lattice.edge.pilot

import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * Hex Pilot is an experiment on debug builds only (HP-01): a release or qa build has neither the gesture capability
 * (it sits in the debug source set's accessibility config) nor any of the pilot controls. With this false, nothing in the app changes.
 */
object PilotGate {
    fun enabled(ctx: Context): Boolean = (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
