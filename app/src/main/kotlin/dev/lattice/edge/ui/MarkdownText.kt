package dev.lattice.edge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.markdown.Block
import dev.lattice.edge.markdown.Markdown
import dev.lattice.edge.markdown.Span
import dev.lattice.edge.ui.theme.CodeStyle

/**
 * Renders an assistant reply as markdown. The parse is remembered per [source], so only the
 * message whose text changed (the streaming one) is re-parsed. Copy and Save keep using the
 * original [source]; nothing here changes the stored text.
 */
@Composable
fun MarkdownContent(source: String, color: Color, bodyStyle: TextStyle, modifier: Modifier = Modifier) {
    val blocks = remember(source) { Markdown.parse(source) }
    BlockList(blocks, color, bodyStyle, modifier)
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
        is Block.CodeBlock -> Box(
            Modifier
                .fillMaxWidth()
                .clip(RectangleShape)
                .background(cs.surfaceContainer)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                block.text,
                style = CodeStyle.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = cs.onSurface,
                softWrap = false,
            )
        }
        Block.Rule -> Box(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(cs.outlineVariant),
        )
    }
}

private fun isWebUrl(u: String) = u.startsWith("https://", ignoreCase = true) || u.startsWith("http://", ignoreCase = true)

@Composable
private fun inlineText(spans: List<Span>): AnnotatedString {
    val cs = MaterialTheme.colorScheme
    val link = cs.primary
    val codeBg = cs.surfaceContainerHigh
    return remember(spans, link, codeBg) {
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
                    withLink(LinkAnnotation.Url(url, styles)) { withStyle(style) { append(s.text) } }
                } else {
                    withStyle(style) { append(s.text) }
                }
            }
        }
    }
}
