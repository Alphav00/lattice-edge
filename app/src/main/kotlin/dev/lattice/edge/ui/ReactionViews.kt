package dev.lattice.edge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.memory.ReactionEffect
import dev.lattice.edge.ui.memory.MemoryButton

/** The first-use question for one emoji, raised by a tap in the react row. */
data class ReactionAsk(
    /** Normalised emoji (EmojiKey.normalize). */
    val key: String,
    /** The reply it was added to (Retry re-sends the user turn before it). */
    val messageId: Long,
    val saving: Boolean = false,
    val error: String? = null,
    /** The reply text as it was when Chi tapped, for a Pin or Propose memory chosen in the sheet. */
    val replyText: String? = null,
)

/** Reactions in Chat; null hides the react control (screenshots and previews). */
data class ChatReactionsUi(
    /** Reactions by message id, oldest first. */
    val byMessage: Map<Long, List<String>> = emptyMap(),
    /** Emoji offered in the react row: the defaults, then lexicon entries by use. */
    val palette: List<String> = EmojiLexicon.DEFAULT_EMOJIS,
    val ask: ReactionAsk? = null,
    /** Adds [emoji] to the message, or removes it when it is there. */
    val onToggle: (messageId: Long, emoji: String) -> Unit = { _, _ -> },
    /** The react row was opened (the defaults are seeded on the first open). */
    val onRowOpened: () -> Unit = {},
    val onSaveMeaning: (ask: ReactionAsk, meaning: String, effect: ReactionEffect) -> Unit = { _, _, _ -> },
    val onSkipMeaning: (ask: ReactionAsk) -> Unit = {},
    /** Normalised keys whose lexicon effect is Retry: offered only on the newest reply, when nothing streams. */
    val retryKeys: Set<String> = emptySet(),
    /** A short note, such as why a Retry was not sent; shown briefly, then [onNoteShown]. */
    val note: String? = null,
    val onNoteShown: () -> Unit = {},
)

/** Header key next to Copy: a small face with a plus. Opens or closes the react row. */
@Composable
internal fun ReactButton(open: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ink = if (open) cs.primary else cs.onSurfaceVariant
    Box(
        Modifier.requiredSize(48.dp).clip(RectangleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (open) "Close reactions" else "React" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(16.dp)) {
            val w = size.width
            val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round)
            drawCircle(ink, radius = w * 0.36f, center = Offset(w * 0.4f, w * 0.6f), style = st)
            drawCircle(ink, radius = w * 0.045f, center = Offset(w * 0.28f, w * 0.52f))
            drawCircle(ink, radius = w * 0.045f, center = Offset(w * 0.52f, w * 0.52f))
            drawArc(
                ink, startAngle = 20f, sweepAngle = 140f, useCenter = false,
                topLeft = Offset(w * 0.22f, w * 0.48f), size = androidx.compose.ui.geometry.Size(w * 0.36f, w * 0.26f), style = st,
            )
            drawLine(ink, Offset(w * 0.86f, 0f), Offset(w * 0.86f, w * 0.3f), w * 0.09f, StrokeCap.Round)
            drawLine(ink, Offset(w * 0.71f, w * 0.15f), Offset(w, w * 0.15f), w * 0.09f, StrokeCap.Round)
        }
    }
}

/** One emoji key, 48dp. [selected] when the reply already has it. */
@Composable
private fun EmojiKeyCell(emoji: String, selected: Boolean, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(48.dp)
            .clip(RectangleShape)
            .background(if (selected) cs.secondaryContainer else cs.surfaceContainerHigh)
            .border(1.dp, if (selected) cs.primary else cs.outlineVariant, RectangleShape)
            .alpha(if (enabled) 1f else 0.38f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(emoji, fontSize = 22.sp)
    }
}

/**
 * The react row: [palette], then "+" for any other emoji. Tapping one adds it, or removes it when [current] has it.
 * A Retry or Explain emoji ([retryKeys]) is disabled, with [retryBlocked] as the reason, unless this reply already has it
 * (so it can still be removed).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReactionRow(
    palette: List<String>,
    current: List<String>,
    onPick: (String) -> Unit,
    retryKeys: Set<String> = emptySet(),
    retryBlocked: String? = null,
) {
    var picking by remember { mutableStateOf(false) }
    val currentKeys = remember(current) { current.map(EmojiKey::normalize).toSet() }
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        palette.forEach { e ->
            val on = EmojiKey.normalize(e) in currentKeys
            val blocked = retryBlocked != null && !on && EmojiKey.normalize(e) in retryKeys
            val label = when {
                blocked -> "$e unavailable. $retryBlocked"
                on -> "Remove reaction $e"
                else -> "React $e"
            }
            EmojiKeyCell(e, on, label, enabled = !blocked) { onPick(e) }
        }
        val cs = MaterialTheme.colorScheme
        Box(
            Modifier.size(48.dp).clip(RectangleShape)
                .border(1.dp, cs.outlineVariant, RectangleShape)
                .clickable(role = Role.Button) { picking = true }
                .semantics { contentDescription = "Other emoji" },
            contentAlignment = Alignment.Center,
        ) {
            Text("+", style = MaterialTheme.typography.titleLarge, color = cs.onSurfaceVariant)
        }
    }
    if (retryBlocked != null && palette.any { e -> EmojiKey.normalize(e) in retryKeys && EmojiKey.normalize(e) !in currentKeys }) {
        Text(
            retryBlocked,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, top = 4.dp),
        )
    }
    if (picking) {
        EmojiPickDialog(onDismiss = { picking = false }, onPick = { picking = false; onPick(it) })
    }
}

/** Reactions under a reply. Tap a chip to remove it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReactionChips(reactions: List<String>, onRemove: ((String) -> Unit)?) {
    if (reactions.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        reactions.forEach { e ->
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .then(
                        if (onRemove != null) {
                            Modifier.clickable(role = Role.Button, onClickLabel = "Remove") { onRemove(e) }
                        } else Modifier,
                    )
                    .semantics { contentDescription = "Reaction $e" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    e,
                    fontSize = 18.sp,
                    modifier = Modifier
                        .clip(RectangleShape)
                        .background(cs.surfaceContainerHigh)
                        .border(1.dp, cs.outlineVariant, RectangleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** Extra emoji offered by "+"; any other one can be typed or pasted with the system emoji keyboard. */
private val MORE_EMOJI = listOf(
    "\u2764\uFE0F", "\uD83D\uDE02", "\uD83D\uDD25", "\uD83E\uDD14", "\uD83D\uDC40", "\uD83C\uDF89",
    "\uD83D\uDE4F", "\uD83D\uDCAF", "\uD83D\uDE2C", "\uD83D\uDE34", "\uD83E\uDD2F", "\u2705",
)

/** "+" in the react row: a few common emoji, or any emoji typed with the system keyboard. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmojiPickDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val valid = EmojiKey.looksLikeEmoji(typed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("React with") },
        text = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MORE_EMOJI.forEach { e -> EmojiKeyCell(e, false, "React $e") { onPick(e) } }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    typed, { typed = it.take(32) }, Modifier.fillMaxWidth(),
                    label = { Text("Or type one emoji") },
                    singleLine = true,
                    isError = typed.isNotBlank() && !valid,
                    supportingText = { if (typed.isNotBlank() && !valid) Text("One emoji, no letters") },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(typed.trim()) }, enabled = valid) { Text("React") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Effect choice. Every effect runs since phase 2; one marked unavailable would show, disabled, as coming soon.
 * An entry that already holds a later-phase effect keeps it selected.
 */
@Composable
internal fun ReactionEffectPicker(selected: ReactionEffect, onSelect: (ReactionEffect) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup()) {
        ReactionEffect.entries.forEach { e ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .alpha(if (e.available) 1f else 0.5f)
                    .selectable(selected = e == selected, enabled = e.available, role = Role.RadioButton) { onSelect(e) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = e == selected, onClick = null, enabled = e.available)
                Spacer(Modifier.width(8.dp))
                Text(e.label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                if (!e.available) {
                    Spacer(Modifier.width(8.dp))
                    Text("coming soon", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * First use of an emoji with no lexicon entry: three suggested meanings, free text, an effect and
 * Skip. Skip (or dismissing the sheet) asks again next time, at most EmojiLexicon.MAX_ASKS times.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReactionMeaningSheet(
    ask: ReactionAsk,
    onSave: (meaning: String, effect: ReactionEffect) -> Unit,
    onSkip: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var meaning by remember(ask.key) { mutableStateOf("") }
    var effect by remember(ask.key) { mutableStateOf(ReactionEffect.SIGNAL) }
    val shown = EmojiKey.display(ask.key)
    ModalBottomSheet(
        onDismissRequest = onSkip,
        sheetState = state,
        containerColor = cs.surfaceContainerHigh,
        scrimColor = cs.scrim.copy(alpha = 0.56f),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Text("What does $shown mean?", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
            Spacer(Modifier.height(6.dp))
            Text(
                "Saved in Memory > Reactions, where you can change it. The model is told what it means when reactions are on in Settings.",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EmojiLexicon.suggestions(ask.key).forEach { s ->
                    MemoryButton(s, { meaning = s }, filled = meaning == s)
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                meaning, { meaning = it.take(EmojiLexicon.MEANING_MAX_CHARS) }, Modifier.fillMaxWidth(),
                label = { Text("Meaning") },
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            Text("When you use it", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            ReactionEffectPicker(effect) { effect = it }
            ask.error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
            Spacer(Modifier.height(16.dp))
            MemoryButton(
                if (ask.saving) "Saving" else "Save",
                { onSave(meaning.trim(), effect) },
                Modifier.fillMaxWidth(),
                filled = true,
                enabled = meaning.isNotBlank() && !ask.saving,
            )
            Spacer(Modifier.height(8.dp))
            MemoryButton("Skip", onSkip, Modifier.fillMaxWidth(), enabled = !ask.saving)
        }
    }
}
