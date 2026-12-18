package dev.lattice.edge.ui.theme

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.content.ContextCompat

/**
 * True while the phone's Battery Saver is on (H4). Decorative frame loops (Hex, the Hub rings, the telemetry
 * scope) hold their current frame instead of drawing 60 times a second; nothing else changes. Always false
 * in previews and screenshots, so goldens are unaffected.
 */
@Composable
fun rememberPowerSaveMode(): Boolean {
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var on by remember(power) { mutableStateOf(!inspection && power?.isPowerSaveMode == true) }
    DisposableEffect(context, power, inspection) {
        if (inspection || power == null) return@DisposableEffect onDispose { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                on = power.isPowerSaveMode
            }
        }
        // A protected system broadcast: delivered to a not-exported receiver.
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        on = power.isPowerSaveMode
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}
