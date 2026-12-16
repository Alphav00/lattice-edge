package dev.lattice.edge.widget
import dev.lattice.edge.ui.theme.ColdOccultPalette

import android.content.Context
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import android.content.res.Configuration
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.graph
import dev.lattice.edge.ui.MainActivity

/** Home-screen widget: shows whether the always-on service is on, and an Ask button that opens Chat. */
class LatticeWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val s = context.graph.settings.snapshot()
        val on = s.serviceEnabled
        val mode = s.themeMode.canonical()
        val hellscape = mode == ThemeMode.HELLSCAPE
        val coldOccult = mode == ThemeMode.COLD_OCCULT
        val dark = when (mode) {
            ThemeMode.INSTRUMENT_DARK, ThemeMode.AERO_2000, ThemeMode.HELLSCAPE, ThemeMode.COLD_OCCULT -> true
            ThemeMode.INSTRUMENT_LIGHT -> false
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        // Same palette as the app (docs/design-tokens.json): surface-container, on-surface, signal-local/signal-caution.
        val bg = when {
            coldOccult -> ColdOccultPalette.panel
            hellscape -> Color(0xFF241314)
            dark -> Color(0xFF1B1F27)
            else -> Color(0xFFE8ECF2)
        }
        val ink = when {
            coldOccult -> ColdOccultPalette.frost
            hellscape -> Color(0xFFF7EDE8)
            dark -> Color(0xFFEEF1F6)
            else -> Color(0xFF11141A)
        }
        val status = when {
            coldOccult && on -> ColdOccultPalette.local
            coldOccult -> ColdOccultPalette.caution
            hellscape && on -> Color(0xFFA3E635)
            hellscape -> Color(0xFFFFC857)
            on && dark -> Color(0xFF34D399)
            on -> Color(0xFF065F46)
            dark -> Color(0xFFFBBF24)
            else -> Color(0xFF92400E)
        }
        provideContent {
            Column(GlanceModifier.fillMaxSize().background(bg).padding(12.dp)) {
                Text("Lattice Edge", style = TextStyle(color = ColorProvider(ink)))
                Text(if (on) "Assistant: on" else "Assistant: standby", style = TextStyle(color = ColorProvider(status)))
                Button("Ask", actionStartActivity<MainActivity>())
            }
        }
    }

    companion object {
        suspend fun refresh(context: Context) = runCatching { LatticeWidget().updateAll(context) }
    }
}

class LatticeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = LatticeWidget()
}
