package dev.lattice.edge.widget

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
        val dark = when (s.themeMode) {
            ThemeMode.OBSIDIAN, ThemeMode.HORUS_DARK -> true
            ThemeMode.PLAZA, ThemeMode.HORUS -> false
            ThemeMode.SYSTEM -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        // Same palette as the app (docs/design-tokens.json): surface-container, on-surface, secondary/warning.
        val bg = if (dark) Color(0xFF1D2027) else Color(0xFFE3EEFF)
        val ink = if (dark) Color(0xFFE0E2EB) else Color(0xFF121C2B)
        val status = if (on) (if (dark) Color(0xFF00E676) else Color(0xFF008744)) else (if (dark) Color(0xFFFFC107) else Color(0xFF825500))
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
