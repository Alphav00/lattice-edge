package dev.lattice.edge.ui.memory

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.lattice.edge.data.memory.MemoryCheck
import dev.lattice.edge.data.memory.MemoryCheckResult
import dev.lattice.edge.data.memory.MemoryCheckState
import dev.lattice.edge.data.memory.MemoryHistoryEntry
import dev.lattice.edge.data.memory.MemoryRemovedEntry
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.memory.MemoryCanonicalizer
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryErrorCode
import dev.lattice.edge.memory.MemoryFailure
import dev.lattice.edge.memory.MemoryImportConflictPolicy
import dev.lattice.edge.memory.MemoryManualEditRequest
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/** Where the Memory Store is. In-screen navigation, no nav library; BackHandler pops it. */
sealed interface MemoryRoute {
    data object Home : MemoryRoute
    data class Record(val recordId: String) : MemoryRoute
    data class Edit(val recordId: String) : MemoryRoute
    data object Add : MemoryRoute
    data object Deleted : MemoryRoute
    data class Saved(val record: MemoryRecord, val isNew: Boolean) : MemoryRoute
}

/** Bottom sheets and dialogs over the current route. */
sealed interface MemoryOverlay {
    data class ConfirmDelete(val record: MemoryRecord) : MemoryOverlay
    data object Backup : MemoryOverlay
    /** Purge confirmation (AlertDialog): the only step that cannot be undone. */
    data class ConfirmPurge(val recordIds: List<String>, val label: String) : MemoryOverlay
}

/** A snackbar request. [undo] runs when the user taps the action. */
data class MemorySnack(val message: String, val actionLabel: String? = null, val undo: (() -> Unit)? = null)

/** Editor fields that a failed check can send focus to. */
enum class MemoryEditorField { NAMESPACE, KEY, VALUE, TAGS }

/** State of the shared Edit / Add editor (boards 4, 4b, 5). */
@Stable
class MemoryEditorState(
    /** The record being edited; null when adding. */
    val original: MemoryRecord?,
    namespace: String,
    key: String,
    valueText: String,
    tagsText: String,
) {
    var namespace by mutableStateOf(namespace)
    var key by mutableStateOf(key)
    val value = TextFieldState(valueText)
    var tags by mutableStateOf(tagsText)
    val originalValueText: String = valueText

    /** Latest live checks 1 to 3; null until the first run finishes. */
    var checks by mutableStateOf<List<MemoryCheckResult>?>(null)
    var saving by mutableStateOf(false)
    var saveError by mutableStateOf<String?>(null)

    /** Changes / Full JSON switch (edit only). */
    var showChanges by mutableStateOf(false)

    /** Field to focus after a save attempt that failed a check; [focusTick] re-triggers the same field. */
    var focusField by mutableStateOf<MemoryEditorField?>(null)
    var focusTick by mutableIntStateOf(0)

    val isNew: Boolean get() = original == null

    fun tagList(): List<String> = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        fun forNew(namespace: String = "user"): MemoryEditorState = MemoryEditorState(null, namespace, "", "", "")

        fun forRecord(record: MemoryRecord): MemoryEditorState = MemoryEditorState(
            original = record,
            namespace = record.namespace,
            key = record.key,
            valueText = prettyValue(record.value),
            tagsText = record.tags.joinToString(", "),
        )
    }
}

/** A memory that already exists on the phone and is also in the file being imported (board 3b). */
data class MemoryClash(val incoming: MemoryRecord, val mine: MemoryRecord, val identical: Boolean)

/** A parsed backup file waiting for the user's clash choice. */
data class MemoryImportPreview(val rawJson: String, val total: Int, val clashes: List<MemoryClash>)

/**
 * State holder for the Memory Store screens. It reads and writes only through
 * [MemoryStoreRepository] (AppGraph.memoryStore); live checks run on Dispatchers.Default.
 */
@Stable
class MemoryStoreState(
    private val repo: MemoryStoreRepository,
    private val scope: CoroutineScope,
) {
    val stack = mutableStateListOf<MemoryRoute>(MemoryRoute.Home)
    val route: MemoryRoute get() = stack.last()

    var records by mutableStateOf<List<MemoryRecord>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set
    var removed by mutableStateOf<List<MemoryRemovedEntry>>(emptyList())
        private set
    var namespaceFilter by mutableStateOf<String?>(null)

    var record by mutableStateOf<MemoryRecord?>(null)
        private set
    var history by mutableStateOf<List<MemoryHistoryEntry>>(emptyList())
        private set
    var editor by mutableStateOf<MemoryEditorState?>(null)
        private set
    var overlay by mutableStateOf<MemoryOverlay?>(null)
    var importPreview by mutableStateOf<MemoryImportPreview?>(null)
    var importPolicy by mutableStateOf(MemoryImportConflictPolicy.REJECT_ON_CONFLICT)
    var busy by mutableStateOf(false)
        private set

    private val snackChannel = Channel<MemorySnack>(Channel.BUFFERED)
    val snacks: Flow<MemorySnack> = snackChannel.receiveAsFlow()

    /** Namespaces that exist, for the FilterChip row (re-review N2). */
    val namespaces: List<String> get() = records.map { it.namespace }.distinct().sorted()

    val visibleRecords: List<MemoryRecord>
        get() = namespaceFilter?.let { ns -> records.filter { it.namespace == ns } } ?: records

    /** Follows the store; call once from a LaunchedEffect. */
    suspend fun observe() = coroutineScope {
        launch { repo.observeRemoved().collect { removed = it } }
        repo.observeActive().collect { list ->
            records = list
            loaded = true
            if (namespaceFilter != null && list.none { it.namespace == namespaceFilter }) namespaceFilter = null
            val open = record
            if (open != null && route is MemoryRoute.Record) reloadRecord(open.recordId)
        }
    }

    /** Pops one level. Returns false at the top, so the caller can close the Memory Store. */
    fun back(): Boolean {
        if (overlay != null) {
            overlay = null
            return true
        }
        if (importPreview != null) {
            importPreview = null
            return true
        }
        if (stack.size <= 1) return false
        val leaving = stack.removeAt(stack.lastIndex)
        if (leaving is MemoryRoute.Edit || leaving is MemoryRoute.Add) editor = null
        (stack.last() as? MemoryRoute.Record)?.let { scope.launch { reloadRecord(it.recordId) } }
        return true
    }

    fun openRecord(recordId: String) {
        record = null
        history = emptyList()
        stack.add(MemoryRoute.Record(recordId))
        scope.launch { reloadRecord(recordId) }
    }

    fun openDeleted() {
        stack.add(MemoryRoute.Deleted)
    }

    fun openAdd() {
        editor = MemoryEditorState.forNew(namespaceFilter ?: namespaces.firstOrNull() ?: "user")
        stack.add(MemoryRoute.Add)
    }

    fun openEdit() {
        val rec = record ?: return
        editor = MemoryEditorState.forRecord(rec)
        stack.add(MemoryRoute.Edit(rec.recordId))
    }

    /** Back to the record after the Saved receipt. */
    fun finishSaved() {
        back()
    }

    private suspend fun reloadRecord(recordId: String) {
        record = (repo.get(recordId, includeTombstones = true) as? MemoryResult.Success)?.value
        history = repo.history(recordId)
    }

    fun expiryOf(record: MemoryRecord) = repo.expiryOf(record)

    // ---- Live checks and save (boards 4, 4b, 5) ----

    /**
     * Runs checks 1 to 3 about 300 ms after the user stops typing, off the main thread. Reads the
     * fields through snapshotFlow, never during composition. Call from a LaunchedEffect keyed on [ed].
     */
    suspend fun runLiveChecks(ed: MemoryEditorState) {
        snapshotFlow { listOf(ed.namespace, ed.key, ed.value.text.toString(), ed.tags) }
            .collectLatest {
                delay(LIVE_CHECK_DEBOUNCE_MS)
                ed.checks = withContext(Dispatchers.Default) { preflight(ed) }
            }
    }

    private fun preflight(ed: MemoryEditorState): List<MemoryCheckResult> = repo.preflight(
        namespace = ed.namespace.trim(),
        key = ed.key,
        valueText = ed.value.text.toString(),
        tags = ed.tagList(),
        ttlSeconds = ed.original?.ttlSeconds,
        recordId = ed.original?.recordId,
    )

    /** Save never greys out: it reruns the checks and sends focus to the first failure (note n4). */
    fun save() {
        val ed = editor ?: return
        if (ed.saving) return
        scope.launch {
            ed.saveError = null
            val results = withContext(Dispatchers.Default) { preflight(ed) }
            ed.checks = results
            val firstProblem = results.firstOrNull { it.state != MemoryCheckState.PASSED }
            if (firstProblem != null) {
                ed.focusField = fieldFor(firstProblem)
                ed.focusTick++
                return@launch
            }
            val value: JsonElement = MemoryCanonicalizer.strictJson.parseToJsonElement(ed.value.text.toString())
            ed.saving = true
            val original = ed.original
            val result = if (original == null) {
                repo.create(
                    MemoryCreateRequest(
                        namespace = ed.namespace.trim(),
                        key = ed.key,
                        value = value,
                        tags = ed.tagList(),
                        ttlSeconds = null,
                        sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                        sourceRef = SOURCE_REF,
                        actorRole = ACTOR,
                    ),
                )
            } else {
                repo.manualEdit(
                    MemoryManualEditRequest(
                        recordId = original.recordId,
                        expectedVersion = original.version,
                        namespace = ed.namespace.trim(),
                        key = ed.key,
                        value = value,
                        tags = ed.tagList(),
                        ttlSeconds = original.ttlSeconds,
                        actorRole = ACTOR,
                        sourceRef = SOURCE_REF,
                    ),
                )
            }
            ed.saving = false
            when (result) {
                is MemoryResult.Success -> {
                    val saved = result.value
                    editor = null
                    stack.removeAt(stack.lastIndex)
                    if (original == null) stack.add(MemoryRoute.Record(saved.recordId))
                    record = saved
                    history = repo.history(saved.recordId)
                    stack.add(MemoryRoute.Saved(saved, isNew = original == null))
                }
                is MemoryResult.Failure -> {
                    ed.saveError = humanMessage(result.failure)
                    ed.checks = withContext(Dispatchers.Default) { preflight(ed) }
                    ed.focusField = if (result.failure.code == MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY) MemoryEditorField.KEY else MemoryEditorField.VALUE
                    ed.focusTick++
                }
            }
        }
    }

    private fun fieldFor(check: MemoryCheckResult): MemoryEditorField {
        if (check.check == MemoryCheck.G3_REPEAT) return MemoryEditorField.VALUE
        val msg = check.message.orEmpty()
        return when {
            "in value" in msg || msg.startsWith("Value") || "'value'" in msg -> MemoryEditorField.VALUE
            "namespace" in msg -> MemoryEditorField.NAMESPACE
            "'key'" in msg || msg.endsWith("in key") -> MemoryEditorField.KEY
            "tag" in msg -> MemoryEditorField.TAGS
            else -> MemoryEditorField.VALUE
        }
    }

    // ---- Delete, restore, purge (boards 2b, 2c) ----

    fun askDelete() {
        record?.let { overlay = MemoryOverlay.ConfirmDelete(it) }
    }

    /** Delete is undoable: the memory moves to Deleted and the snackbar offers Undo (re-review N5). */
    fun confirmDelete(target: MemoryRecord) {
        overlay = null
        scope.launch {
            when (val res = repo.softDelete(target.recordId, target.version, ACTOR)) {
                is MemoryResult.Success -> {
                    val tomb = res.value
                    while (stack.size > 1 && stack.last() != MemoryRoute.Home) stack.removeAt(stack.lastIndex)
                    record = null
                    snackChannel.send(
                        MemorySnack("Deleted ${target.key}. It is in Deleted.", "Undo") {
                            scope.launch { restoreQuietly(tomb) }
                        },
                    )
                }
                is MemoryResult.Failure -> snackChannel.send(MemorySnack(humanMessage(res.failure)))
            }
        }
    }

    private suspend fun restoreQuietly(tomb: MemoryRecord) {
        when (val res = repo.restore(tomb.recordId, tomb.version, ACTOR)) {
            is MemoryResult.Success -> snackChannel.send(MemorySnack("Brought back ${tomb.key}."))
            is MemoryResult.Failure -> snackChannel.send(MemorySnack(humanMessage(res.failure)))
        }
    }

    fun restore(entry: MemoryRemovedEntry) {
        scope.launch {
            when (val res = repo.restore(entry.record.recordId, entry.record.version, ACTOR)) {
                is MemoryResult.Success -> snackChannel.send(MemorySnack("Restored ${entry.record.key}."))
                is MemoryResult.Failure -> snackChannel.send(MemorySnack(humanMessage(res.failure)))
            }
        }
    }

    fun askPurge(entries: List<MemoryRemovedEntry>) {
        if (entries.isEmpty()) return
        val label = if (entries.size == 1) entries.single().record.key else "all ${entries.size}"
        overlay = MemoryOverlay.ConfirmPurge(entries.map { it.record.recordId }, label)
    }

    /** Runs only after the AlertDialog: the broker logs a pre-approved receipt instead of asking twice. */
    fun confirmPurge(recordIds: List<String>) {
        overlay = null
        scope.launch {
            when (val res = repo.purge(recordIds, ACTOR, confirmedInApp = true)) {
                is MemoryResult.Success -> snackChannel.send(
                    MemorySnack(if (res.value == 1) "Purged 1 memory for good." else "Purged ${res.value} memories for good."),
                )
                is MemoryResult.Failure -> snackChannel.send(MemorySnack(humanMessage(res.failure)))
            }
        }
    }

    // ---- Backup and restore from a file (boards 3, 3b) ----

    fun openBackup() {
        importPreview = null
        overlay = MemoryOverlay.Backup
    }

    /** Writes the export bundle to a SAF CreateDocument uri. */
    fun export(resolver: ContentResolver, uri: Uri) {
        scope.launch {
            busy = true
            val count = records.size
            val outcome = runCatching {
                val json = repo.exportBundleJson()
                withContext(Dispatchers.IO) {
                    resolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("Could not open the file")
                }
            }
            busy = false
            overlay = null
            snackChannel.send(
                MemorySnack(
                    outcome.fold(
                        { "Saved $count ${if (count == 1) "memory" else "memories"} to the file." },
                        { "Could not save the file: ${it.message ?: it.javaClass.simpleName}" },
                    ),
                ),
            )
        }
    }

    /** Reads a SAF OpenDocument uri and works out the clashes before anything is written. */
    fun readImport(resolver: ContentResolver, uri: Uri) {
        scope.launch {
            busy = true
            val raw = runCatching {
                withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readNBytesCompat(MemoryCanonicalizer.MAX_BUNDLE_BYTES + 1)
                        String(bytes, Charsets.UTF_8)
                    } ?: error("Could not open the file")
                }
            }
            val text = raw.getOrElse {
                busy = false
                snackChannel.send(MemorySnack("Could not read the file: ${it.message ?: it.javaClass.simpleName}"))
                return@launch
            }
            val parsed = withContext(Dispatchers.Default) { MemoryCanonicalizer.parseAndVerifyBundle(text) }
            when (parsed) {
                is MemoryResult.Failure -> {
                    busy = false
                    snackChannel.send(MemorySnack("This file is not a Lattice memory backup: ${parsed.failure.message}"))
                }
                is MemoryResult.Success -> {
                    val all = repo.list(includeTombstones = true)
                    val byId = all.associateBy { it.recordId }
                    val activeByKey = all.filter { it.active }.associateBy { it.namespace to it.key }
                    val clashes = parsed.value.records.mapNotNull { incoming ->
                        val mine = byId[incoming.recordId]
                            ?: activeByKey[incoming.namespace to incoming.key]?.takeIf { incoming.active }
                        mine?.let { MemoryClash(incoming, it, it.provenance.stateHash == incoming.provenance.stateHash && it.recordId == incoming.recordId) }
                    }
                    importPreview = MemoryImportPreview(text, parsed.value.records.size, clashes)
                    busy = false
                }
            }
        }
    }

    fun importNow() {
        val preview = importPreview ?: return
        scope.launch {
            busy = true
            val res = repo.importBundle(preview.rawJson, importPolicy, ACTOR)
            busy = false
            when (res) {
                is MemoryResult.Success -> {
                    importPreview = null
                    overlay = null
                    val r = res.value
                    snackChannel.send(MemorySnack("Imported: ${r.importedCount} added, ${r.overwrittenCount} replaced, ${r.skippedCount} kept as they were."))
                }
                is MemoryResult.Failure -> snackChannel.send(
                    MemorySnack(
                        if (res.failure.code == MemoryErrorCode.ERR_IMPORT_CONFLICT) {
                            "Nothing was imported: a memory already exists. Change the clash setting and try again."
                        } else {
                            "Nothing was imported. ${humanMessage(res.failure)}"
                        },
                    ),
                )
            }
        }
    }

    companion object {
        const val LIVE_CHECK_DEBOUNCE_MS = 300L
        const val ACTOR = "user"
        const val SOURCE_REF = "memory_editor"
    }
}

/** Pretty JSON for the value well and the editor. */
fun prettyValue(value: JsonElement): String =
    MemoryCanonicalizer.prettyJson.encodeToString(JsonElement.serializer(), MemoryCanonicalizer.canonicalizeElement(value))

/** A failure in words a person can act on. The error code stays secondary. */
fun humanMessage(f: MemoryFailure): String = when (f.code) {
    MemoryErrorCode.ERR_VERSION_CONFLICT -> "This memory changed since you opened it. Go back and open it again."
    MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY -> "Another memory already uses this namespace and key."
    MemoryErrorCode.ERR_RECORD_NOT_FOUND -> "That memory is no longer here."
    MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION -> "It has a placeholder in it: ${f.message}"
    MemoryErrorCode.ERR_STATE_OSCILLATION -> "This is the same change that failed last time. Change the value first."
    MemoryErrorCode.ERR_CONFIRMATION_REQUIRED -> "Not confirmed, so nothing was deleted."
    else -> "${f.message} (${f.code.name})"
}

/** InputStream.readNBytes exists only from API 33; this reads up to [limit] bytes on any level. */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (total < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - total))
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
    }
    return out.toByteArray()
}

/** One line of a value diff. */
data class MemoryDiffLine(val kind: Kind, val text: String) {
    enum class Kind { SAME, REMOVED, ADDED }
}

/** Line diff (LCS) between two texts for the Changes view and clash rows. Null when too long to compare. */
fun memoryLineDiff(before: String, after: String, maxLines: Int = 400): List<MemoryDiffLine>? {
    val a = before.lines()
    val b = after.lines()
    if (a.size > maxLines || b.size > maxLines) return null
    val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) {
        for (j in b.indices.reversed()) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
    }
    val out = ArrayList<MemoryDiffLine>()
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        when {
            a[i] == b[j] -> { out += MemoryDiffLine(MemoryDiffLine.Kind.SAME, a[i]); i++; j++ }
            lcs[i + 1][j] >= lcs[i][j + 1] -> { out += MemoryDiffLine(MemoryDiffLine.Kind.REMOVED, a[i]); i++ }
            else -> { out += MemoryDiffLine(MemoryDiffLine.Kind.ADDED, b[j]); j++ }
        }
    }
    while (i < a.size) out += MemoryDiffLine(MemoryDiffLine.Kind.REMOVED, a[i++])
    while (j < b.size) out += MemoryDiffLine(MemoryDiffLine.Kind.ADDED, b[j++])
    return out
}
