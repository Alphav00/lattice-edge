package dev.lattice.edge.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.memory.WikiPages
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemoryWiki
import dev.lattice.edge.memory.WikiPage
import dev.lattice.edge.ui.MarkdownContent
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.theme.CodeStyle
import kotlinx.coroutines.launch

/**
 * A new wiki page draft: from a missing `[[slug]]` link, or a scratch note promoted to the wiki.
 * [localOnly] is the editor's default for "Keep on this phone" (on for a private note).
 */
data class WikiDraft(val slug: String = "", val title: String = "", val body: String = "", val localOnly: Boolean = false)

/** "garden-plan" as "Garden plan", for a page created from a link. */
internal fun titleFromSlug(slug: String): String =
    slug.replace('-', ' ').trim().replaceFirstChar { it.uppercaseChar() }

/**
 * Where Memory > Wiki is: the page list, one page, or the editor. Encoded as text so the stack
 * survives rotation: "list", "page:<slug>", "edit:<slug>", "new".
 */
private object WikiRoute {
    const val LIST = "list"
    const val NEW = "new"
    fun page(slug: String) = "page:$slug"
    fun edit(slug: String) = "edit:$slug"
}

/**
 * Memory > Wiki: Chi's pages (Memory Store namespace `wiki`). The page view renders markdown with the
 * chat renderer and lists the page's `[[slug]]` links: an existing target opens, a missing one offers
 * "Create page". The editor has title, body, "Use in chat" and "Keep on this phone"; a save the gates
 * refuse shows the gate's message. History opens the Memory record screen ([onOpenRecord]).
 * [draft], when set, opens a new page prefilled with it; [onDraftUsed] clears it. [openSlug], when
 * set, opens that page over the list (Back from History); [onOpenSlugUsed] clears it.
 */
@Composable
fun WikiScreen(
    wiki: WikiPages,
    onBack: () -> Unit,
    onOpenRecord: (recordId: String, slug: String) -> Unit,
    draft: WikiDraft? = null,
    onDraftUsed: () -> Unit = {},
    openSlug: String? = null,
    onOpenSlugUsed: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val pages by remember { wiki.observe() }.collectAsStateWithLifecycle(initialValue = null)
    val snackbar = remember { SnackbarHostState() }
    val stack = rememberSaveable(saver = listSaverOfStrings()) { mutableStateListOf(WikiRoute.LIST) }
    // The new-page draft: kept across rotation as three strings and a flag.
    var draftSlug by rememberSaveable { mutableStateOf("") }
    var draftTitle by rememberSaveable { mutableStateOf("") }
    var draftBody by rememberSaveable { mutableStateOf("") }
    var draftLocalOnly by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun openNew(d: WikiDraft) {
        draftSlug = d.slug
        draftTitle = d.title
        draftBody = d.body
        draftLocalOnly = d.localOnly
        error = null
        stack.add(WikiRoute.NEW)
    }

    LaunchedEffect(openSlug) {
        if (openSlug != null) {
            if (stack.last() != WikiRoute.page(openSlug)) stack.add(WikiRoute.page(openSlug))
            onOpenSlugUsed()
        }
    }

    LaunchedEffect(draft) {
        if (draft != null) {
            openNew(draft)
            onDraftUsed()
        }
    }

    val back: () -> Unit = {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            error = null
        } else {
            onBack()
        }
    }
    BackHandler(onBack = back)

    val route = stack.last()
    val byslug = pages.orEmpty().associateBy { it.slug }
    when {
        route == WikiRoute.LIST -> WikiListContent(
            pages = pages.orEmpty(),
            onBack = back,
            onOpen = { stack.add(WikiRoute.page(it.slug)) },
            onAdd = { openNew(WikiDraft()) },
            snackbarHost = { SnackbarHost(snackbar) },
        )
        route.startsWith("page:") -> {
            val slug = route.removePrefix("page:")
            val page = byslug[slug]
            if (page == null) {
                // Deleted elsewhere: go back to the list once the pages are loaded.
                LaunchedEffect(pages) { if (pages != null) back() }
            } else {
                WikiPageContent(
                    page = page,
                    existing = byslug.keys,
                    onBack = back,
                    onEdit = {
                        error = null
                        stack.add(WikiRoute.edit(page.slug))
                    },
                    onHistory = { onOpenRecord(page.record.recordId, page.slug) },
                    onDelete = {
                        scope.launch {
                            when (val res = wiki.delete(page)) {
                                is MemoryResult.Success -> {
                                    back()
                                    snackbar.showSnackbar("Deleted ${page.title}. It is in Memory > Deleted.")
                                }
                                is MemoryResult.Failure -> snackbar.showSnackbar(humanMessage(res.failure))
                            }
                        }
                    },
                    onLink = { target ->
                        if (target in byslug) stack.add(WikiRoute.page(target))
                        else openNew(WikiDraft(slug = target, title = titleFromSlug(target)))
                    },
                    snackbarHost = { SnackbarHost(snackbar) },
                )
            }
        }
        else -> {
            val editing = if (route.startsWith("edit:")) byslug[route.removePrefix("edit:")] else null
            if (route.startsWith("edit:") && editing == null) {
                LaunchedEffect(pages) { if (pages != null) back() }
            } else {
                WikiEditorContent(
                    page = editing,
                    initialSlug = draftSlug,
                    initialTitle = draftTitle,
                    initialBody = draftBody,
                    initialLocalOnly = draftLocalOnly,
                    error = error,
                    saving = saving,
                    onBack = back,
                    onSave = { slug, title, body, inChat, localOnly ->
                        if (!saving) {
                            saving = true
                            error = null
                            scope.launch {
                                try {
                                    when (val res = wiki.save(editing, slug, title, body, inChat, localOnly)) {
                                        is MemoryResult.Success -> {
                                            val saved = MemoryWiki.pageOf(res.value)
                                            stack.removeAt(stack.lastIndex)
                                            if (editing == null && saved != null) stack.add(WikiRoute.page(saved.slug))
                                        }
                                        is MemoryResult.Failure -> error = humanMessage(res.failure)
                                    }
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

/** A saver for the route stack (a list of strings). */
private fun listSaverOfStrings() = listSaver<SnapshotStateList<String>, String>(
    save = { it.toList() },
    restore = { mutableStateListOf<String>().apply { addAll(it) } },
)

@Composable
private fun WikiListContent(
    pages: List<WikiPage>,
    onBack: () -> Unit,
    onOpen: (WikiPage) -> Unit,
    onAdd: () -> Unit,
    snackbarHost: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar("Wiki", onBack) },
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(cs.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                MemoryButton("New page", onAdd, Modifier.fillMaxWidth(), filled = true)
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
            item(key = "intro") {
                Text(
                    "Pages you write. Link one page to another with [[page-name]]. Pages with \"Use in chat\" on " +
                        "go into chats as a title and a short excerpt; ones kept on this phone never reach a web or MCP tool.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
            }
            if (pages.isEmpty()) {
                item(key = "empty") { Text("No pages yet.", style = MaterialTheme.typography.titleMedium, color = cs.onSurface) }
            }
            items(pages, key = { it.record.recordId }) { p -> WikiRow(p) { onOpen(p) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WikiRow(page: WikiPage, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(panelColor(), RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(page.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(MemoryWiki.excerpt(page.body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        WikiTags(page)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WikiTags(page: WikiPage) {
    if (!page.inChat && !page.localOnly) return
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (page.inChat) MemoryStatusPill(MemoryMark.PASSED, "in chat")
        if (page.localOnly) MemoryStatusPill(MemoryMark.PASSED, "local-only")
    }
}

@Composable
private fun WikiPageContent(
    page: WikiPage,
    existing: Set<String>,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onHistory: () -> Unit,
    onDelete: () -> Unit,
    onLink: (String) -> Unit,
    snackbarHost: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.surface,
        topBar = {
            MemoryTopBar(page.title, onBack) {
                TextButton(onClick = onEdit, modifier = Modifier.heightIn(min = 48.dp)) { Text("Edit") }
            }
        },
        snackbarHost = snackbarHost,
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(page.slug, style = CodeStyle, color = cs.onSurfaceVariant)
            WikiTags(page)
            Spacer(Modifier.height(12.dp))
            MarkdownContent(page.body, cs.onSurface, MaterialTheme.typography.bodyLarge, Modifier.fillMaxWidth())
            if (page.links.isNotEmpty()) {
                MemorySectionLabel("Links on this page")
                page.links.forEach { target ->
                    val there = target in existing
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = { onLink(target) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (there) "Open $target" else "Create page $target",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                        )
                    }
                }
            }
            MemorySectionLabel("Page")
            Row {
                MemoryButton("History", onHistory)
                Spacer(Modifier.width(8.dp))
                MemoryButton("Delete", onDelete)
            }
        }
    }
}

@Composable
private fun WikiEditorContent(
    page: WikiPage?,
    initialSlug: String,
    initialTitle: String,
    initialBody: String,
    initialLocalOnly: Boolean,
    error: String?,
    saving: Boolean,
    onBack: () -> Unit,
    onSave: (slug: String, title: String, body: String, inChat: Boolean, localOnly: Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val key = page?.record?.recordId ?: "new:$initialSlug"
    var title by rememberSaveable(key) { mutableStateOf(page?.title ?: initialTitle) }
    var slug by rememberSaveable(key) { mutableStateOf(page?.slug ?: initialSlug) }
    // A new page's name follows the title until Chi types one.
    var slugTouched by rememberSaveable(key) { mutableStateOf(page != null || initialSlug.isNotEmpty()) }
    var body by rememberSaveable(key) { mutableStateOf(page?.body ?: initialBody) }
    var inChat by rememberSaveable(key) { mutableStateOf(page?.inChat ?: false) }
    var localOnly by rememberSaveable(key) { mutableStateOf(page?.localOnly ?: initialLocalOnly) }
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar(if (page == null) "New page" else "Edit ${page.title}", onBack) },
        bottomBar = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLow)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                error?.let {
                    Text("Not saved. $it", style = MaterialTheme.typography.bodySmall, color = cs.error)
                    Spacer(Modifier.height(8.dp))
                }
                MemoryButton(
                    if (saving) "Saving" else "Save page",
                    { onSave(slug.trim(), title.trim(), body, inChat, localOnly) },
                    Modifier.fillMaxWidth(),
                    filled = true,
                )
            }
        },
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = {
                    title = it.take(MemoryWiki.TITLE_MAX_CHARS)
                    if (!slugTouched) slug = MemoryWiki.slugify(title)
                },
                label = { Text("Title") },
                singleLine = true,
                shape = RectangleShape,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = slug,
                onValueChange = {
                    slug = it.lowercase().take(MemoryWiki.SLUG_MAX_CHARS)
                    slugTouched = true
                },
                label = { Text("Page name") },
                supportingText = {
                    Text(if (page == null) "Other pages link here with [[$slug]]" else "Links use [[$slug]]; the name of a saved page stays")
                },
                enabled = page == null,
                singleLine = true,
                textStyle = CodeStyle.copy(color = cs.onSurface),
                shape = RectangleShape,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                label = { Text("Page (markdown)") },
                shape = RectangleShape,
                modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
            )
            Spacer(Modifier.height(8.dp))
            WikiSwitchRow("Use in chat", "The title and the first ${MemoryWiki.EXCERPT_MAX_CHARS} characters go into chats.", inChat) { inChat = it }
            WikiSwitchRow("Keep on this phone", "Tagged local-only: never sent to a web or MCP tool.", localOnly) { localOnly = it }
        }
    }
}

/** One toggleable row, so TalkBack reads the label with the switch. */
@Composable
private fun WikiSwitchRow(label: String, help: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            Text(help, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
