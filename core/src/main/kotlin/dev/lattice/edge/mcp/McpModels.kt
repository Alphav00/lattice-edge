package dev.lattice.edge.mcp

import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.TOOL_ASKS_SUFFIX
import dev.lattice.edge.tools.TOOL_EXAMPLE_MAX_CHARS
import dev.lattice.edge.tools.TOOL_HINT_MAX_CHARS
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** How the app signs in to a user's MCP server. The keys name SecretStore entries, never the values. */
@Serializable
sealed interface McpAuth {
    @Serializable
    @SerialName("none")
    data object None : McpAuth

    @Serializable
    @SerialName("bearer")
    data class Bearer(val secretKey: String) : McpAuth

    @Serializable
    @SerialName("cf_access")
    data class CfAccess(val idKey: String, val secretKey: String) : McpAuth
}

/** One user-added MCP server. [readOn] allows its Read tools; [writeOn] allows its Write tools. */
@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val auth: McpAuth = McpAuth.None,
    val readOn: Boolean = true,
    val writeOn: Boolean = false,
    /**
     * Server tool names the user marked Read in Show tools. Only tools the server did not label run
     * without asking this way; a tool the server labels as not read-only always asks.
     */
    val readTools: Set<String> = emptySet(),
) {
    companion object {
        /**
         * Reads the saved server list. Unknown keys are skipped, so a field a build removed (1106-1108
         * saved `unlabeledRead`) never makes the whole list, and its sign-in, vanish on update.
         */
        private val lenient = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        fun decodeList(raw: String?): List<McpServerConfig> =
            raw?.let { runCatching { lenient.decodeFromString<List<McpServerConfig>>(it) }.getOrNull() }.orEmpty()
    }
}

/** One tool as the MCP server describes it. [description] is one line; [example] is JSON built from the schema. */
data class McpTool(
    val name: String,
    val description: String,
    val example: String,
    val isRead: Boolean,
    val inputSchema: JsonObject? = null,
    /** True when the server sent a readOnlyHint, true or false. */
    val labeled: Boolean = false,
)

enum class McpStatus { CONNECTED, CHECKING, UNREACHABLE, AUTH_REJECTED, UNSUPPORTED }

sealed interface McpConnectResult {
    data class Connected(val sessionId: String?, val tools: List<McpTool>) : McpConnectResult
    data class Failed(val status: McpStatus, val message: String) : McpConnectResult
}

sealed interface McpToolCallResult {
    data class Success(val text: String) : McpToolCallResult
    data class Failure(val status: McpStatus, val message: String) : McpToolCallResult
}

/** A server tool with its model-facing qualified name and [ToolSpec]. */
data class QualifiedMcpTool(
    val serverToolName: String,
    val isRead: Boolean,
    /** The server labeled this tool (readOnlyHint present); only unlabeled tools can be marked Read by the user. */
    val labeled: Boolean = false,
    val exampleJson: String,
    val spec: ToolSpec,
)

/**
 * Naming and hint rules for MCP tools. A qualified tool name is `<serverSlug>__<tool>`, at most
 * [MAX_TOOL_NAME] characters and unique across the app. Slugs are `[a-z0-9_]`, at most [MAX_SLUG]
 * characters and unique per server.
 */
object McpNaming {
    const val MAX_TOOL_NAME = 64
    const val MAX_SLUG = 16
    private const val SEPARATOR = "__"
    private val NON_SLUG = Regex("[^a-z0-9]+")
    private val NON_TOOL = Regex("[^A-Za-z0-9_-]+")
    private val SPACES = Regex("\\s+")

    /** A unique server slug of at most [MAX_SLUG] characters. */
    fun slug(name: String, taken: Set<String>): String {
        val base = name.lowercase().replace(NON_SLUG, "_").trim('_').take(MAX_SLUG).trimEnd('_').ifEmpty { "server" }
        if (base !in taken) return base
        var n = 2
        while (true) {
            val suffix = "_$n"
            val head = base.take(MAX_SLUG - suffix.length).trimEnd('_').ifEmpty { "s" }
            val candidate = head + suffix
            if (candidate !in taken) return candidate
            n++
        }
    }

    /** Whole name words that mark a look-up tool. */
    private val READ_WORDS = setOf("get", "list", "search", "fetch", "read", "query", "find", "describe", "resolve", "status", "lookup", "convert")

    /** Whole name words that mark a tool that changes something; any one keeps the tool Write. */
    private val WRITE_WORDS = setOf(
        "create", "update", "delete", "remove", "write", "upload", "send", "post", "put", "set", "toggle", "run", "exec",
        "execute", "start", "stop", "kill", "move", "edit", "reindex", "interact", "agent", "monitor", "crawl", "commit",
        "push", "merge", "install", "save", "add", "insert", "patch", "deploy", "publish", "submit", "cancel", "reset",
        "replace", "rename", "clear", "drop", "apply", "sync", "overwrite", "modify", "change", "approve", "pay", "transfer",
    )

    private fun words(toolName: String): List<String> =
        toolName.split(Regex("[^A-Za-z0-9]+|(?<=[a-z])(?=[A-Z])")).map { it.lowercase() }.filter { it.isNotEmpty() }

    /** Whether a tool name says it changes something. */
    fun looksLikeWrite(toolName: String): Boolean = words(toolName).any { it in WRITE_WORDS }

    /**
     * Allowlist: an unlabeled tool counts as Read only when a name word says it looks something up
     * (get, list, search, fetch, read and the like) and no name word says it changes something.
     */
    fun looksLikeRead(toolName: String): Boolean {
        val w = words(toolName)
        return w.any { it in READ_WORDS } && w.none { it in WRITE_WORDS }
    }

    /** [tools] with the unlabeled tools the user marked Read ([McpServerConfig.readTools]) counted as Read. */
    fun applyReadPolicy(tools: List<McpTool>, userRead: Set<String>): List<McpTool> =
        tools.map { if (!it.labeled && !it.isRead && it.name in userRead) it.copy(isRead = true) else it }

    /** The server tool name made safe for a model function name. */
    fun sanitizeTool(name: String): String =
        name.trim().replace(NON_TOOL, "_").trim('_').ifEmpty { "tool" }

    /**
     * The qualified name for [toolName] on a server with [slug]. Adds the name to [used]. A name over
     * [MAX_TOOL_NAME] chars is shortened; a collision gets `_2`, `_3` and so on.
     */
    fun qualifiedName(slug: String, toolName: String, used: MutableSet<String>): String {
        val prefix = slug + SEPARATOR
        val tool = sanitizeTool(toolName)
        fun candidate(suffix: String): String {
            val room = (MAX_TOOL_NAME - prefix.length - suffix.length).coerceAtLeast(1)
            return prefix + tool.take(room).trimEnd('_').ifEmpty { "t" } + suffix
        }
        var candidate = candidate("")
        var n = 2
        while (!used.add(candidate)) {
            candidate = candidate("_$n")
            n++
        }
        return candidate
    }

    /** Each server tool as a [QualifiedMcpTool] with its hint description and one example call. */
    fun qualifiedTools(slug: String, tools: List<McpTool>, used: MutableSet<String>): List<QualifiedMcpTool> =
        tools.map { tool ->
            val qualified = qualifiedName(slug, tool.name, used)
            val maxJson = (TOOL_EXAMPLE_MAX_CHARS - qualified.length - 1).coerceAtLeast(2)
            val exampleJson = tool.inputSchema?.let { exampleFromSchema(it, maxJson) }
                ?: tool.example.takeIf { it.length <= maxJson } ?: "{}"
            val description = descriptionForModel(tool.description, tool.name, !tool.isRead)
            val spec = ToolSpec(
                name = qualified,
                description = description,
                params = emptyList(),
                sideEffect = !tool.isRead,
                example = "$qualified $exampleJson",
            )
            QualifiedMcpTool(
                serverToolName = tool.name,
                isRead = tool.isRead,
                labeled = tool.labeled,
                exampleJson = exampleJson,
                spec = spec,
            )
        }

    /** One-line description: collapsed spaces, at most [TOOL_HINT_MAX_CHARS] chars, and a fallback when blank. */
    fun descriptionTrimmed(raw: String, fallbackName: String = "MCP tool"): String =
        raw.replace(SPACES, " ").trim().ifEmpty { "Run $fallbackName on the MCP server." }.take(TOOL_HINT_MAX_CHARS).trimEnd()

    /** The raw description with room for the write-tool suffix that hints add. */
    fun descriptionForModel(raw: String, toolName: String, write: Boolean): String {
        val cleaned = descriptionTrimmed(raw, toolName)
        val room = if (write) TOOL_HINT_MAX_CHARS - TOOL_ASKS_SUFFIX.length else TOOL_HINT_MAX_CHARS
        return cleaned.take(room.coerceAtLeast(1)).trimEnd()
    }

    /**
     * Example JSON built from an MCP inputSchema: the required params with type placeholders, such
     * as `{"query":"<string>"}`. At most [maxChars] characters; params that do not fit are left out.
     */
    fun exampleFromSchema(inputSchema: JsonObject?, maxChars: Int = TOOL_EXAMPLE_MAX_CHARS): String {
        val required = (inputSchema?.get("required") as? JsonArray).orEmpty().mapNotNull { element ->
            (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        }
        val properties = inputSchema?.get("properties") as? JsonObject
        val out = LinkedHashMap<String, JsonPrimitive>()
        var current = "{}"
        for (name in required) {
            val type = ((properties?.get(name) as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull ?: "string"
            val placeholder = when (type) {
                "string" -> "<string>"
                "integer" -> "<integer>"
                "number" -> "<number>"
                "boolean" -> "<boolean>"
                "array" -> "<array>"
                "object" -> "<object>"
                else -> "<value>"
            }
            val next = LinkedHashMap(out).apply { put(name, JsonPrimitive(placeholder)) }
            val text = JsonObject(next).toString()
            if (text.length > maxChars) break
            out.clear()
            out.putAll(next)
            current = text
        }
        return current.take(maxChars)
    }
}
