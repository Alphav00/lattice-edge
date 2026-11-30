package dev.lattice.edge.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.lattice.edge.graph
import dev.lattice.edge.ui.MainActivity
import kotlinx.coroutines.launch

/** Quick Settings tile that toggles the assistant service. */
class AssistantTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render(AssistantService.running.value)
    }

    override fun onClick() {
        super.onClick()
        val turnOn = !AssistantService.running.value
        applicationContext.graph.appScope.launch { applicationContext.graph.settings.setServiceEnabled(turnOn) }
        if (!turnOn) {
            AssistantService.stop(this)
            render(false)
            return
        }
        try {
            AssistantService.start(this)
            render(true)
        } catch (e: Exception) {
            openAppToStart()
        }
    }

    private fun openAppToStart() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_START_SERVICE, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 20, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(on: Boolean) {
        qsTile?.apply {
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
