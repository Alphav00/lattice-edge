package dev.lattice.edge.ime.views

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.MacroOrder
import dev.lattice.edge.ui.theme.ChipShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.LocalControlStyle
import dev.lattice.edge.ui.theme.LocalExtendedColors

/**
 * Shared macro tile for the keyboard pad and the drawer grid: a code line over a label line,
 * ripple and pressed feedback, active border and container, and a composition-order badge when
 * several macros are active. Tap toggles; the caller owns the state and the tile height.
 * The badge is a square in the tile's row, to the right of the text, so it never covers the text.
 * Horus themes draw the badge as a filled square; the other themes draw a bare digit.
 */
@Composable
fun MacroButton(
    macro: Macro,
    active: Set<Macro>,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val style = LocalControlStyle.current
    val ext = LocalExtendedColors.current
    val on = macro in active
    val (code, label) = macro.gridMeta()
    val position = MacroOrder.positionOf(active, macro)
    val showOrder = on && position != null && active.size > 1
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val container = when {
        on && pressed -> ext.tileOn.copy(alpha = 0.85f)
        on -> ext.tileOn
        pressed && style.outlined -> ext.primaryTint
        pressed -> cs.primary.copy(alpha = 0.25f).compositeOver(cs.surfaceContainerHigh)
        else -> cs.surfaceContainerHigh
    }
    val borderWidth = if (on && !style.outlined) 2.dp else 1.dp
    val borderColor = when {
        style.outlined -> cs.outline
        on -> ext.onTileOn.copy(alpha = 0.6f)
        else -> cs.outlineVariant
    }
    val description = MacroOrder.describe(code, label, on, position, active.size)
    Row(
        modifier
            .clip(ChipShape)
            .background(container)
            .border(borderWidth, borderColor, ChipShape)
            .toggleable(
                value = on,
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Switch,
                onValueChange = { onToggle() },
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Decorative: the tile's merged semantics already carry MacroOrder.describe(...).
        Icon(
            macro.glyph,
            contentDescription = null,
            tint = if (on) ext.onTileOn else cs.onSurfaceVariant,
            modifier = Modifier.padding(end = 6.dp).size(16.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(
                code,
                style = CodeStyle,
                color = if (on) ext.onTileOn else ext.tileCode,
                fontSize = 12.sp,
                lineHeight = if (style.outlined) 16.sp else TextUnit.Unspecified,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                label,
                color = if (on) ext.onTileOn else cs.onSurface,
                fontSize = 11.sp,
                lineHeight = if (style.outlined) 14.sp else TextUnit.Unspecified,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showOrder) {
            if (style.outlined) {
                Box(
                    Modifier.padding(start = 4.dp).defaultMinSize(16.dp, 16.dp).background(ext.tileBadge),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$position",
                        style = CodeStyle,
                        color = ext.onTileBadge,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                // Same digit as before the badge moved into the row: bare, 10sp, tile text colour.
                Text(
                    "$position",
                    color = ext.onTileOn,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}
