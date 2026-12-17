package dev.lattice.edge.assist

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.graph
import dev.lattice.edge.overlay.ScreenAsk
import dev.lattice.edge.screen.ScreenPicture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import dev.lattice.edge.ui.MainActivity
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.launch

/**
 * The panel the assist gesture opens (#152): what HexCore saw on the screen (status only, never the text),
 * a question box, the answer, and Open in Chat. The screen goes with the question only; the turn lands in the
 * main chat like any other, and a screen turn stays on-device unless the app's own cloud rule allowed it.
 */
class HexCoreAssistActivity : ComponentActivity() {
    private var ask by mutableStateOf(ScreenAsk(null, null))

    /** The screenshot's description for the current [ask], started as soon as the panel has it. */
    private var picture: Deferred<String?>? = null
    private var pictureStatus by mutableStateOf<String?>(null)

    private fun use(next: ScreenAsk) {
        ask = next
        picture?.cancel()
        picture = if (next.pictureAllowed) graph.appScope.async { describe() } else null.also { AssistHandoff.takePicture()?.recycle() }
    }

    /**
     * Waits briefly for the gesture's screenshot, then has Gemini Nano describe it on the phone. Null when
     * there is no screenshot ("Use screenshot" off), Nano is not available, or it fails. The bitmap is
     * dropped after the call; only the description's length is logged.
     */
    private suspend fun describe(): String? {
        pictureStatus = "Reading the picture of the screen…"
        var bitmap = AssistHandoff.takePicture()
        var waited = 0L
        while (bitmap == null && waited < PICTURE_WAIT_MS) {
            delay(100); waited += 100
            bitmap = AssistHandoff.takePicture()
        }
        if (bitmap == null) {
            pictureStatus = "Text only: turn on \"Use screenshot\" in the assistant settings to add pictures."
            return null
        }
        val text = try {
            withTimeoutOrNull(ScreenPicture.DESCRIBE_TIMEOUT_MS) {
                graph.nano.describeImage(bitmap, ScreenPicture.PROMPT, ScreenPicture.MAX_TOKENS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
        val clean = ScreenPicture.clean(text)
        pictureStatus = if (clean != null) "Text and picture of the screen. On-device only." else "Text only: Gemini Nano could not read the picture."
        graph.debugLog.add("assist", detail = "picture ${if (clean != null) "chars=${clean.length}" else "none"}")
        return clean
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AssistHandoff.take()?.let { use(it) }
        setContent {
            val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
            LatticeEdgeTheme(s.themeMode) { Panel() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A second gesture while the panel is open brings that screen instead.
        AssistHandoff.take()?.let { use(it) }
    }

    @androidx.compose.runtime.Composable
    private fun Panel() {
        var question by remember { mutableStateOf("") }
        var answer by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("HexCore", style = MaterialTheme.typography.titleMedium)
                Text(ask.status ?: "No screen attached.", style = MaterialTheme.typography.bodySmall)
                pictureStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(
                    value = question, onValueChange = { question = it }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), placeholder = { Text("Ask about this screen") },
                )
                answer?.let {
                    Text(it, Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(if (busy) "Thinking" else "Ask", onClick = {
                        val q = question.trim()
                        if (q.isEmpty() || busy) return@PillButton
                        busy = true
                        val textBlocks = ask.blocks
                        val pending = picture
                        // App scope: the turn finishes (and lands in Chat) even if the panel is closed first.
                        graph.appScope.launch {
                            // A described picture joins the screen text; the turn then stays on the phone.
                            val described = pending?.let { withTimeoutOrNull(ScreenPicture.DESCRIBE_TIMEOUT_MS) { runCatching { it.await() }.getOrNull() } }
                            val blocks = described?.let { ScreenPicture.withPicture(textBlocks, null, it) } ?: textBlocks
                            val reply = runCatching {
                                graph.speech.sendSpoken(graph.chat.streaming, always = true) { graph.chat.send(q, screen = blocks) }
                            }.getOrNull()
                            // content, not text: an error row keeps its message there.
                            answer = reply?.content?.takeIf { it.isNotBlank() } ?: "Could not answer."
                            busy = false
                        }
                    }, filled = true, enabled = !busy && question.isNotBlank())
                    PillButton("Open in Chat", onClick = {
                        startActivity(Intent(this@HexCoreAssistActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    })
                    PillButton("Close", onClick = { graph.speech.stopAll(); finish() })
                }
            }
        }
    }

    private companion object {
        /** How long the panel waits for the gesture's screenshot after it opens. */
        const val PICTURE_WAIT_MS = 1_500L
    }
}
