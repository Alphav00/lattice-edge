package dev.lattice.edge.ime

import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.MacroBundle
import dev.lattice.edge.gate.MacroBundleLoader
import dev.lattice.edge.gate.PinnedEd25519Keys
import dev.lattice.edge.gate.ZeroPlaceholderGate
import dev.lattice.edge.hash.sha256
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

data class ImportedPrompt(val title: String, val body: String, val tags: List<String>, val pinned: Boolean, val allowCloud: Boolean = false)
data class ImportedMacro(val name: String, val fragment: String) { val sourceHash get() = sha256(fragment) }
data class ImportBundle(val prompts: List<ImportedPrompt>, val macros: List<ImportedMacro>)

/** Strict import schema (spec 3.8). JSON only in v1 build; YAML is a remaining item. */
object ImportValidator {
    const val MAX_BYTES = 256 * 1024
    const val MAX_PROMPTS = 500
    const val MAX_MACROS = 100
    const val MAX_BODY = 8000
    const val MAX_FRAGMENT = 2000
    const val MAX_TITLE = 80

    /** Permission state never travels in a file: rules, the never-AI list and the allow-everywhere flag. */
    private val CLOUD_KEYS = setOf("cloud_rules", "never_ai_packages", "allow_cloud_everywhere", "allowCloudEverywhere", "cloud_everywhere")
    private val TOP = setOf("version", "prompts", "macros")
    private val PROMPT = setOf("title", "body", "tags", "pinned", "allowCloud")
    private val MACRO = setOf("name", "fragment")

    sealed interface Result {
        data class Ok(val bundle: ImportBundle) : Result
        data class Rejected(val reason: String) : Result
    }

    /** Validates a signed 12-key macro bundle through [MacroBundleLoader.loadAndVerify]. */
    fun validateSignedMacroBundle(
        rawJson: String,
        keyMap: Map<String, ByteArray> = PinnedEd25519Keys.KEYS,
    ): GateResult<MacroBundle> = MacroBundleLoader.loadAndVerify(rawJson, keyMap)

    fun validate(bytes: ByteArray): Result {
        if (bytes.size > MAX_BYTES) return Result.Rejected("File over 256 KB")
        // Strict decode: decodeToString() would swap malformed bytes (e.g. a Windows-1252 export) for U+FFFD.
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) { return Result.Rejected("File is not valid UTF-8") }
        val root = try { Json.parseToJsonElement(text) } catch (e: Exception) { return Result.Rejected("Not valid JSON") }
        if (root !is JsonObject) return Result.Rejected("Top level must be an object")
        if (CLOUD_KEYS.any { it in root }) return Result.Rejected("File contains cloud rules or never-AI lists")
        (root.keys - TOP).firstOrNull()?.let { return Result.Rejected("Unknown key: $it") }
        val prompts = (root["prompts"] ?: JsonArray(emptyList())) as? JsonArray ?: return Result.Rejected("prompts must be a list")
        val macros = (root["macros"] ?: JsonArray(emptyList())) as? JsonArray ?: return Result.Rejected("macros must be a list")
        if (prompts.size > MAX_PROMPTS) return Result.Rejected("Too many prompts")
        if (macros.size > MAX_MACROS) return Result.Rejected("Too many macros")
        val ps = prompts.mapIndexed { i, e ->
            val o = e as? JsonObject ?: return Result.Rejected("prompts[$i] must be an object")
            (o.keys - PROMPT).firstOrNull()?.let { return Result.Rejected("Unknown key prompts[$i].$it") }
            val title = o.str("title") ?: return Result.Rejected("prompts[$i].title missing")
            val body = o.str("body") ?: return Result.Rejected("prompts[$i].body missing")
            if (title.length > MAX_TITLE || body.length > MAX_BODY) return Result.Rejected("prompts[$i] too long")
            ZeroPlaceholderGate.scanText(title, "prompts[$i].title")?.let { f ->
                return Result.Rejected("${f.gateId}/${f.code}: ${f.message}")
            }
            ZeroPlaceholderGate.scanText(body, "prompts[$i].body")?.let { f ->
                return Result.Rejected("${f.gateId}/${f.code}: ${f.message}")
            }
            val tags = (o["tags"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return Result.Rejected("prompts[$i].tags must be strings") }
                ?: if (o["tags"] == null) emptyList() else return Result.Rejected("prompts[$i].tags must be a list")
            // Exact JSON tokens only: the lenient parser hands back unquoted TRUE/True as non-string primitives
            // and booleanOrNull is case-insensitive, so match the content ourselves.
            val pinned = o["pinned"]?.let {
                (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.content?.let { c -> when (c) { "true" -> true; "false" -> false; else -> null } }
                    ?: return Result.Rejected("prompts[$i].pinned must be boolean")
            } ?: false
            ImportedPrompt(title, body, tags, pinned, allowCloud = false) // imports are always default-deny
        }
        val ms = macros.mapIndexed { i, e ->
            val o = e as? JsonObject ?: return Result.Rejected("macros[$i] must be an object")
            (o.keys - MACRO).firstOrNull()?.let { return Result.Rejected("Unknown key macros[$i].$it") }
            val name = o.str("name") ?: return Result.Rejected("macros[$i].name missing")
            val frag = o.str("fragment") ?: return Result.Rejected("macros[$i].fragment missing")
            if (name.length > MAX_TITLE || frag.length > MAX_FRAGMENT) return Result.Rejected("macros[$i] too long")
            ZeroPlaceholderGate.scanText(name, "macros[$i].name")?.let { f ->
                return Result.Rejected("${f.gateId}/${f.code}: ${f.message}")
            }
            ZeroPlaceholderGate.scanText(frag, "macros[$i].fragment")?.let { f ->
                return Result.Rejected("${f.gateId}/${f.code}: ${f.message}")
            }
            ImportedMacro(name, frag)
        }
        return Result.Ok(ImportBundle(ps, ms))
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
