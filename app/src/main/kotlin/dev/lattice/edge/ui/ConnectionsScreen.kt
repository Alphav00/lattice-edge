package dev.lattice.edge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.mcp.McpAuth
import dev.lattice.edge.mcp.McpConnectResult
import dev.lattice.edge.mcp.McpRegistry
import dev.lattice.edge.mcp.McpSecretNames
import dev.lattice.edge.mcp.McpServerConfig
import dev.lattice.edge.mcp.McpStatus
import dev.lattice.edge.mcp.McpNaming
import dev.lattice.edge.mcp.QualifiedMcpTool
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.theme.CodeStyle
import kotlinx.coroutines.launch
import java.util.UUID
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.InstrumentSize

/** Share-activity-log state at the bottom of the Connections page (Step 6 wires the collector). */
data class DebugShareUi(
    val on: Boolean = false,
    /** Server id to name, for the server picker. */
    val serverOptions: List<Pair<String, String>> = emptyList(),
    val serverId: String = "",
    /** Server tool name to qualified label, for the write-tool picker. */
    val toolOptions: List<Pair<String, String>> = emptyList(),
    val tool: String = "",
    /** Show the server and tool pickers while the switch is still off (after a tap on it). */
    val showPickers: Boolean = false,
)

/** Everything the Connections list shows. */
data class ConnectionsUi(
    val servers: List<McpRegistry.ServerState> = emptyList(),
    val debug: DebugShareUi = DebugShareUi(),
)

/** Callbacks from the Connections list. */
class ConnectionsActions(
    val onClose: () -> Unit = {},
    val onAdd: () -> Unit = {},
    val onEdit: (McpServerConfig) -> Unit = {},
    val onRemove: (String) -> Unit = {},
    val onRetry: (String) -> Unit = {},

    val onShowTools: (String) -> Unit = {},
    val onReadOn: (String, Boolean) -> Unit = { _, _ -> },
    val onWriteOn: (String, Boolean) -> Unit = { _, _ -> },
    val onDebugShare: (Boolean) -> Unit = {},
    val onDebugServer: (String) -> Unit = {},
    val onDebugTool: (String) -> Unit = {},
)

/** Sign-in choices on the Add server screen. */
enum class AuthMode(val label: String) {
    NONE("None"),
    TOKEN("Token"),
    CLOUDFLARE("Cloudflare"),
}

sealed interface TestStatus {
    data object Idle : TestStatus
    data object Checking : TestStatus
    data class Done(val ok: Boolean, val text: String) : TestStatus
}

/** The Add / Edit server form state. Secret fields start blank when editing; blank keeps the saved secret. */
data class AddServerUi(
    val serverId: String? = null,
    val name: String = "",
    val url: String = "",
    val authMode: AuthMode = AuthMode.NONE,
    val token: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val hasSavedToken: Boolean = false,
    val hasSavedCf: Boolean = false,
    val busy: Boolean = false,
    val status: TestStatus = TestStatus.Idle,
    val error: String? = null,
) {
    val editing: Boolean get() = serverId != null
    val title: String get() = if (editing) "Edit server" else "Add server"
    val canSave: Boolean get() = !busy && name.isNotBlank() && url.isNotBlank()
    val canTest: Boolean get() = !busy && url.isNotBlank()
}

/** Callbacks from the Add / Edit server form. */
class AddServerActions(
    val onClose: () -> Unit = {},
    val onName: (String) -> Unit = {},
    val onUrl: (String) -> Unit = {},
    val onAuthMode: (AuthMode) -> Unit = {},
    val onToken: (String) -> Unit = {},
    val onClientId: (String) -> Unit = {},
    val onClientSecret: (String) -> Unit = {},
    val onTest: () -> Unit = {},
    val onSave: () -> Unit = {},
)

/** One tool row in Show tools. */
data class ShowTool(
    val name: String,
    val description: String,
    val example: String,
    /** The server's own tool name (what [McpServerConfig.readTools] stores). */
    val serverToolName: String = "",
    /** The user may switch this tool between Read and Write (the server did not label it). */
    val switchable: Boolean = false,
    /** The name reads like a look-up tool ([McpNaming.looksLikeRead]): shown as a hint, never applied on its own. */
    val suggestRead: Boolean = false,
)

/** The Show tools screen state for one server. */
data class ShowToolsUi(
    val serverName: String = "",
    val readTools: List<ShowTool> = emptyList(),
    val writeTools: List<ShowTool> = emptyList(),
) {
    companion object {
        private fun row(t: QualifiedMcpTool) = ShowTool(
            name = t.spec.name,
            description = t.spec.description,
            example = t.exampleJson,
            serverToolName = t.serverToolName,
            switchable = !t.labeled,
            suggestRead = !t.isRead && !t.labeled && McpNaming.looksLikeRead(t.serverToolName),
        )

        fun of(state: McpRegistry.ServerState): ShowToolsUi = ShowToolsUi(
            serverName = state.config.name,
            readTools = state.tools.filter { it.isRead }.map { row(it) },
            writeTools = state.tools.filter { !it.isRead }.map { row(it) },
        )
    }
}

/** Callbacks from the Show tools screen. */
class ShowToolsActions(
    val onClose: () -> Unit = {},
    /** Marks one tool Read (true) or Write (false), by its server tool name. */
    val onToolRead: (String, Boolean) -> Unit = { _, _ -> },
)

/**
 * Connections: the user's MCP servers, reached from Settings. A server card shows its status,
 * its Read and Write switches and Show tools / Remove. The + button opens the Add server form.
 * The activity-log share switch sits at the bottom of the list.
 */
@Composable
fun ConnectionsScreen(graph: AppGraph, onClose: () -> Unit) {
    val servers by graph.mcpRegistry.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    var debugPickers by rememberSaveable { mutableStateOf(false) }
    var debugConfirm by rememberSaveable { mutableStateOf(false) }
    var editor by remember { mutableStateOf<AddServerUi?>(null) }
    var toolsServerId by rememberSaveable { mutableStateOf<String?>(null) }
    val toolsServer = servers.firstOrNull { it.config.id == toolsServerId }

    fun openEditor(config: McpServerConfig?) {
        editor = if (config == null) AddServerUi()
        else AddServerUi(
            serverId = config.id,
            name = config.name,
            url = config.url,
            authMode = when (config.auth) {
                McpAuth.None -> AuthMode.NONE
                is McpAuth.Bearer -> AuthMode.TOKEN
                is McpAuth.CfAccess -> AuthMode.CLOUDFLARE
            },
            hasSavedToken = config.auth is McpAuth.Bearer,
            hasSavedCf = config.auth is McpAuth.CfAccess,
        )
    }

    fun buildConfig(ui: AddServerUi, serverId: String): Pair<McpServerConfig, Map<String, String>> {
        val secrets = LinkedHashMap<String, String>()
        val auth = when (ui.authMode) {
            AuthMode.NONE -> McpAuth.None
            AuthMode.TOKEN -> {
                val key = McpSecretNames.tokenKey(serverId)
                if (ui.token.isNotBlank()) secrets[key] = ui.token.trim()
                McpAuth.Bearer(key)
            }
            AuthMode.CLOUDFLARE -> {
                val idKey = McpSecretNames.cfIdKey(serverId)
                val secretKey = McpSecretNames.cfSecretKey(serverId)
                if (ui.clientId.isNotBlank()) secrets[idKey] = ui.clientId.trim()
                if (ui.clientSecret.isNotBlank()) secrets[secretKey] = ui.clientSecret.trim()
                McpAuth.CfAccess(idKey, secretKey)
            }
        }
        val existing = servers.firstOrNull { it.config.id == ui.serverId }?.config
        val config = McpServerConfig(
            id = serverId,
            name = ui.name.trim(),
            url = ui.url.trim(),
            auth = auth,
            readOn = existing?.readOn ?: true,
            writeOn = existing?.writeOn ?: false,
        )
        return config to secrets
    }

    fun validate(ui: AddServerUi): String? = when (ui.authMode) {
        AuthMode.NONE -> null
        AuthMode.TOKEN -> if (ui.token.isBlank() && !ui.hasSavedToken) "Enter a token." else null
        AuthMode.CLOUDFLARE -> {
            val anyBlank = ui.clientId.isBlank() || ui.clientSecret.isBlank()
            val anyFilled = ui.clientId.isNotBlank() || ui.clientSecret.isNotBlank()
            if (ui.hasSavedCf && !anyFilled) null
            else if (ui.hasSavedCf && anyBlank) "Enter both Client ID and Client secret, or leave both blank to keep the saved ones."
            else if (anyBlank) "Enter the Client ID and Client secret." else null
        }
    }

    fun runTest() {
        val ui = editor ?: return
        val id = ui.serverId ?: "draft"
        val (config, draft) = buildConfig(ui, id)
        editor = ui.copy(busy = true, error = null, status = TestStatus.Checking)
        scope.launch {
            val result = graph.mcpRegistry.testConnection(config, draft)
            val done = when (result) {
                is McpConnectResult.Connected -> TestStatus.Done(
                    true,
                    if (result.tools.size == 1) "Connected · 1 tool" else "Connected · ${result.tools.size} tools",
                )
                is McpConnectResult.Failed -> TestStatus.Done(false, failureLabel(result.status))
            }
            editor = editor?.takeIf { it === ui || it.serverId == ui.serverId }?.copy(busy = false, status = done)
        }
    }

    fun save() {
        val ui = editor ?: return
        val problem = validate(ui)
        if (problem != null) {
            editor = ui.copy(error = problem)
            return
        }
        val id = ui.serverId ?: UUID.randomUUID().toString().take(8)
        val (config, secrets) = buildConfig(ui, id)
        editor = ui.copy(busy = true, error = null)
        scope.launch {
            graph.mcpRegistry.addServer(config, secrets)
            editor = null
        }
    }

    BackHandler {
        when {
            editor != null -> editor = null
            toolsServer != null -> toolsServerId = null
            else -> onClose()
        }
    }

    if (debugConfirm) {
        val target = servers.firstOrNull { it.config.id == settings.debugShareServerId }
        val serverName = target?.config?.name ?: settings.debugShareServerId
        val toolLabel = target?.writeTools?.firstOrNull { it.serverToolName == settings.debugShareTool }?.spec?.name ?: settings.debugShareTool
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = { debugConfirm = false },
            title = { Text("Share activity log?") },
            text = { Text("Send the app's activity log to $serverName/$toolLabel? Screen text is redacted.") },
            confirmButton = {
                TextButton(onClick = {
                    debugConfirm = false
                    scope.launch { graph.settings.setDebugShare(true, settings.debugShareServerId, settings.debugShareTool) }
                }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { debugConfirm = false }) { Text("Cancel") } },
        )
    }

    val currentEditor = editor
    if (currentEditor != null) {
        AddServerContent(
            ui = currentEditor,
            actions = AddServerActions(
                onClose = { editor = null },
                onName = { v -> editor = editor?.copy(name = v, error = null) },
                onUrl = { v -> editor = editor?.copy(url = v, error = null) },
                onAuthMode = { v -> editor = editor?.copy(authMode = v, error = null, status = TestStatus.Idle) },
                onToken = { v -> editor = editor?.copy(token = v, error = null) },
                onClientId = { v -> editor = editor?.copy(clientId = v, error = null) },
                onClientSecret = { v -> editor = editor?.copy(clientSecret = v, error = null) },
                onTest = ::runTest,
                onSave = ::save,
            ),
        )
        return
    }

    if (toolsServer != null) {
        ShowToolsContent(
            ui = ShowToolsUi.of(toolsServer),
            actions = ShowToolsActions(
                onClose = { toolsServerId = null },
                onToolRead = { tool, read -> scope.launch { graph.mcpRegistry.setToolRead(toolsServer.config.id, tool, read) } },
            ),
        )
        return
    }

    val shareServers = servers.filter { it.connected && it.writeTools.isNotEmpty() }.map { it.config.id to it.config.name }
    val selectedShare = servers.firstOrNull { it.config.id == settings.debugShareServerId }
    val shareTools = selectedShare?.writeTools?.map { it.serverToolName to it.spec.name }.orEmpty()
    ConnectionsContent(
        ui = ConnectionsUi(
            servers = servers,
            debug = DebugShareUi(
                on = settings.debugShareOn,
                serverOptions = shareServers,
                serverId = settings.debugShareServerId,
                toolOptions = shareTools,
                tool = settings.debugShareTool,
                showPickers = debugPickers,
            ),
        ),
        actions = ConnectionsActions(
            onClose = onClose,
            onAdd = { openEditor(null) },
            onEdit = { config -> openEditor(config) },
            onRemove = { id -> scope.launch { graph.mcpRegistry.removeServer(id) } },
            onRetry = { id -> graph.mcpRegistry.retry(id) },

            onShowTools = { id -> toolsServerId = id },
            onReadOn = { id, on -> scope.launch { graph.mcpRegistry.setReadOn(id, on) } },
            onWriteOn = { id, on -> scope.launch { graph.mcpRegistry.setWriteOn(id, on) } },
            onDebugShare = { on ->
                if (on) {
                    debugPickers = true
                    val valid = shareServers.any { it.first == settings.debugShareServerId } &&
                        shareTools.any { it.first == settings.debugShareTool }
                    if (valid) debugConfirm = true
                } else {
                    debugPickers = false
                    scope.launch { graph.settings.setDebugShare(false, settings.debugShareServerId, settings.debugShareTool) }
                }
            },
            onDebugServer = { id ->
                val firstTool = servers.firstOrNull { it.config.id == id }?.writeTools?.firstOrNull()?.serverToolName.orEmpty()
                val keepOn = settings.debugShareOn && firstTool.isNotEmpty()
                scope.launch { graph.settings.setDebugShare(keepOn, id, firstTool) }
            },
            onDebugTool = { tool ->
                scope.launch { graph.settings.setDebugShare(settings.debugShareOn, settings.debugShareServerId, tool) }
            },
        ),
    )
}

private fun failureLabel(status: McpStatus): String = when (status) {
    McpStatus.AUTH_REJECTED -> "Sign-in rejected"
    McpStatus.UNREACHABLE -> "Can't reach"
    McpStatus.UNSUPPORTED -> "Unsupported server"
    McpStatus.CHECKING -> "Checking"
    McpStatus.CONNECTED -> "Connected"
}

/** The Connections list, stateless for snapshot tests. */
@Composable
fun ConnectionsContent(ui: ConnectionsUi, actions: ConnectionsActions) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().padding(start = InstrumentSpacing.sm, end = InstrumentSpacing.sm, top = InstrumentSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavGlyph("←", "Back", actions.onClose)
            Text(
                "Connections",
                style = MaterialTheme.typography.displaySmall.copy(letterSpacing = (-0.6).sp),
                color = cs.onSurface,
                modifier = Modifier.weight(1f).padding(start = InstrumentSpacing.sm),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            NavGlyph("+", "Add server", actions.onAdd)
        }
        Text(
            "Read tools only look things up.\nWrite tools ask you before each use.",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(start = InstrumentSpacing.lgPlus, end = InstrumentSpacing.lgPlus, top = InstrumentSpacing.xxs, bottom = InstrumentSpacing.md),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = InstrumentSpacing.lg)
                .border(InstrumentSize.hairline, cs.outlineVariant, RectangleShape)
                .background(panelColor()),
        ) {
            if (ui.servers.isEmpty()) {
                Text(
                    "No servers yet. Tap + to add one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(InstrumentSpacing.lg),
                )
            }
            ui.servers.forEachIndexed { index, server ->
                if (index > 0) HorizontalDivider(color = cs.outlineVariant)
                ServerRow(server, actions)
            }
            HorizontalDivider(color = cs.outlineVariant)
            ShareActivityRow(ui.debug, actions)
        }
        Spacer(Modifier.height(InstrumentSpacing.lg))
    }
}

@Composable
private fun NavGlyph(glyph: String, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp), color = cs.onSurface)
    }
}

@Composable
private fun SmallTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String? = null,
    /** Remove and other actions that lose something: error ink, so they never look like Refresh or Edit. */
    destructive: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .widthIn(min = InstrumentSpacing.minTouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = InstrumentSpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = MaterialTheme.typography.labelLarge,
            color = when { !enabled -> cs.onSurface.copy(alpha = 0.38f); destructive -> cs.error; else -> cs.primary },
        )
    }
}

@Composable
private fun ServerRow(server: McpRegistry.ServerState, actions: ConnectionsActions) {
    val cs = MaterialTheme.colorScheme
    val config = server.config
    Column(Modifier.fillMaxWidth().padding(InstrumentSpacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClickLabel = "Edit ${config.name}") { actions.onEdit(config) },
            ) {
                Text(config.name, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (server.connected) "${server.host} · ${if (server.toolCount == 1) "1 tool" else "${server.toolCount} tools"}" else server.host,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Led(
                signal = null,
                route = if (server.connected) SignalRoute.LOCAL else SignalRoute.IDLE,
                busy = server.status == McpStatus.CHECKING,
                size = 8.dp,
            )
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Text(server.statusLabel, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1)
        }
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Read", style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Switch(
                checked = config.readOn,
                onCheckedChange = { actions.onReadOn(config.id, it) },
                modifier = Modifier.semantics { contentDescription = "Allow read tools for ${config.name}" },
            )
            Spacer(Modifier.weight(1f))
            Text("Write", style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Switch(
                checked = config.writeOn,
                onCheckedChange = { actions.onWriteOn(config.id, it) },
                modifier = Modifier.semantics { contentDescription = "Allow write tools for ${config.name}" },
            )
        }

        Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.xxs), verticalAlignment = Alignment.CenterVertically) {
            if (server.connected) {
                SmallTextButton("Show tools", { actions.onShowTools(config.id) }, description = "Show tools for ${config.name}")
                Text("·", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                SmallTextButton("Refresh", { actions.onRetry(config.id) }, description = "Refresh ${config.name}")
            } else {
                SmallTextButton("Retry", { actions.onRetry(config.id) }, description = "Retry ${config.name}")
                Text("·", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                SmallTextButton("Edit", { actions.onEdit(config) }, description = "Edit ${config.name}")
            }
            Spacer(Modifier.weight(1f))
            SmallTextButton("Remove", { actions.onRemove(config.id) }, description = "Remove ${config.name}", destructive = true)
        }
    }
}

@Composable
private fun ShareActivityRow(debug: DebugShareUi, actions: ConnectionsActions) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(InstrumentSpacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Share activity log", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
            Switch(
                checked = debug.on,
                onCheckedChange = { actions.onDebugShare(it) },
                modifier = Modifier.semantics { contentDescription = "Share activity log" },
            )
        }
        Text("Sends the app log to a tool you pick.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        if (debug.on || debug.showPickers) {
            Spacer(Modifier.height(InstrumentSpacing.sm))
            PickerRow("Server", debug.serverOptions, debug.serverId, actions.onDebugServer, "Debug stream server")
            PickerRow("Write tool", debug.toolOptions, debug.tool, actions.onDebugTool, "Debug stream write tool")
            if (!debug.on) {
                Text(
                    if (debug.serverOptions.isEmpty()) "Add a connected server with a write tool first."
                    else "Choose a server and a write tool, then turn the switch on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = InstrumentSpacing.sm),
                )
            }
        }
    }
}

@Composable
private fun PickerRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    description: String,
) {
    val cs = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second ?: "Choose"
    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.width(96.dp))
        Box(Modifier.weight(1f)) {
            OutlinedButton(
                onClick = { if (options.isNotEmpty()) open = true },
                enabled = options.isNotEmpty(),
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = description },
            ) {
                Text(selectedLabel, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (id, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onSelect(id) })
                }
            }
        }
    }
}

/** Add / Edit server form, full screen. */
@Composable
fun AddServerContent(ui: AddServerUi, actions: AddServerActions) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().padding(start = InstrumentSpacing.sm, end = InstrumentSpacing.md, top = InstrumentSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavGlyph("✕", "Close", actions.onClose)
            Text(
                ui.title,
                style = MaterialTheme.typography.displaySmall.copy(letterSpacing = (-0.6).sp),
                color = cs.onSurface,
                modifier = Modifier.weight(1f).padding(start = InstrumentSpacing.sm),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SmallTextButton("Save", actions.onSave, enabled = ui.canSave, description = "Save server")
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.lgPlus, vertical = InstrumentSpacing.md)) {
            FormField("Name") {
                OutlinedTextField(
                    value = ui.name,
                    onValueChange = actions.onName,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("My server") },
                    shape = MaterialTheme.shapes.small,
                    colors = fieldColors(),
                )
            }
            Spacer(Modifier.height(InstrumentSpacing.md))
            FormField("URL") {
                OutlinedTextField(
                    value = ui.url,
                    onValueChange = actions.onUrl,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("https://…/mcp") },
                    shape = MaterialTheme.shapes.small,
                    colors = fieldColors(),
                )
            }
            Spacer(Modifier.height(InstrumentSpacing.md))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sign-in", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.width(96.dp))
                AuthSegments(ui.authMode, actions.onAuthMode)
            }
            when (ui.authMode) {
                AuthMode.NONE -> Unit
                AuthMode.TOKEN -> {
                    Spacer(Modifier.height(InstrumentSpacing.md))
                    FormField("Token") {
                        OutlinedTextField(
                            value = ui.token,
                            onValueChange = actions.onToken,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Token" },
                            singleLine = true,
                            placeholder = { Text(if (ui.hasSavedToken) "Saved" else "Paste token") },
                            visualTransformation = PasswordVisualTransformation(),
                            shape = MaterialTheme.shapes.small,
                            colors = fieldColors(),
                        )
                    }
                }
                AuthMode.CLOUDFLARE -> {
                    Spacer(Modifier.height(InstrumentSpacing.md))
                    FormField("Client ID") {
                        OutlinedTextField(
                            value = ui.clientId,
                            onValueChange = actions.onClientId,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Client ID" },
                            singleLine = true,
                            placeholder = { Text(if (ui.hasSavedCf) "Saved" else "Client ID") },
                            visualTransformation = PasswordVisualTransformation(),
                            shape = MaterialTheme.shapes.small,
                            colors = fieldColors(),
                        )
                    }
                    Spacer(Modifier.height(InstrumentSpacing.md))
                    FormField("Client secret") {
                        OutlinedTextField(
                            value = ui.clientSecret,
                            onValueChange = actions.onClientSecret,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Client secret" },
                            singleLine = true,
                            placeholder = { Text(if (ui.hasSavedCf) "Saved" else "Client secret") },
                            visualTransformation = PasswordVisualTransformation(),
                            shape = MaterialTheme.shapes.small,
                            colors = fieldColors(),
                        )
                    }
                }
            }
            Text(
                "Stored encrypted on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.md),
            )
            Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.md), horizontalArrangement = Arrangement.End) {
                PillButton("Test", actions.onTest, enabled = ui.canTest)
            }
            Spacer(Modifier.height(InstrumentSpacing.sm))
            when (val status = ui.status) {
                TestStatus.Idle -> Unit
                TestStatus.Checking -> Text("Checking", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                is TestStatus.Done -> Text(
                    (if (status.ok) "✓ " else "✕ ") + status.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status.ok) cs.primary else cs.error,
                )
            }
            ui.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(top = InstrumentSpacing.sm))
            }
        }
    }
}

@Composable
private fun FormField(label: String, field: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.width(96.dp))
        Box(Modifier.weight(1f)) { field() }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = wellColor(),
    focusedContainerColor = wellColor(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthSegments(selected: AuthMode, onSelect: (AuthMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        AuthMode.entries.forEachIndexed { index, mode ->
            SegmentedButton(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = AuthMode.entries.size),
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = InstrumentSpacing.xs, vertical = InstrumentSpacing.xs),
                label = {
                    Text(mode.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
            )
        }
    }
}

/** Tools of one server, grouped Read and Write, as the Show tools screen shows them. */
@Composable
fun ShowToolsContent(ui: ShowToolsUi, actions: ShowToolsActions) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().padding(start = InstrumentSpacing.sm, end = InstrumentSpacing.lg, top = InstrumentSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavGlyph("←", "Back", actions.onClose)
            Text(
                "${ui.serverName} · tools",
                style = MaterialTheme.typography.titleLarge,
                color = cs.onSurface,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).padding(start = InstrumentSpacing.sm),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.lgPlus, vertical = InstrumentSpacing.sm)) {
            Text(
                "Switch on Skip asking for a look-up tool you trust. Tools the server marks as writing always ask.",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(bottom = InstrumentSpacing.md),
            )
            ToolSection("READ", ui.readTools, emptyText = "No read tools.", read = true, onToolRead = actions.onToolRead)
            Spacer(Modifier.height(InstrumentSpacing.lg))
            ToolSection("WRITE (asks you first)", ui.writeTools, emptyText = "No write tools.", read = false, onToolRead = actions.onToolRead)
            Spacer(Modifier.height(InstrumentSpacing.lg))
        }
    }
}

@Composable
private fun ToolSection(
    label: String,
    tools: List<ShowTool>,
    emptyText: String,
    read: Boolean = false,
    onToolRead: (String, Boolean) -> Unit = { _, _ -> },
) {
    val cs = MaterialTheme.colorScheme
    Text(
        label,
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.sp),
        color = cs.onSurfaceVariant,
        modifier = Modifier.semantics { heading() }.padding(bottom = InstrumentSpacing.sm),
    )
    if (tools.isEmpty()) {
        Text(emptyText, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        return
    }
    tools.forEach { tool ->
        Column(Modifier.fillMaxWidth().padding(bottom = InstrumentSpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tool.name, style = CodeStyle, color = cs.onSurface, modifier = Modifier.weight(1f))
                if (tool.switchable) {
                    // UI-58: the switch lets this tool run without asking. "Read" sat on write tools' switches
                    // and read as if the tool were already read-only, so the label names what the switch does.
                    Text(
                        "Skip asking",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(end = InstrumentSpacing.sm),
                    )
                    Switch(
                        checked = read,
                        onCheckedChange = { onToolRead(tool.serverToolName, it) },
                        modifier = Modifier.semantics { contentDescription = "Run ${tool.name} without asking" },
                    )
                }
            }
            Text(tool.description, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs))
            if (tool.switchable && tool.suggestRead && !read) {
                Text(
                    "Looks read-only: you can let it run without asking.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = InstrumentSpacing.xxs),
                )
            }
            Text("Example: ${tool.example}", style = CodeStyle.copy(fontSize = 12.sp), color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xxs))
        }
    }
}

/** Snapshot / preview fixture: one qualified tool spec for the Show tools mockup. */
internal fun showToolFixture(qualifiedName: String, description: String, exampleJson: String, read: Boolean): QualifiedMcpTool =
    QualifiedMcpTool(
        serverToolName = qualifiedName.substringAfter("__"),
        isRead = read,
        exampleJson = exampleJson,
        spec = ToolSpec(
            name = qualifiedName,
            description = description,
            sideEffect = !read,
            example = "$qualifiedName $exampleJson",
        ),
    )
