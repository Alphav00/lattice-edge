package dev.lattice.edge.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.lattice.edge.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Restarts the assistant after reboot / app update if the user left it on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        val ctx = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (ctx.graph.settings.snapshot().serviceEnabled) {
                    try {
                        AssistantService.start(ctx)
                    } catch (e: Exception) {
                        // Starting a specialUse FGS from BOOT_COMPLETED on Android 15+ is not verified;
                        // never crash, ask the user to tap instead.
                        Notifications.tapToStart(ctx)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
