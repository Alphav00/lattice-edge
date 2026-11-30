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
import dev.lattice.edge.graph
import dev.lattice.edge.ui.MainActivity

/** Home-screen widget: shows whether the always-on service is on, and an Ask button that opens Chat. */
class LatticeWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val on = context.graph.settings.snapshot().serviceEnabled
        provideContent {
            Column(GlanceModifier.fillMaxSize().background(Color(0xFF1E2A3A)).padding(12.dp)) {
                val white = TextStyle(color = ColorProvider(Color.White))
                Text("Lattice Edge", style = white)
                Text(if (on) "Assistant: on" else "Assistant: off", style = white)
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
