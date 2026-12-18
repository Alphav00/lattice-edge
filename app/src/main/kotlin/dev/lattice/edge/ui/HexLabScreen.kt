package dev.lattice.edge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.HexGlow
import dev.lattice.edge.data.HexStyle
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.ChoiceGrid
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.HexAnchor
import dev.lattice.edge.ui.theme.HexPalette
import dev.lattice.edge.ui.theme.InfernalTesseractOverlay
import dev.lattice.edge.ui.theme.InstrumentSize
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import dev.lattice.edge.ui.theme.cornerStyleOf
import dev.lattice.edge.ui.theme.isColdOccult
import dev.lattice.edge.ui.theme.themeHexPalette
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Hex Lab (Chi 2026-12-17, wireframe v3 F5): Hex's colours and motion, and the app-wide edge shape
 * and glow, saved for the theme on screen. Opened by tapping Hex in the Hub's core, or from
 * Settings > System. The whole screen draws in the draft, so a change shows before Save.
 */
@Composable
fun HexLabScreen(graph: AppGraph, onClose: () -> Unit) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val s = settings ?: return
    val theme = s.themeMode.canonical()
    val scope = rememberCoroutineScope()
    HexLabContent(
        theme = theme,
        saved = s.hexStyles[theme] ?: HexStyle.DEFAULT,
        onSave = { style -> scope.launch { graph.settings.setHexStyle(theme, style) } },
        onClose = onClose,
    )
}

/** Stateless Hex Lab; [saved] is this theme's stored style, [onSave] stores a new one (default = Reset). */
@Composable
fun HexLabContent(
    theme: ThemeMode,
    saved: HexStyle,
    onSave: (HexStyle) -> Unit,
    onClose: () -> Unit,
    scroll: ScrollState = rememberScrollState(),
) {
    var draft by remember(saved) { mutableStateOf(saved) }
    LatticeEdgeTheme(theme, hexStyle = draft) {
        val cs = MaterialTheme.colorScheme
        Surface(Modifier.fillMaxSize(), color = cs.surface) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = InstrumentSpacing.xl)) {
                ScreenHeader("Hex Lab", "Hex and the app's edges, for ${themeName(theme)}") {
                    PillButton("Close", onClose)
                }
                Column(
                    Modifier.padding(horizontal = InstrumentSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
                ) {
                    HexPreview(theme)
                    Panel(title = "Hex colours") { HexColours(draft) { draft = it } }
                    Panel(title = "Motion") { HexMotion(draft) { draft = it } }
                    Panel(title = "App style") { AppStyle(draft) { draft = it } }
                    Text(
                        "Saved for ${themeName(theme)} only. Reset puts back this theme's own look.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                        PillButton(
                            "Reset", { draft = HexStyle.DEFAULT; onSave(HexStyle.DEFAULT) },
                            Modifier.weight(1f), enabled = !saved.isDefault || !draft.isDefault,
                        )
                        PillButton("Save", { onSave(draft) }, Modifier.weight(2f), filled = true, enabled = draft != saved)
                    }
                }
            }
        }
    }
}

private fun themeName(theme: ThemeMode): String = when (theme) {
    ThemeMode.HELLSCAPE -> "HellScape"
    ThemeMode.COLD_OCCULT -> "Cold Occult"
    ThemeMode.AERO_2000 -> "Aero"
    ThemeMode.INSTRUMENT_LIGHT -> "Light"
    ThemeMode.INSTRUMENT_DARK -> "Dark"
    else -> "System"
}

/** A window with Hex at home in a see-through orb, flying out and back as it does over the app. */
@Composable
private fun HexPreview(theme: ThemeMode) {
    val cs = MaterialTheme.colorScheme
    val anchor = remember { HexAnchor() }
    LaunchedEffect(Unit) { anchor.arrive() }
    Panel(Modifier.semantics { contentDescription = "Live preview of Hex" }) {
        Box(Modifier.fillMaxWidth().aspectRatio(PREVIEW_RATIO)) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight(ORB_FRACTION)
                    .aspectRatio(1f, matchHeightConstraintsFirst = true)
                    .background(cs.surfaceVariant.copy(alpha = 0.35f), CircleShape)
                    .border(InstrumentSize.hairline, cs.primary.copy(alpha = 0.6f), CircleShape)
                    .onGloballyPositioned {
                        anchor.radius = it.size.width / 2f
                        anchor.center = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f)
                    },
            )
            InfernalTesseractOverlay(Modifier.matchParentSize(), anchor = anchor, fillHome = true)
        }
        Text(
            "live preview · ${themeName(theme)}",
            style = CodeStyle, color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.xs),
        )
    }
}

private enum class Slot(val label: String) { CORE("Core"), EDGES("Edges"), TRAIL("Trail"), GLOW("Glow") }

private fun HexStyle.colourOf(slot: Slot): Long? = when (slot) {
    Slot.CORE -> core; Slot.EDGES -> edges; Slot.TRAIL -> trail; Slot.GLOW -> glow
}

private fun HexStyle.withColour(slot: Slot, v: Long?): HexStyle = when (slot) {
    Slot.CORE -> copy(core = v); Slot.EDGES -> copy(edges = v); Slot.TRAIL -> copy(trail = v); Slot.GLOW -> copy(glow = v)
}

private fun shownColour(style: HexStyle, slot: Slot, base: HexPalette): Color {
    val p = HexPalette.of(style, base)
    return when (slot) { Slot.CORE -> p.core; Slot.EDGES -> p.edges; Slot.TRAIL -> p.ember; Slot.GLOW -> p.ring }
}

/** Presets that read on both dark shells: inferno warmths, a cold ice and violet, a pale white. */
private val SWATCHES = listOf(
    0xFFFFD6C2, 0xFFFF9466, 0xFFF0653A, 0xFFF0C35A,
    0xFF9AD7FF, 0xFF38BDF8, 0xFFC084FC, 0xFFF5F5F7,
)

/** Four colour dots (tap to pick which one changes), then one row of presets plus Theme. */
@Composable
private fun HexColours(draft: HexStyle, onChange: (HexStyle) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var slot by rememberSaveable { mutableStateOf(Slot.CORE) }
    val base = themeHexPalette()
    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), horizontalArrangement = Arrangement.SpaceBetween) {
        Slot.entries.forEach { s ->
            val picked = s == slot
            Column(
                Modifier
                    .sizeIn(minWidth = InstrumentSpacing.minTouchTarget, minHeight = InstrumentSpacing.minTouchTarget)
                    .clickable(role = Role.Tab, onClickLabel = "Change ${s.label} colour") { slot = s }
                    .semantics { selected = picked }
                    .padding(InstrumentSpacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(InstrumentSize.control)
                        .background(shownColour(draft, s, base), CircleShape)
                        .border(if (picked) InstrumentSize.stroke else InstrumentSize.hairline, if (picked) cs.primary else cs.outline, CircleShape),
                )
                Spacer(Modifier.height(InstrumentSpacing.xs))
                Text(s.label, style = MaterialTheme.typography.labelMedium, color = if (picked) cs.onSurface else cs.onSurfaceVariant)
            }
        }
    }
    Spacer(Modifier.height(InstrumentSpacing.md))
    Text("${slot.label}: ${if (draft.colourOf(slot) == null) "theme colour" else "custom"}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(InstrumentSpacing.xs))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        // "Theme" first: back to the theme's own colour for this slot.
        PresetDot(null, draft.colourOf(slot) == null, "Theme colour") { onChange(draft.withColour(slot, null)) }
        SWATCHES.forEach { argb ->
            PresetDot(argb, draft.colourOf(slot) == argb, "Colour ${argb.toString(16).takeLast(6).uppercase()}") {
                onChange(draft.withColour(slot, argb))
            }
        }
    }
}

@Composable
private fun PresetDot(argb: Long?, picked: Boolean, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .sizeIn(minWidth = InstrumentSpacing.xxl, minHeight = InstrumentSpacing.minTouchTarget)
            .clickable(role = Role.RadioButton, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label; selected = picked },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(InstrumentSize.iconLg)
                .background(argb?.let { Color(it) } ?: cs.surfaceVariant, CircleShape)
                .border(if (picked) InstrumentSize.stroke else InstrumentSize.hairline, if (picked) cs.primary else cs.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (argb == null) Text("T", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

private fun level(v: Float, low: String, mid: String, high: String) = when {
    v < 0.34f -> low
    v < 0.67f -> mid
    else -> high
}

@Composable
private fun HexMotion(draft: HexStyle, onChange: (HexStyle) -> Unit) {
    LabSlider("Spin speed", "${(draft.spin * 10).roundToInt() / 10f}×", draft.spin, HexStyle.SPIN_MIN..HexStyle.SPIN_MAX, 6) {
        onChange(draft.copy(spin = (it * 4).roundToInt() / 4f))
    }
    LabSlider(
        "Trail length", "${draft.trailLength}", draft.trailLength.toFloat(),
        HexStyle.TRAIL_MIN.toFloat()..HexStyle.TRAIL_MAX.toFloat(), (HexStyle.TRAIL_MAX - HexStyle.TRAIL_MIN) / 8 - 1,
    ) { onChange(draft.copy(trailLength = ((it / 8f).roundToInt() * 8).coerceIn(HexStyle.TRAIL_MIN, HexStyle.TRAIL_MAX))) }
    LabSlider("Drift", level(draft.drift, "Low", "Mid", "High"), draft.drift, 0f..1f, 3) { onChange(draft.copy(drift = (it * 4).roundToInt() / 4f)) }
    LabSlider("Glow pulse", level(draft.pulse, "Slow", "Mid", "Fast"), draft.pulse, 0f..1f, 3) { onChange(draft.copy(pulse = (it * 4).roundToInt() / 4f)) }
}

@Composable
private fun LabSlider(title: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
        Text(value, style = CodeStyle, color = cs.onSurfaceVariant)
    }
    val m = Modifier.semantics { contentDescription = "$title, $value" }
    if (isColdOccult()) ColdOccultSlider(v, onChange, m, valueRange = range, steps = steps)
    else Slider(
        v,
        // UI-89: no tick dots; the value still lands on the same steps, snapped here.
        { x ->
            val span = range.endInclusive - range.start
            if (steps <= 0 || span <= 0f) onChange(x.coerceIn(range))
            else {
                val cell = span / (steps + 1)
                onChange((range.start + ((x - range.start) / cell).roundToInt() * cell).coerceIn(range))
            }
        },
        m, valueRange = range,
        // Keep the steps for TalkBack's discrete values; the dots themselves are hidden below.
        steps = steps.coerceAtLeast(0),
        // The theme's own track: primary fill on a quiet surface track (not the scheme's tinted default).
        colors = SliderDefaults.colors(
            thumbColor = cs.primary,
            activeTrackColor = cs.primary,
            inactiveTrackColor = cs.surfaceVariant,
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
        ),
    )
}

/** Edge shape A-G (or the theme's own) and the glow behind strong controls: whole app, not colours. */
@Composable
private fun AppStyle(draft: HexStyle, onChange: (HexStyle) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Text("Whole app: the edge of every button, tab and card, and the glow. Colours stay the theme's.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(InstrumentSpacing.md))
    Text("Edge shape", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(InstrumentSpacing.xs))
    // Eight choices: two rows of four 48dp cells, not one row of 43dp segments (MiniMax MM2-18).
    ChoiceGrid(listOf<Char?>(null) + HexStyle.CORNER_LETTERS.toList(), draft.corner, { it?.toString() ?: "Auto" }, { onChange(draft.copy(corner = it)) }, Modifier.fillMaxWidth())
    Text(
        cornerStyleOf(draft.corner)?.let { "${it.letter}: ${it.label}" } ?: "Auto: this theme's own edge",
        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        modifier = Modifier.padding(top = InstrumentSpacing.xs),
    )
    Spacer(Modifier.height(InstrumentSpacing.md))
    Text("Glow", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(InstrumentSpacing.xs))
    PillSegments(listOf<HexGlow?>(null) + HexGlow.entries, draft.glowKind, { it?.label ?: "Auto" }, { onChange(draft.copy(glowKind = it)) }, Modifier.fillMaxWidth())
}

private const val PREVIEW_RATIO = 1.6f
private const val ORB_FRACTION = 0.62f
