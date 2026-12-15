package dev.lattice.edge.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.markdown.Align
import dev.lattice.edge.markdown.Block
import dev.lattice.edge.markdown.Markdown
import dev.lattice.edge.markdown.Span
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

/** Replies longer than this are shown as plain text; the parser is never run on them. */
private const val MAX_PARSE_CHARS = 64 * 1024

/** A single code line longer than this makes the block wrap instead of scroll sideways. */
/** F-15: a code line longer than this wraps instead of running off the bubble edge. */
private const val MAX_SCROLL_LINE = 100

private val LocalLinkOpener = staticCompositionLocalOf<(String) -> Unit> { {} }

private class Parsed(val prefix: String, val blocks: List<Block>)

/**
 * Renders an assistant reply as markdown. A finished message is parsed once per [source]. A
 * [live] (streaming) message is parsed off the main thread, see [LiveBlocks]. Copy and Save keep using the original [source]; nothing here changes it.
 * Tapping a link opens a confirmation dialog first.
 */
@Composable
fun MarkdownContent(
    source: String, color: Color, bodyStyle: TextStyle, modifier: Modifier = Modifier, live: Boolean = false,
) {
    var pending by remember { mutableStateOf<String?>(null) }
    val open = remember { { u: String -> pending = u } }
    CompositionLocalProvider(LocalLinkOpener provides open) {
        when {
            source.length > MAX_PARSE_CHARS -> Text(source, style = bodyStyle, color = color, modifier = modifier)
            !live -> {
                val blocks = remember(source) { Markdown.parse(source) }
                BlockList(blocks, color, bodyStyle, modifier)
            }
            else -> LiveBlocks(source, color, bodyStyle, modifier)
        }
    }
    pending?.let { LinkConfirmDialog(it) { pending = null } }
}

/**
 * Streaming view. A background loop parses the complete lines that have arrived, at most about
 * twenty times a second and only the newest text (older text is dropped, so parses never queue).
 * Whatever arrived after the parsed prefix is merged into the last block as plain text, so one
 * block list is always shown, nothing is missing or repeated, and the first frame is plain text.
 */
@Composable
private fun LiveBlocks(source: String, color: Color, bodyStyle: TextStyle, modifier: Modifier) {
    val latest by rememberUpdatedState(source)
    val parsed by produceState<Parsed?>(null) {
        snapshotFlow { latest }.conflate().collect { s ->
            val prefix = s.substring(0, Markdown.stableLength(s))
            if (prefix != value?.prefix) {
                value = withContext(Dispatchers.Default) { Parsed(prefix, Markdown.parse(prefix)) }
                delay(50)
            }
        }
    }
    val p = parsed?.takeIf { source.startsWith(it.prefix) }
    val blocks = remember(p, source) {
        Markdown.withPlainTail(p?.blocks ?: emptyList(), source.substring(p?.prefix?.length ?: 0))
    }
    BlockList(blocks, color, bodyStyle, modifier)
}

/** Shows the full address as plain text with the host in bold; Open hands it to the platform. */
@Composable
private fun LinkConfirmDialog(url: String, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val shown = remember(url) {
        val hostStart = url.indexOf("://") + 3
        var hostEnd = hostStart
        while (hostEnd < url.length && url[hostEnd] != '/' && url[hostEnd] != '?' && url[hostEnd] != '#') hostEnd++
        buildAnnotatedString {
            append(url.substring(0, hostStart))
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(url.substring(hostStart, hostEnd)) }
            append(url.substring(hostEnd))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open this link?") },
        text = { Text(shown) },
        confirmButton = {
            TextButton(onClick = {
                try {
                    uriHandler.openUri(url)
                } catch (e: IllegalArgumentException) {
                    // Compose throws this when no app handles the link; say so instead of doing nothing.
                    Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Couldn't open this link", Toast.LENGTH_SHORT).show()
                }
                onDismiss()
            }) { Text("Open") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BlockList(blocks: List<Block>, color: Color, bodyStyle: TextStyle, modifier: Modifier = Modifier) {
    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) {
                val tight = block is Block.ListItem && blocks[index - 1] is Block.ListItem
                Spacer(Modifier.height(if (tight) 3.dp else 8.dp))
            }
            BlockView(block, color, bodyStyle)
        }
    }
}

@Composable
private fun BlockView(block: Block, color: Color, bodyStyle: TextStyle) {
    val cs = MaterialTheme.colorScheme
    when (block) {
        is Block.Paragraph -> Text(inlineText(block.spans), style = bodyStyle, color = color)
        is Block.Heading -> {
            val base = when (block.level) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            }
            Text(
                inlineText(block.spans),
                style = base.copy(lineHeight = (base.fontSize.value + 6).sp),
                color = color,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        is Block.ListItem -> Row(Modifier.padding(start = (16 * block.depth).dp)) {
            Text(
                if (block.number != null) "${block.number}." else "•",
                style = bodyStyle, color = cs.onSurfaceVariant,
                modifier = Modifier.widthIn(min = 22.dp).padding(end = 6.dp),
            )
            Text(inlineText(block.spans), style = bodyStyle, color = color, modifier = Modifier.weight(1f))
        }
        is Block.Quote -> {
            val bar = cs.outline
            BlockList(
                block.blocks, cs.onSurfaceVariant, bodyStyle,
                Modifier
                    .fillMaxWidth()
                    .drawBehind { drawRect(bar, size = Size(3.dp.toPx(), size.height)) }
                    .padding(start = 12.dp),
            )
        }
        is Block.CodeBlock -> {
            val wrap = remember(block.text) { block.text.lineSequence().any { it.length > MAX_SCROLL_LINE } }
            val scroll = rememberScrollState()
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RectangleShape)
                    .background(cs.surfaceContainer)
                    .then(if (wrap) Modifier else Modifier.horizontalScroll(scroll))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
            Text(
                block.text,
                style = CodeStyle.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = cs.onSurface,
                softWrap = wrap,
            )
            }
        }
        is Block.Table -> TableView(block, color, bodyStyle)
        is Block.Chart -> ChartView(block.spec)
        Block.Rule -> Box(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(cs.outlineVariant),
        )
    }
}

/** Width of a column in dp from its longest cell text: wide enough to read, capped so a long cell wraps. */
internal fun tableColumnWidthDp(longestChars: Int): Int = longestChars.coerceIn(3, 28) * 8 + 20

/**
 * A pipe table in a sideways-scrolling grid with a hairline border and a shaded header. Column
 * widths come from the longest cell, so every row lines up. "Copy CSV" puts the table on the
 * clipboard; nothing else changes, Copy on the message still copies the original markdown.
 */
@Composable
private fun TableView(t: Block.Table, color: Color, bodyStyle: TextStyle) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val widths = remember(t) {
        t.header.indices.map { c ->
            val longest = (listOf(t.header[c]) + t.rows.map { it[c] }).maxOf { cell -> cell.sumOf { it.text.length } }
            tableColumnWidthDp(longest)
        }
    }
    val cellStyle = bodyStyle.copy(fontSize = 14.sp, lineHeight = 19.sp)
    Column {
        Column(Modifier.fillMaxWidth().border(1.dp, cs.outlineVariant).horizontalScroll(rememberScrollState()).width(IntrinsicSize.Max)) {
            @Composable
            fun RowOf(cells: List<List<Span>>, header: Boolean) {
                Row(if (header) Modifier.background(cs.surfaceContainerHigh) else Modifier) {
                    cells.forEachIndexed { c, spans ->
                        Text(
                            inlineText(spans),
                            style = if (header) cellStyle.copy(fontWeight = FontWeight.Bold) else cellStyle,
                            color = color,
                            textAlign = when (t.align[c]) { Align.CENTER -> TextAlign.Center; Align.END -> TextAlign.End; else -> TextAlign.Start },
                            modifier = Modifier.width(widths[c].dp).padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            RowOf(t.header, header = true)
            t.rows.forEach { row ->
                Box(Modifier.fillMaxWidth().height(1.dp).background(cs.outlineVariant))
                RowOf(row, header = false)
            }
        }
        TextButton(onClick = {
            clipboard.setText(AnnotatedString(t.toCsv()))
            Toast.makeText(context, "Table copied as CSV", Toast.LENGTH_SHORT).show()
        }) { Text("Copy CSV", style = MaterialTheme.typography.labelMedium) }
    }
}

private fun isWebUrl(u: String) = u.startsWith("https://", ignoreCase = true) || u.startsWith("http://", ignoreCase = true)

@Composable
private fun inlineText(spans: List<Span>): AnnotatedString {
    val cs = MaterialTheme.colorScheme
    val link = cs.primary
    // Dark assistant cards are surfaceContainerLow (or Aero glass), so inline code goes darker there.
    val codeBg = if (LocalInstrumentColors.current.dark) cs.surfaceContainerLowest else cs.surfaceContainerHigh
    val onLink = LocalLinkOpener.current
    return remember(spans, link, codeBg, onLink) {
        buildAnnotatedString {
            for (s in spans) {
                val style = SpanStyle(
                    fontWeight = if (s.bold) FontWeight.Bold else null,
                    fontStyle = if (s.italic) FontStyle.Italic else null,
                    textDecoration = if (s.strike) TextDecoration.LineThrough else null,
                    fontFamily = if (s.code) CodeStyle.fontFamily else null,
                    fontSize = if (s.code) 13.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                    background = if (s.code) codeBg else Color.Unspecified,
                )
                val url = s.url?.takeIf(::isWebUrl)
                if (url != null) {
                    val styles = TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline))
                    val listener = LinkInteractionListener { l -> (l as? LinkAnnotation.Url)?.let { onLink(it.url) } }
                    withLink(LinkAnnotation.Url(url, styles, listener)) { withStyle(style) { append(s.text) } }
                } else {
                    withStyle(style) { append(s.text) }
                }
            }
        }
    }
}
