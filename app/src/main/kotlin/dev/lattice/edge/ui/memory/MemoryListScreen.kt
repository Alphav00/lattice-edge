package dev.lattice.edge.ui.memory

import dev.lattice.edge.memory.EmojiLexicon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lattice.edge.data.memory.MemoryExpiry
import dev.lattice.edge.data.memory.memoryExpiryOf
import dev.lattice.edge.memory.MemoryCanonicalizer
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.theme.CodeStyle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * Memory list (board 1) and its empty state (1b). Rows show status only for exceptions; the
 * header sentence and compact five-node rail say the rest once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryListContent(
    records: List<MemoryRecord>,
    totalCount: Int,
    namespaces: List<String>,
    namespaceFilter: String?,
    removedCount: Int,
    loaded: Boolean,
    now: Instant,
    onBack: () -> Unit,
    onFilter: (String?) -> Unit,
    onOpen: (MemoryRecord) -> Unit,
    onAdd: () -> Unit,
    onDeleted: () -> Unit,
    onBackup: () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    /** Opens Memory > Reactions (the emoji lexicon); null hides the link. */
    onReactions: (() -> Unit)? = null,
    /** Opens Memory > Scratch pad; null hides the link. */
    onScratchPad: (() -> Unit)? = null,
    /** Opens Memory > Wiki; null hides the link. */
    onWiki: (() -> Unit)? = null,
    onSuggestions: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.surface,
        topBar = {
            MemoryTopBar("Memory", onBack) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    MemoryIconButton("More options", { menu = true }) { MemoryOverflowGlyph() }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (removedCount > 0) "Deleted ($removedCount)" else "Deleted") },
                            onClick = { menu = false; onDeleted() },
                        )
                        DropdownMenuItem(text = { Text("Back up and restore") }, onClick = { menu = false; onBackup() })
                        if (onReactions != null) {
                            DropdownMenuItem(text = { Text("Reactions") }, onClick = { menu = false; onReactions() })
                        }
                        if (onScratchPad != null) {
                            DropdownMenuItem(text = { Text("Scratch pad") }, onClick = { menu = false; onScratchPad() })
                        }
                        if (onWiki != null) {
                            DropdownMenuItem(text = { Text("Wiki") }, onClick = { menu = false; onWiki() })
                        }
                    }
                }
            }
        },
        bottomBar = {
            // FAB-style "New memory" bar; it sits above the navigation bar.
            Box(Modifier.fillMaxWidth().background(cs.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                MemoryButton("New memory", onAdd, Modifier.fillMaxWidth(), filled = true)
            }
        },
        snackbarHost = snackbarHost,
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = inner.calculateTopPadding(),
                bottom = inner.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") { MemoryListHeader(totalCount, loaded) }
            if (onReactions != null) {
                item(key = "reactions-link") { MemoryLinkRow("Reactions: what each emoji means", onReactions) }
            }
            if (onScratchPad != null) {
                item(key = "scratch-link") { MemoryLinkRow("Scratch pad: notes the assistant and you jotted down", onScratchPad) }
            }
            if (onSuggestions != null) {
                item(key = "suggest-link") { MemoryLinkRow("Suggestions: facts noticed while you chatted, waiting for your OK", onSuggestions) }
            }
            if (onWiki != null) {
                item(key = "wiki-link") { MemoryLinkRow("Wiki: your pages", onWiki) }
            }
            if (namespaces.size > 1) {
                item(key = "chips") {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = namespaceFilter == null,
                            onClick = { onFilter(null) },
                            label = { Text("All") },
                        )
                        namespaces.forEach { ns ->
                            FilterChip(
                                selected = namespaceFilter == ns,
                                onClick = { onFilter(if (namespaceFilter == ns) null else ns) },
                                label = { Text(ns, style = CodeStyle) },
                            )
                        }
                    }
                }
            }
            if (loaded && totalCount == 0) {
                item(key = "empty") { MemoryEmptyState() }
            }
            items(records, key = { it.recordId }) { rec ->
                MemoryLedgerRow(rec, now, onClick = { onOpen(rec) })
            }
            if (removedCount > 0) {
                item(key = "deleted-link") {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onDeleted).padding(horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            if (removedCount == 1) "1 deleted or expired memory" else "$removedCount deleted or expired memories",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                        )
                    }
                }
            }
        }
    }
}

/** Header sentence plus the compact five-node rail (re-review N1). */
@Composable
private fun MemoryListHeader(total: Int, loaded: Boolean) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        val sentence = when {
            !loaded -> "Loading memories"
            total == 0 -> "No memories yet."
            total == 1 -> "1 memory. It passed all five checks when it was saved."
            else -> "$total memories. Each passed all five checks when it was saved."
        }
        Text(sentence, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
        Spacer(Modifier.height(4.dp))
        // No always-green check rail here: it only means something live in the editor (MM2-13).
        Text(MemoryKeptCopy, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}

@Composable
private fun MemoryEmptyState() {
    Panel {
        Text("Nothing remembered yet", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        Text(
            // The header already says where memories live, and "New memory" below is the one way to add (MM2-12).
            "Add one with New memory below: a preference or a fact you want kept. Each one passes five checks before it is saved.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Short one-line preview of a value for a list row. */
internal fun previewOf(value: JsonElement): String =
    // A plain text value reads as text, not as a JSON string in quotes (MM2-25).
    when {
        value is JsonPrimitive && value.isString -> value.content
        // A flat object reads as "family: JetBrains Mono, size: 14".
        value is JsonObject && value.values.all { it is JsonPrimitive } ->
            value.entries.joinToString(", ") { (k, v) -> "$k: ${(v as JsonPrimitive).content}" }
        else -> MemoryCanonicalizer.canonicalJsonString(value)
    }.let { if (it.length > 80) it.take(79) + "…" else it }

/** Row preview for [rec]: a lexicon entry shows its meaning (AUD-016); anything else shows its JSON. */
internal fun previewOf(rec: MemoryRecord): String =
    EmojiLexicon.entryOf(rec)?.meaning?.takeIf { it.isNotBlank() } ?: previewOf(rec.value)

/** Exception status for a list row, or null when the row needs none. */
internal fun rowException(rec: MemoryRecord, now: Instant): Pair<MemoryMark, String>? =
    when (val exp = memoryExpiryOf(rec, now)) {
        is MemoryExpiry.Expired -> MemoryMark.WARNING to "Expired"
        is MemoryExpiry.Expires ->
            if (isExpiringSoon(exp.at, now)) MemoryMark.WARNING to "Expires ${relativeTime(exp.at, now)}" else null
        MemoryExpiry.Never -> null
    }

/** One ledger row: key, namespace, value preview and, only when needed, a status. Wraps at large text. */
@Composable
private fun MemoryLedgerRow(rec: MemoryRecord, now: Instant, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val exception = rowException(rec, now)
    val updated = relativeTime(parseIso(rec.updatedAt), now)
    val description = buildString {
        append(rec.key); append(", in "); append(rec.namespace); append(". Changed "); append(updated); append('.')
        exception?.let { append(' '); append(it.second); append('.') }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(panelColor(), RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(rec.key, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(previewOf(rec), style = CodeStyle, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        val large = memoryLargeText()
        if (large) {
            Text(rec.namespace, style = CodeStyle, color = cs.onSurfaceVariant)
            Text(updated, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            exception?.let { Spacer(Modifier.height(4.dp)); MemoryStatusPill(it.first, it.second) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(rec.namespace, style = CodeStyle, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(10.dp))
                Text(updated, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1)
                exception?.let {
                    Spacer(Modifier.width(10.dp))
                    MemoryStatusPill(it.first, it.second)
                }
            }
        }
    }
}

/** A text link row to another Memory screen, at least 48dp tall. */
@Composable
private fun MemoryLinkRow(text: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        // F-13: a chevron as well as the colour, so the row reads as a link without relying on blue.
        Text("$text  ›", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}
