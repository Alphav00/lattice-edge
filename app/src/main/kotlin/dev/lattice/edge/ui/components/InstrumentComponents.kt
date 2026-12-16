package dev.lattice.edge.ui.components
import dev.lattice.edge.ui.theme.ColdOccultLabelStyle
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.ColdOccultValueStyle
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.InstrumentMotion
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LocalInstrumentColors
import dev.lattice.edge.ui.theme.moodRing
import dev.lattice.edge.ui.theme.pressFeedback
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ============================================================================
// 1. INSTRUMENT TRAYS
// ============================================================================

/**
 * Docked tactile bottom tray with drag-pill handle, optional live [mood] ring,
 * and edge-to-edge navigation bar + IME inset handling.
 */
@Composable
fun InstrumentTray(
    modifier: Modifier = Modifier,
    title: String? = null,
    celTitle: Boolean = false,
    mood: InstrumentMood? = null,
    moodActive: Boolean = true,
    onDismiss: (() -> Unit)? = null,
    headerTrailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val trayShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
    val borderMod = if (mood != null) {
        Modifier.moodRing(mood = mood, shape = trayShape, active = moodActive, strokeWidth = 2.dp)
    } else {
        Modifier.border(1.dp, cs.outlineVariant, trayShape)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(trayShape)
            .background(cs.surfaceContainerHigh, trayShape)
            .then(borderMod)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
    ) {
        // Tactile handle bar (tappable to dismiss when onDismiss is provided)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onDismiss != null) {
                        val interaction = remember { MutableInteractionSource() }
                        Modifier
                            .heightIn(min = InstrumentSpacing.minTouchTarget)
                            .pressFeedback(interaction)
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = "Dismiss tray",
                                onClick = onDismiss,
                            )
                    } else {
                        Modifier.padding(vertical = InstrumentSpacing.xs)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(cs.outline.copy(alpha = 0.65f)),
            )
        }

        if (title != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = InstrumentSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (celTitle) {
                    CelDisplayText(
                        text = title,
                        preset = CelTextPreset.IMPACT,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                headerTrailing()
            }
        }

        content()
    }
}

// ============================================================================
// 2. SLIDING MECHANISMS (CALIBRATED SLIDER + SLIDE-TO-CONFIRM RAIL)
// ============================================================================

/**
 * Calibrated instrument slider with tabular numeric readout and detent haptics.
 */
@Composable
fun InstrumentSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    valueText: (Float) -> String = { "${(it * 100).roundToInt()}%" },
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val haptics = LocalHapticFeedback.current
    var lastDetent by remember { mutableIntStateOf(-1) }
    val handleChange: (Float) -> Unit = { next ->
        if (steps > 0) {
            val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
            val detent = (((next - valueRange.start) / span) * (steps + 1)).roundToInt()
            if (detent != lastDetent) {
                lastDetent = detent
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
        }
        onValueChange(next)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (cold) label.uppercase() else label,
                style = if (cold) ColdOccultLabelStyle else MaterialTheme.typography.labelLarge,
                color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
            )
            Text(
                text = valueText(value),
                style = if (cold) ColdOccultValueStyle else MaterialTheme.typography.labelMedium,
                color = if (cold) ColdOccultPalette.goldPale else cs.primary,
            )
        }
        Spacer(Modifier.height(InstrumentSpacing.xs))
        if (cold) {
            ColdOccultSlider(
                value = value,
                onValueChange = handleChange,
                onValueChangeFinished = onValueChangeFinished,
                valueRange = valueRange,
                steps = steps,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Slider(
                value = value,
                onValueChange = handleChange,
                onValueChangeFinished = onValueChangeFinished,
                valueRange = valueRange,
                steps = steps,
                enabled = enabled,
                colors = SliderDefaults.colors(
                    thumbColor = cs.primary,
                    activeTrackColor = cs.primary,
                    inactiveTrackColor = cs.surfaceContainerHighest,
                    activeTickColor = cs.onPrimary,
                    inactiveTickColor = cs.outline,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = InstrumentSpacing.minTouchTarget),
            )
        }
    }
}

/** Fraction of the rail the thumb must travel before release counts as a confirm. */
internal const val SLIDE_CONFIRM_FRACTION = 0.82f

/** True when a thumb released at [offsetPx] on a rail with [maxDragPx] of travel confirms. */
internal fun slideReachedConfirm(offsetPx: Float, maxDragPx: Float): Boolean =
    maxDragPx > 0f && offsetPx >= maxDragPx * SLIDE_CONFIRM_FRACTION

/**
 * Mechanical slide-to-confirm rail with spring return ([InstrumentMotion.spatialFast], a snap under
 * reduced motion) and haptic detent confirmation. Only a full slide confirms: a tap on the rail does
 * nothing. Accessibility services (TalkBack, Switch Access) get a semantics-only click action instead.
 * [danger] paints the thumb in the error colours and puts the rail in [InstrumentMood.FAULT].
 */
@Composable
fun InstrumentSlideAction(
    label: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    mood: InstrumentMood = InstrumentMood.FOCUSED,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val thumbSize = InstrumentSpacing.minTouchTarget
    val thumbPx = with(density) { thumbSize.toPx() }
    var trackWidthPx by remember { mutableIntStateOf(0) }
    val offsetX = remember { Animatable(0f) }
    // Raw travel (negative before the rail is measured) decides confirms; the clamped value only
    // bounds the drag and the progress fraction.
    val travelPx = trackWidthPx - thumbPx
    val maxDragPx = travelPx.coerceAtLeast(1f)
    val progress = (offsetX.value / maxDragPx).coerceIn(0f, 1f)
    val railShape = MaterialTheme.shapes.large
    val railMood = if (danger) InstrumentMood.FAULT else mood
    val thumbColor = when {
        !enabled -> cs.surfaceContainerHighest
        danger -> cs.error
        else -> cs.primary
    }
    val glyphColor = when {
        !enabled -> cs.onSurfaceVariant
        danger -> cs.onError
        else -> cs.onPrimary
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(thumbSize + 8.dp)
            .clip(railShape)
            .background(cs.surfaceContainerLowest, railShape)
            .moodRing(mood = railMood, shape = railShape, active = enabled && progress > 0.05f, strokeWidth = 2.dp)
            .border(1.dp, cs.outlineVariant, railShape)
            // Semantics only, no clickable: accessibility services can trigger the action, touches cannot.
            // clearAndSetSemantics makes the rail one TalkBack stop and hides the label Text and thumb.
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                stateDescription = "Slide right to confirm, or double-tap with TalkBack"
                if (enabled) {
                    onClick(label = label) {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onConfirm()
                        true
                    }
                } else {
                    disabled()
                }
            }
            .onSizeChanged { trackWidthPx = it.width }
            .padding(4.dp),
    ) {
        // Center prompt label fades as thumb slides across
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant.copy(alpha = (1f - progress * 0.85f).coerceIn(0.15f, 1f)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center),
        )

        // Draggable tactile thumb; the rail carries the semantics, so the glyph is hidden from TalkBack.
        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .size(thumbSize)
                .clip(MaterialTheme.shapes.medium)
                .background(thumbColor, MaterialTheme.shapes.medium)
                .clearAndSetSemantics {}
                .draggable(
                    orientation = Orientation.Horizontal,
                    enabled = enabled,
                    state = rememberDraggableState { delta ->
                        scope.launch {
                            val next = (offsetX.value + delta).coerceIn(0f, maxDragPx)
                            offsetX.snapTo(next)
                        }
                    },
                    onDragStopped = {
                        scope.launch {
                            if (slideReachedConfirm(offsetX.value, travelPx)) {
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                onConfirm()
                            } else {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                            if (reducedMotion) {
                                offsetX.snapTo(0f)
                            } else {
                                offsetX.animateTo(0f, InstrumentMotion.spatialFast())
                            }
                        }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = ">>>",
                style = MaterialTheme.typography.labelSmall,
                color = glyphColor,
            )
        }
    }
}

// ============================================================================
// 3. DROP-DOWN MENUS
// ============================================================================

/**
 * Tactile Instrument drop-down selector with 48dp touch targets, crisp outline,
 * selected-state indicator, and haptic selection feedback.
 */
@Composable
fun <T> InstrumentDropdownMenu(
    label: String,
    options: List<T>,
    selected: T,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var expanded by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(bottom = InstrumentSpacing.xs),
        )
        Box(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = InstrumentSpacing.minTouchTarget)
                    .clip(MaterialTheme.shapes.small)
                    .background(cs.surfaceContainerLowest, MaterialTheme.shapes.small)
                    .border(
                        width = if (expanded) 2.dp else 1.dp,
                        color = if (expanded) cs.primary else cs.outlineVariant,
                        shape = MaterialTheme.shapes.small,
                    )
                    .pressFeedback(interaction, enabled = enabled)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        role = Role.DropdownList,
                        onClick = { expanded = true },
                    )
                    .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = optionLabel(selected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Text(
                    text = if (expanded) "▲" else "▼",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                )
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                shape = MaterialTheme.shapes.medium,
                containerColor = cs.surfaceContainerHighest,
                modifier = Modifier.border(1.dp, cs.outlineVariant, MaterialTheme.shapes.medium),
            ) {
                options.forEachIndexed { idx, item ->
                    val isSelected = item == selected
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                            ) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) cs.primary else Color.Transparent),
                                )
                                Text(
                                    text = optionLabel(item),
                                    style = if (isSelected) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                                    color = if (isSelected) cs.primary else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        onClick = {
                            expanded = false
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onSelect(item)
                        },
                        modifier = Modifier.defaultMinSize(minHeight = InstrumentSpacing.minTouchTarget),
                    )
                    if (idx < options.lastIndex) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }
}

// ============================================================================
// 4. DEDICATED INSTRUMENT CARDS
// ============================================================================

enum class InstrumentCardVariant {
    /** Elevated tonal surface container with crisp 1dp outline. */
    ELEVATED,
    /** Flat surface with stronger outline contrast. */
    OUTLINED,
    /** Recessed instrument well (surfaceContainerLowest). */
    RECESSED,
    /** Viewtiful Joe cel-shaded impact card with thick ink border & hard shadow. */
    CEL_IMPACT,
}

/**
 * Dedicated Tactile Instrument card supporting tonal hierarchy, optional [mood] ring,
 * Viewtiful Joe cel-impact framing, and haptic tap feedback when [onClick] is supplied.
 */
@Composable
fun InstrumentCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    badge: String? = null,
    variant: InstrumentCardVariant = InstrumentCardVariant.ELEVATED,
    mood: InstrumentMood? = null,
    moodActive: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isDark = LocalInstrumentColors.current.dark
    val shape = MaterialTheme.shapes.medium
    val containerColor = when (variant) {
        InstrumentCardVariant.ELEVATED -> cs.surfaceContainer
        InstrumentCardVariant.OUTLINED -> cs.surface
        InstrumentCardVariant.RECESSED -> cs.surfaceContainerLowest
        InstrumentCardVariant.CEL_IMPACT -> cs.surfaceContainerHigh
    }
    val celInk = if (isColdOccult()) ColdOccultPalette.void else if (isDark) Color(0xFF05070B) else Color(0xFF11141A)

    val clickMod = if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        Modifier
            .defaultMinSize(minHeight = InstrumentSpacing.minTouchTarget)
            .pressFeedback(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }

    val borderMod = when {
        mood != null -> Modifier.moodRing(mood = mood, shape = shape, active = moodActive, strokeWidth = 2.dp)
        variant == InstrumentCardVariant.CEL_IMPACT -> Modifier.border(2.5.dp, celInk, shape)
        variant == InstrumentCardVariant.OUTLINED -> Modifier.border(1.dp, cs.outline, shape)
        else -> Modifier.border(1.dp, cs.outlineVariant, shape)
    }

    Box(modifier = modifier.fillMaxWidth()) {
        // Hard cel-shaded comic offset shadow for CEL_IMPACT variant
        if (variant == InstrumentCardVariant.CEL_IMPACT) {
            Box(
                Modifier
                    .matchParentSize()
                    .offset(x = 4.dp, y = 4.dp)
                    .background(cs.primary, shape)
                    .border(2.dp, celInk, shape),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(containerColor, shape)
                .then(borderMod)
                .then(clickMod)
                .padding(InstrumentSpacing.lg),
        ) {
            if (title != null || badge != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = InstrumentSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        if (title != null) {
                            if (variant == InstrumentCardVariant.CEL_IMPACT) {
                                CelDisplayText(
                                    text = title,
                                    preset = CelTextPreset.IMPACT,
                                )
                            } else {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (subtitle != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                    if (badge != null) {
                        Spacer(Modifier.width(InstrumentSpacing.sm))
                        CelStampBadge(text = badge)
                    }
                    trailing()
                }
            }
            content()
        }
    }
}
