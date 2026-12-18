
package dev.lattice.edge.ui.decide
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.isColdOccult

import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.decision.DecideBar
import dev.lattice.edge.decision.DecideDraft
import dev.lattice.edge.decision.DecideMode
import dev.lattice.edge.decision.DecideOption
import dev.lattice.edge.decision.DecidePhoto
import dev.lattice.edge.decision.DecideResult
import dev.lattice.edge.decision.DecideView
import dev.lattice.edge.decision.DecisionAnswer
import dev.lattice.edge.decision.DecisionArgs
import dev.lattice.edge.decision.DecisionFormat
import dev.lattice.edge.decision.DecisionService
import dev.lattice.edge.decision.decideChip
import dev.lattice.edge.ui.components.InstrumentSlider
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ProgressPill
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.LocalAeroDrift
import dev.lattice.edge.ui.theme.isPrism
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.thinFilm
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.InstrumentSize

/*
 * The decision helper's own screen (Chi 2026-12-11/12): tabs for Yes / No, Choice and Score; the answer
 * first, as probability bars in the primary colour with a thin-film sheen on the winner (no raw JSON unless
 * asked); a threshold slider that flips the yes/no verdict live; editable options and rubric levels; and a
 * photo from the camera or the gallery, shown at the size the model judges. It opens on the last-used tab.
 * Reference: Google's Decision Maker sample and Gallery Decision Lab / Photo Check (Apache-2.0); patterns
 * only, rebuilt in the Lattice Edge Kit and Aero finish.
 */

private const val THRESHOLD_STEPS = 17 // 5% to 95% in 5% steps.

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DecideScreen(
    service: DecisionService,
    installed: Boolean,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val ui by service.screen.collectAsStateWithLifecycle()
    val draft = ui.draft
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            runCatching { DecidePhoto.fromUri(ctx, uri) }
                .onSuccess { service.setPhoto(it) }
                .onFailure { service.setPhoto(service.screen.value.photo, "That image could not be read: ${it.message ?: "unknown format"}.") }
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) scope.launch {
            runCatching { DecidePhoto.fromCapture(ctx) }
                .onSuccess { service.setPhoto(it) }
                .onFailure { service.setPhoto(service.screen.value.photo, "The photo could not be read: ${it.message ?: "unknown error"}.") }
        } else {
            DecidePhoto.clearCapture(ctx)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = InstrumentSpacing.xl),
    ) {
        var confirmReset by rememberSaveable { mutableStateOf(false) }
        ScreenHeader("Decide", "On this phone. Nothing leaves it.") {
            PillButton("Reset", { confirmReset = true }, enabled = !ui.running)
            Spacer(Modifier.width(InstrumentSpacing.sm))
            PillButton("Close", onClose)
        }
        if (confirmReset) {
            AlertDialog(
                shape = RectangleShape,
                onDismissRequest = { confirmReset = false },
                title = { Text("Reset the Decide screen?") },
                text = { Text("This clears the situation, statement, options and levels you typed, the photo and the answers, and puts the slider back at 70%. The tab stays.") },
                confirmButton = {
                    TextButton(onClick = { confirmReset = false; service.resetScreen() }) { Text("Reset", color = cs.error) }
                },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
            )
        }
        PillSegments(
            options = DecideMode.entries, selected = draft.mode, label = { it.label },
            onSelect = { m -> service.editDraft { it.copy(mode = m) } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.lg),
        )
        Spacer(Modifier.height(InstrumentSpacing.md))

        Column(Modifier.padding(horizontal = InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
            if (!installed) {
                Panel(accent = SignalKind.CAUTION, title = "Model needed") {
                    Text(
                        "The decision model (EmbeddingGemma 2, about 485 MB) is not on this phone yet. You can set up a decision now and run it once the model is added.",
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(InstrumentSpacing.md))
                    PillButton("Get it in Settings", onOpenSettings, filled = true)
                }
            }

            // The answer comes first.
            ui.results[draft.mode]?.let { ResultCard(it, draft.threshold) }
            if (ui.running) ProgressPill(null, SignalKind.CAUTION)
            ui.error?.let {
                Text(
                    it, style = MaterialTheme.typography.bodyMedium, color = cs.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            SituationCard(
                draft = draft,
                photo = ui.photo,
                onSituation = { t -> service.editDraft { it.copy(situation = t.take(DecisionArgs.MAX_SITUATION_CHARS)) } },
                onCamera = {
                    try {
                        camera.launch(DecidePhoto.captureTarget(ctx))
                    } catch (e: ActivityNotFoundException) {
                        service.setPhoto(ui.photo, "No camera app is available. Pick a photo from the gallery instead.")
                    } catch (e: IllegalArgumentException) {
                        service.setPhoto(ui.photo, "The camera could not be opened: ${e.message ?: "no file to write to"}.")
                    }
                },
                onGallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onRemovePhoto = { service.setPhoto(null) },
            )

            when (draft.mode) {
                DecideMode.YES_NO -> YesNoCard(draft, service)
                DecideMode.CHOICE -> OptionsCard(draft, service)
                DecideMode.SCORE -> LevelsCard(draft, service)
            }

            PillButton(
                if (ui.running) "Deciding" else "Decide",
                { service.decideNow() },
                filled = true, enabled = !ui.running,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The answer: verdict, one line, bars, confidence, what would change it, the latency chip and a JSON view. */
@Composable
private fun ResultCard(result: DecideResult, threshold: Float) {
    val cs = MaterialTheme.colorScheme
    val view = DecideView.of(result.answer, result.request, threshold)
    var showJson by rememberSaveable { mutableStateOf(false) }
    Panel(title = "Answer", meta = decideChip(result.millis, result.photo)) {
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(
                view.headline,
                style = MaterialTheme.typography.displaySmall.copy(letterSpacing = (-0.6).sp),
                color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(view.detail, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs))
            view.unsureNote?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.padding(top = InstrumentSpacing.sm))
            }
            ReasonLine(result, view.headline)
        }
        Spacer(Modifier.height(InstrumentSpacing.lg))
        ProbabilityBars(view.bars, view.threshold)
        Spacer(Modifier.height(InstrumentSpacing.md))
        Text(
            "Confidence ${DecideView.pct(view.confidence)}",
            style = CodeStyle, color = cs.onSurfaceVariant,
        )
        view.change?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xs))
        }
        Spacer(Modifier.height(InstrumentSpacing.md))
        PillButton(if (showJson) "Hide JSON" else "JSON", { showJson = !showJson })
        if (showJson) {
            // The verdict at the current slider position, so the JSON always matches the bars above it.
            val answer = (result.answer as? DecisionAnswer.Verdict)?.let { it.copy(yes = it.probabilityYes >= threshold) } ?: result.answer
            SelectionContainer {
                Text(
                    DecisionFormat.toJson(answer),
                    style = CodeStyle, color = cs.onSurface,
                    modifier = Modifier.padding(top = InstrumentSpacing.sm).fillMaxWidth().background(wellColor()).padding(InstrumentSpacing.md),
                )
            }
        }
    }
}

/**
 * The reason under the verdict, written on the phone by the background model after the answer was shown. It is
 * hidden when the slider has since flipped the verdict it explains, and labelled so it never reads as the model
 * that decided.
 */
@Composable
private fun ReasonLine(result: DecideResult, headline: String) {
    val cs = MaterialTheme.colorScheme
    when {
        result.reasoning -> Text(
            "Writing a reason on this phone",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.sm),
        )
        result.reason != null && result.reasonFor == headline -> Column(Modifier.padding(top = InstrumentSpacing.sm)) {
            Text("Why: ${result.reason}", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            Text(
                "Explained on this phone by HexCore. The bars are the decision.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.xxs),
            )
        }
    }
}

/**
 * One bar per answer, in the primary colour (bars never take signal colours). The winner carries the
 * thin-film sheen in Aero. On Yes / No the threshold is drawn as a line across the Yes bar.
 */
@Composable
private fun ProbabilityBars(bars: List<DecideBar>, threshold: Float?) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    // The winner's thin-film sheen is part of the Prism look: Aero 2000 and Instrument Dark.
    val prism = isPrism()
    val drift = LocalAeroDrift.current
    val track = if (cold) ColdOccultChipShape else RoundedCornerShape(3.dp)
    Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
        bars.forEach { bar ->
            val pct = bar.percent
            Column(Modifier.clearAndSetSemantics {
                contentDescription = "${bar.label}${bar.detail?.let { ", $it" } ?: ""}: $pct" + if (bar.chosen) ", the answer" else ""
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        bar.label, style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (bar.chosen) FontWeight.Bold else FontWeight.Medium,
                        color = if (bar.chosen) cs.onSurface else cs.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    bar.detail?.let {
                        Text(
                            "  $it", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    } ?: Spacer(Modifier.weight(1f))
                    Text(pct, style = CodeStyle, color = if (bar.chosen) cs.primary else cs.onSurfaceVariant)
                }
                Spacer(Modifier.height(InstrumentSpacing.xs))
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clip(track)
                        .background(wellColor())
                        .border(InstrumentSize.hairline, cs.outlineVariant, track),
                ) {
                    val fill = bar.p.coerceIn(0f, 1f)
                    val primary = if (bar.chosen) cs.primary else cs.primary.copy(alpha = 0.45f)
                    Box(
                        Modifier
                            .fillMaxWidth(fill)
                            .height(12.dp)
                            .drawWithCache {
                                onDrawBehind {
                                    drawRect(primary)
                                    if (prism && bar.chosen && size.width > 0f) {
                                        val shift = ((drift?.value ?: 0f) / 360f)
                                        drawRect(thinFilm(size.width.coerceAtLeast(1f), shift, 0.55f))
                                        // Specular line along the top, like light on a film.
                                        drawRect(Color.White.copy(alpha = 0.55f), size = Size(size.width, 1.dp.toPx()))
                                    }
                                    if (hellscape && bar.chosen && size.width > 0f) {
                                        drawRect(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    HellscapePalette.ember.copy(alpha = 0.50f),
                                                    HellscapePalette.sulfur.copy(alpha = 0.65f),
                                                    HellscapePalette.ember.copy(alpha = 0.50f),
                                                ),
                                            ),
                                        )
                                        drawRect(Color.White.copy(alpha = 0.45f), size = Size(size.width, 1.dp.toPx()))
                                    }
                                    if (cold && bar.chosen && size.width > 0f) {
                                        drawRect(ColdOccultPalette.goldPale.copy(alpha = 0.55f), size = Size(size.width, 1.dp.toPx()))
                                    }
                                }
                            },
                    )
                    if (threshold != null && bar.label == "Yes") {
                        val x = maxWidth * threshold.coerceIn(0f, 1f)
                        Box(
                            Modifier
                                .offset(x = x - 1.dp)
                                .width(2.dp)
                                .height(12.dp)
                                .background(
                                    when {
                                        aero -> AeroPalette.ice
                                        hellscape -> HellscapePalette.sulfur
                                        cold -> ColdOccultPalette.goldPale
                                        else -> cs.onSurface
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

/** The situation in words, and the photo: camera or gallery, shown at the size the model judges. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SituationCard(
    draft: DecideDraft,
    photo: ByteArray?,
    onSituation: (String) -> Unit,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onRemovePhoto: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Panel(title = "Situation", meta = if (photo != null) "text + photo" else "text") {
        DecideField(
            draft.situation, onSituation,
            label = "What is going on? Key facts first.",
            minLines = 3, maxLines = 8,
        )
        Spacer(Modifier.height(InstrumentSpacing.md))
        if (photo != null) {
            val bitmap = remember(photo) { BitmapFactory.decodeByteArray(photo, 0, photo.size)?.asImageBitmap() }
            if (bitmap != null) {
                Image(
                    bitmap, contentDescription = "The photo the model will judge",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).clip(RoundedCornerShape(4.dp)).border(InstrumentSize.hairline, cs.outlineVariant, RoundedCornerShape(4.dp)),
                )
                Text(
                    "${bitmap.width} × ${bitmap.height}, as the model sees it. Not saved.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xs, bottom = InstrumentSpacing.sm),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            PillButton("Camera", onCamera)
            PillButton("Gallery", onGallery)
            if (photo != null) PillButton("Remove photo", onRemovePhoto)
        }
    }
}

@Composable
private fun YesNoCard(draft: DecideDraft, service: DecisionService) {
    val cs = MaterialTheme.colorScheme
    Panel(title = "Yes or no", meta = "threshold ${DecideView.pct(draft.threshold)}") {
        DecideField(
            draft.condition,
            { t -> service.editDraft { it.copy(condition = t.take(DecisionArgs.MAX_QUESTION_CHARS)) } },
            label = "Statement to check, said as a fact",
            minLines = 1, maxLines = 3,
        )
        Text(
            "One affirmative statement works best. Ask a separate question for each exception.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xs, bottom = InstrumentSpacing.sm),
        )
        InstrumentSlider(
            label = "Answer yes at or above",
            value = draft.threshold,
            onValueChange = { v ->
                val snapped = ((v * 20f).roundToInt() / 20f).coerceIn(DecideDraft.MIN_THRESHOLD, DecideDraft.MAX_THRESHOLD)
                service.editDraft { it.copy(threshold = snapped) }
            },
            valueRange = DecideDraft.MIN_THRESHOLD..DecideDraft.MAX_THRESHOLD,
            steps = THRESHOLD_STEPS,
        )
        Text(
            "Moving it re-reads the last answer. No new run is needed.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionsCard(draft: DecideDraft, service: DecisionService) {
    val cs = MaterialTheme.colorScheme
    Panel(title = "Options", meta = "${draft.options.size} of ${DecisionArgs.MAX_OPTIONS}") {
        Text(
            "Name each option and say what it means with concrete words. Bare names are hard to tell apart.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.sm),
        )
        draft.options.forEachIndexed { i, opt ->
            Column(Modifier.padding(bottom = InstrumentSpacing.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DecideField(
                        opt.key, { t -> service.editDraft { d -> d.copy(options = d.options.replaced(i, d.options[i].copy(key = t.take(DecisionArgs.MAX_KEY_CHARS)))) } },
                        label = "Option ${i + 1}", minLines = 1, maxLines = 1, modifier = Modifier.weight(1f),
                    )
                    if (draft.options.size > DecisionArgs.MIN_OPTIONS) {
                        Spacer(Modifier.width(InstrumentSpacing.sm))
                        PillButton("Remove", { service.editDraft { d -> d.copy(options = d.options.filterIndexed { j, _ -> j != i }) } })
                    }
                }
                Spacer(Modifier.height(InstrumentSpacing.sm))
                DecideField(
                    opt.description, { t -> service.editDraft { d -> d.copy(options = d.options.replaced(i, d.options[i].copy(description = t.take(DecisionArgs.MAX_DESCRIPTION_CHARS)))) } },
                    label = "What it means", minLines = 1, maxLines = 3,
                )
            }
        }
        if (draft.options.size < DecisionArgs.MAX_OPTIONS) {
            PillButton("Add option", { service.editDraft { d -> d.copy(options = d.options + DecideOption()) } })
        }
    }
}

@Composable
private fun LevelsCard(draft: DecideDraft, service: DecisionService) {
    val cs = MaterialTheme.colorScheme
    Panel(title = "Score levels", meta = "lowest first") {
        Text(
            "Describe every level in full. Level 1 is the lowest.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = InstrumentSpacing.sm),
        )
        draft.levels.forEachIndexed { i, level ->
            Row(Modifier.padding(bottom = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                DecideField(
                    level, { t -> service.editDraft { d -> d.copy(levels = d.levels.replaced(i, t.take(DecisionArgs.MAX_DESCRIPTION_CHARS))) } },
                    label = "Level ${i + 1}", minLines = 1, maxLines = 3, modifier = Modifier.weight(1f),
                )
                if (draft.levels.size > 2) {
                    Spacer(Modifier.width(InstrumentSpacing.sm))
                    PillButton("Remove", { service.editDraft { d -> d.copy(levels = d.levels.filterIndexed { j, _ -> j != i }) } })
                }
            }
        }
        if (draft.levels.size < DecideDraft.MAX_LEVELS) {
            PillButton("Add level", { service.editDraft { d -> d.copy(levels = d.levels + "") } })
        }
    }
}

@Composable
private fun DecideField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    minLines: Int,
    maxLines: Int,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        minLines = minLines,
        maxLines = maxLines,
        singleLine = maxLines == 1,
        shape = RectangleShape,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
        modifier = modifier,
    )
}

private fun <T> List<T>.replaced(i: Int, value: T): List<T> = mapIndexed { j, v -> if (j == i) value else v }
