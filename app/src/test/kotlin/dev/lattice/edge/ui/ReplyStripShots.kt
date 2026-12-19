package dev.lattice.edge.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import dev.lattice.edge.ime.ImeState
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ime.views.DrawerActions
import dev.lattice.edge.ime.views.KeyboardActions
import dev.lattice.edge.ime.views.KeyboardRoot
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import dev.lattice.edge.data.ThemeMode
import org.junit.Rule
import org.junit.Test

/** crunch-v9: the keyboard suggestion strip (Suggest, three chips, one action pill) in the four themes. */
class ReplyStripShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 1236, screenHeight = 2745, density = Density.XXHIGH, xdpi = 480, ydpi = 480),
        maxPercentDifference = 0.1,
    )

    private val actions = object : KeyboardActions {
        override fun onSwitchIme() {}
        override val showSwitchKey: Boolean = false
        override fun onRefine(a: RefineAction) {}
        override fun drawer(): DrawerActions = error("Snapshot preview only")
    }

    private fun state() = ImeState().apply {
        sensitive = false
        drawerOpen = false
        stripReady = true
        replyChips.addAll(listOf("Sounds good, see you at 7!", "Can we do 8 instead?", "On my way"))
        replyAction = "Add to calendar"
        replyActionPayload = "Dinner with Ann, 7 pm"
    }

    @Test fun strip_in_four_themes() {
        for ((name, mode) in listOf(
            "dark" to ThemeMode.INSTRUMENT_DARK, "light" to ThemeMode.INSTRUMENT_LIGHT,
            "hellscape" to ThemeMode.HELLSCAPE, "cold_occult" to ThemeMode.COLD_OCCULT,
        )) {
            paparazzi.snapshot("reply_strip_$name") {
                CompositionLocalProvider(LocalInspectionMode provides true) { LatticeEdgeTheme(mode) { KeyboardRoot(state(), actions) } }
            }
        }
    }
}
