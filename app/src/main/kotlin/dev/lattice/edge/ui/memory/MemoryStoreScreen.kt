package dev.lattice.edge.ui.memory

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import dev.lattice.edge.chat.ChatReactions
import dev.lattice.edge.data.memory.MemoryExpiry
import dev.lattice.edge.data.memory.MemoryStoreRepository

/**
 * Full-screen Memory Store, opened from the "Memory" row in Settings. Routes: list, record,
 * edit, add, deleted and the saved receipt; sheets for delete and backup. System back pops one
 * level, and from the list it calls [onClose].
 */
@Composable
fun MemoryStoreScreen(repo: MemoryStoreRepository, onClose: () -> Unit, reactions: ChatReactions? = null) {
    val scope = rememberCoroutineScope()
    // Saveable so the route stack and an unsaved draft survive rotation, theme and font-scale changes.
    val state = rememberSaveable(saver = MemoryStoreState.saver(repo, scope)) { MemoryStoreState(repo, scope) }
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val host: @Composable () -> Unit = { SnackbarHost(snackbar) }

    LaunchedEffect(state) { state.observe() }
    LaunchedEffect(state) {
        state.snacks.collect { s ->
            val result = snackbar.showSnackbar(
                message = s.message,
                actionLabel = s.actionLabel,
                withDismissAction = s.actionLabel == null,
                duration = if (s.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) s.undo?.invoke()
        }
    }

    // Memory > Reactions (emoji lexicon): its own screen over the list; back returns to the list.
    var reactionsOpen by rememberSaveable { mutableStateOf(false) }
    if (reactions != null && reactionsOpen) {
        BackHandler { reactionsOpen = false }
        ReactionLexiconScreen(reactions, onBack = { reactionsOpen = false })
        return
    }

    BackHandler {
        if (!state.back()) onClose()
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { state.export(ctx.contentResolver, it) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { state.readImport(ctx.contentResolver, it) }
    }
    val back: () -> Unit = { if (!state.back()) onClose() }
    val now = state.now

    when (val route = state.route) {
        MemoryRoute.Home -> MemoryListContent(
            records = state.visibleRecords,
            totalCount = state.records.size,
            namespaces = state.namespaces,
            namespaceFilter = state.namespaceFilter,
            removedCount = state.removed.size,
            loaded = state.loaded,
            now = now,
            onBack = back,
            onFilter = { state.namespaceFilter = it },
            onOpen = { state.openRecord(it.recordId) },
            onAdd = state::openAdd,
            onDeleted = state::openDeleted,
            onBackup = state::openBackup,
            snackbarHost = host,
            onReactions = if (reactions != null) ({ reactionsOpen = true }) else null,
        )
        is MemoryRoute.Record -> {
            val rec = state.record?.takeIf { it.recordId == route.recordId }
            MemoryRecordContent(
                record = rec,
                history = state.history,
                expiry = rec?.let { state.expiryOf(it) } ?: MemoryExpiry.Never,
                now = now,
                onBack = back,
                onEdit = state::openEdit,
                onDelete = state::askDelete,
                onRestore = {
                    val entry = state.removed.firstOrNull { it.record.recordId == route.recordId }
                    if (entry != null) state.restore(entry)
                },
                onCopyKey = { rec?.let { copyToClipboard(ctx, "Memory key", it.key) } },
                snackbarHost = host,
            )
        }
        is MemoryRoute.Edit, MemoryRoute.Add -> {
            val ed = state.editor
            if (ed != null) {
                LaunchedEffect(ed) { state.runLiveChecks(ed) }
                MemoryEditorContent(ed, onBack = back, onSave = state::save, snackbarHost = host)
            }
        }
        MemoryRoute.Deleted -> MemoryDeletedContent(
            entries = state.removed,
            now = now,
            onBack = back,
            onRestore = state::restore,
            onPurge = state::askPurge,
            snackbarHost = host,
        )
        is MemoryRoute.Saved -> MemorySavedContent(route.record, route.isNew, onDone = state::finishSaved)
    }

    when (val o = state.overlay) {
        is MemoryOverlay.ConfirmDelete -> MemoryDeleteSheet(
            record = o.record,
            onConfirm = { state.confirmDelete(o.record) },
            onDismiss = { state.overlay = null },
        )
        is MemoryOverlay.ConfirmPurge -> MemoryPurgeDialog(
            label = o.label,
            onConfirm = { state.confirmPurge(o.recordIds) },
            onDismiss = { state.overlay = null },
        )
        MemoryOverlay.Backup -> MemoryBackupSheet(
            count = state.records.size,
            preview = state.importPreview,
            policy = state.importPolicy,
            busy = state.busy,
            onPolicy = { state.importPolicy = it },
            onExport = { exportLauncher.launch("lattice-memories.json") },
            onPickImport = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            onImport = state::importNow,
            onDismiss = {
                state.importPreview = null
                state.overlay = null
            },
        )
        null -> Unit
    }
}

private fun copyToClipboard(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}
