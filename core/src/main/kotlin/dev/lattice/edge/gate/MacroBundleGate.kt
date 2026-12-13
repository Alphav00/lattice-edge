package dev.lattice.edge.gate

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

enum class MacroLayer(val wireName: String, val requiredRankAnchor: String) {
    CONTEXT("Context", "context_get"),
    RETROSPECTIVE_COHERENCE("Retrospective Coherence", "hypo_cognition");

    companion object {
        fun fromWire(value: String): MacroLayer? = entries.firstOrNull { it.wireName == value }
    }
}

data class MacroSlot(
    val slotIndex: Int,
    val macroId: String,
    val label: String,
    val module: String,
    val layer: MacroLayer,
    val rankAnchor: String,
    val promptTemplate: String,
    val exprBytes: Int,
    val deps: List<String>
)

data class MacroBundle(
    val bundleVersion: String,
    val keyId: String,
    val signatureEd25519: String,
    val macros: List<MacroSlot>
)

data class GateFailure(
    val gateId: String,
    val code: String,
    val message: String,
    val failingIds: List<String> = emptyList()
)

sealed class GateResult<out T> {
    data class Pass<T>(val value: T) : GateResult<T>()
    data class HardStop(val failure: GateFailure) : GateResult<Nothing>()
}

@Serializable
internal data class WireMacroSlot(
    @SerialName("slot_index") val slotIndex: Int,
    @SerialName("macro_id") val macroId: String,
    val label: String,
    val module: String,
    val layer: String,
    @SerialName("rank_anchor") val rankAnchor: String,
    @SerialName("prompt_template") val promptTemplate: String,
    @SerialName("expr_bytes") val exprBytes: Int,
    val deps: List<String>
)

@Serializable
internal data class WireMacroBundle(
    @SerialName("bundle_version") val bundleVersion: String,
    @SerialName("key_id") val keyId: String,
    @SerialName("signature_ed25519") val signatureEd25519: String,
    val macros: List<WireMacroSlot>
)

// Properties declared in strict alphabetical order to match Python json.dumps(payload, sort_keys=True, separators=(",", ":"))
@Serializable
internal data class CanonicalMacroSlot(
    val deps: List<String>,
    @SerialName("expr_bytes") val exprBytes: Int,
    val label: String,
    val layer: String,
    @SerialName("macro_id") val macroId: String,
    val module: String,
    @SerialName("prompt_template") val promptTemplate: String,
    @SerialName("rank_anchor") val rankAnchor: String,
    @SerialName("slot_index") val slotIndex: Int
)

@Serializable
internal data class CanonicalUnsignedBundle(
    @SerialName("bundle_version") val bundleVersion: String,
    @SerialName("key_id") val keyId: String,
    val macros: List<CanonicalMacroSlot>
)

object PinnedEd25519Keys {
    // 12-byte X.509 SPKI DER prefix for Ed25519 public keys (RFC 8410)
    private val SPKI_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65,
        0x70, 0x03, 0x21, 0x00
    )

    // Production Horus pinned Ed25519 public keys (32-byte raw, unpadded base64url)
    // Verified against Alphav00/blok skills/lighthouse/SIGNING.md and horus /.well-known/horus/678.json
    val KEYS: Map<String, ByteArray> = mapOf(
        "k1" to Base64.getUrlDecoder().decode("Tn7w4tMXqhckbiOp3zi24sXqwgK9lWunXQJcnJLNeAc"),
        "k2" to Base64.getUrlDecoder().decode("Eu5UsiCbc6CWQ1u9qburyiv4fRMsravcrBqazfy1J08")
    )

    fun resolvePublicKey(keyId: String, keyMap: Map<String, ByteArray> = KEYS): PublicKey? {
        val raw = keyMap[keyId] ?: return null
        if (raw.size != 32) return null
        val spki = SPKI_PREFIX + raw
        return KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki))
    }
}

object ZeroPlaceholderGate {
    internal data class ZpRule(
        val gateId: String,
        val code: String,
        val regex: Regex,
        val wordBoundary: Boolean
    )

    // ZP-01..06 patterns loaded from the single canonical registry docs/zp-patterns.json (packaged as /zp-patterns.json).
    // Precedence is locked by registry: ZP-06 -> ZP-01 -> ZP-02 -> ZP-03 -> ZP-05 (with ZP-04 blank check on pre-dispatch).
    // For word_boundary=true (ZP-01), findZp01 checks neighbouring code points against Python's \w so JVM and Android ICU
    // match Python 3.13 identically across Unicode letters, digits, combining marks, ZWJ/ZWNJ, and supplementary-plane chars.
    private val RULES: List<ZpRule> by lazy { loadRulesFromRegistry() }

    private fun loadRulesFromRegistry(): List<ZpRule> {
        val stream = requireNotNull(ZeroPlaceholderGate::class.java.getResourceAsStream("/zp-patterns.json")) {
            "Missing canonical /zp-patterns.json resource"
        }
        val raw = stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        return parseRegistryJson(raw)
    }

    internal fun parseRegistryJson(rawJson: String): List<ZpRule> {
        val root = Json.parseToJsonElement(rawJson).jsonObject
        val precedence = root["precedence"]!!.jsonArray.map { it.jsonPrimitive.content }
        val byId = root["patterns"]!!.jsonArray.associateBy {
            it.jsonObject["gate_id"]!!.jsonPrimitive.content
        }
        return precedence.map { gateId ->
            val entry = byId.getValue(gateId).jsonObject
            val code = entry["code"]!!.jsonPrimitive.content
            val pat = entry["pattern"]!!.jsonPrimitive.content
            val ignoreCase = entry["ignore_case"]?.jsonPrimitive?.booleanOrNull ?: false
            val wordBoundary = entry["word_boundary"]?.jsonPrimitive?.booleanOrNull ?: false
            val regex = if (ignoreCase) Regex(pat, RegexOption.IGNORE_CASE) else Regex(pat)
            ZpRule(gateId, code, regex, wordBoundary)
        }
    }

    private fun failureMessage(gateId: String, matched: String, targetId: String): String = when (gateId) {
        "ZP-06" -> "Unfilled bracket token '$matched' in $targetId"
        "ZP-01" -> "Forbidden marker '$matched' in $targetId"
        "ZP-02" -> "Forbidden ellipsis stub (3-dot) in $targetId"
        "ZP-03" -> "Unresolved template '$matched' in $targetId"
        "ZP-05" -> "Forbidden stub token '$matched' in $targetId"
        else -> "Zero-placeholder violation '$matched' in $targetId"
    }

    fun scanText(text: String, targetId: String): GateFailure? {
        for (rule in RULES) {
            val match = if (rule.wordBoundary) findWordBounded(rule.regex, text) else rule.regex.find(text)
            if (match != null) {
                return GateFailure(
                    rule.gateId,
                    rule.code,
                    failureMessage(rule.gateId, match.value, targetId),
                    listOf(targetId),
                )
            }
        }
        return null
    }

    /**
     * Python's `re` treats a code point as a word character (\w) when `str.isalnum()` is true or it is
     * '_': letters (L*) and numbers (Nd, Nl, No). Combining marks (Mn, Mc, Me), ZWJ, ZWNJ, symbols and
     * connector punctuation other than '_' are not word characters.
     */
    private fun isPythonWordChar(cp: Int): Boolean {
        if (cp == '_'.code || Character.isLetter(cp)) return true
        return when (Character.getType(cp).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }
    }

    /**
     * First marker with a Python-compatible word boundary on both sides.
     * Neighbours are whole code points, so supplementary-plane letters count. A marker glued to a word
     * character is skipped and the search goes on, so it cannot hide a later real marker.
     */
    private fun findWordBounded(wordsRegex: Regex, text: String): MatchResult? = wordsRegex.findAll(text).firstOrNull { m ->
        val start = m.range.first
        val end = m.range.last + 1
        (start == 0 || !isPythonWordChar(text.codePointBefore(start))) &&
            (end == text.length || !isPythonWordChar(text.codePointAt(end)))
    }

    fun validatePreDispatch(expandedPrompt: String, macroId: String): GateResult<String> {
        if (expandedPrompt.isBlank()) {
            return GateResult.HardStop(
                GateFailure("ZP-04", "ERR_EMPTY_DISPATCH", "Expanded prompt for $macroId is blank", listOf(macroId))
            )
        }
        scanText(expandedPrompt, macroId)?.let { return GateResult.HardStop(it) }
        return GateResult.Pass(expandedPrompt)
    }
}

object MacroBundleValidator {
    // Canonical 12-key row-major hardware mapping aligned with core/src/main/kotlin/dev/lattice/edge/ime/Macros.kt
    val BUILTIN_12_MACRO_IDS: List<String> = listOf(
        "DECONSTRUCT",
        "AUDIT",
        "EXTRACT",
        "COMPRESS",
        "TABLE",
        "YAML_SPEC",
        "DIFF_PATCH",
        "RUNBOOK",
        "BUFFER_ONLY",
        "VERIFY_COVE",
        "SYNTHESIZE",
        "THINK_THEN_LOCK"
    )

    private val ROOT_KEYS = setOf("bundle_version", "key_id", "signature_ed25519", "macros")
    private val SLOT_KEYS = setOf(
        "slot_index", "macro_id", "label", "module", "layer",
        "rank_anchor", "prompt_template", "expr_bytes", "deps"
    )
    private val ID_PATTERN = Regex("^[A-Za-z0-9_.:-]+$")
    private val MODULE_PATTERN = Regex("^[A-Za-z0-9_.-]+$")
    private val SIG_PATTERN = Regex("^[A-Za-z0-9_+/=-]{86,88}$")

    private val strictJson = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
        encodeDefaults = true
    }

    private fun JsonObject.requireString(key: String, context: String): Pair<String?, GateFailure?> {
        val el = this[key] as? JsonPrimitive
            ?: return null to GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'${key}' must be a string in $context")
        if (!el.isString) {
            return null to GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'${key}' must be a string in $context")
        }
        return el.content to null
    }

    private fun JsonObject.requireInt(key: String, context: String): Pair<Int?, GateFailure?> {
        val el = this[key] as? JsonPrimitive
            ?: return null to GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'${key}' must be an integer in $context")
        if (el.isString) {
            return null to GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'${key}' must be an integer in $context")
        }
        val num = el.intOrNull
            ?: return null to GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'${key}' must be an integer in $context")
        return num to null
    }

    fun validateAndVerify(
        rawJson: String,
        keyMap: Map<String, ByteArray> = PinnedEd25519Keys.KEYS
    ): GateResult<MacroBundle> {
        val rootElement = try {
            strictJson.parseToJsonElement(rawJson)
        } catch (e: Exception) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_INVALID_JSON", "Malformed JSON payload: ${e.message}"))
        }
        val root = rootElement as? JsonObject
            ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "Root payload must be a JSON object"))

        val rootKeySet = root.keys
        val extraRoot = rootKeySet - ROOT_KEYS
        if (extraRoot.isNotEmpty()) {
            return GateResult.HardStop(
                GateFailure("VR-01", "ERR_SCHEMA_ADDITIONAL_PROP", "Unexpected root keys: $extraRoot")
            )
        }
        val missingRoot = ROOT_KEYS - rootKeySet
        if (missingRoot.isNotEmpty()) {
            return GateResult.HardStop(
                GateFailure("VR-01", "ERR_SCHEMA_REQUIRED", "Missing required root keys: $missingRoot")
            )
        }

        val macrosEl = root["macros"]
        if (macrosEl !is JsonArray) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'macros' must be a JSON array"))
        }
        if (macrosEl.size != 12) {
            return GateResult.HardStop(
                GateFailure("VR-01", "ERR_SLOT_COUNT", "Expected exactly 12 macro slots, got ${macrosEl.size}")
            )
        }

        for (i in 0 until macrosEl.size) {
            val obj = macrosEl[i] as? JsonObject
                ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "Macro at index $i is not an object"))
            val keys = obj.keys
            val extra = keys - SLOT_KEYS
            if (extra.isNotEmpty()) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_ADDITIONAL_PROP", "Unexpected slot keys at index $i: $extra"))
            }
            val missing = SLOT_KEYS - keys
            if (missing.isNotEmpty()) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_REQUIRED", "Missing slot keys at index $i: $missing"))
            }
            obj.requireInt("slot_index", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireString("macro_id", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireString("label", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireString("module", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireString("layer", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireString("rank_anchor", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireString("prompt_template", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            obj.requireInt("expr_bytes", "macros[$i]").second?.let { return GateResult.HardStop(it) }
            val depsEl = obj["deps"] as? JsonArray
                ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'deps' must be an array at index $i"))
            for (d in 0 until depsEl.size) {
                val depPrim = depsEl[d] as? JsonPrimitive
                if (depPrim == null || !depPrim.isString) {
                    return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'deps[$d]' must be a string at index $i"))
                }
            }
        }

        val wireBundle = try {
            strictJson.decodeFromString(WireMacroBundle.serializer(), rawJson)
        } catch (e: SerializationException) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "Typed decode failed: ${e.message}"))
        }

        if (wireBundle.bundleVersion != "1.0.0") {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_VERSION", "Unsupported bundle_version: ${wireBundle.bundleVersion}"))
        }

        val publicKey = PinnedEd25519Keys.resolvePublicKey(wireBundle.keyId, keyMap)
            ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_UNTRUSTED_KEY_ID", "Untrusted key_id: ${wireBundle.keyId}", listOf(wireBundle.keyId)))

        if (!SIG_PATTERN.matches(wireBundle.signatureEd25519)) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SIG_MALFORMED", "Malformed Ed25519 signature format"))
        }

        val slots = mutableListOf<MacroSlot>()
        val seenSlots = mutableSetOf<Int>()
        val seenIds = mutableSetOf<String>()

        for (w in wireBundle.macros) {
            if (w.slotIndex !in 0..11 || !seenSlots.add(w.slotIndex)) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_SLOT_INDEX", "Invalid or duplicate slot_index: ${w.slotIndex}"))
            }
            if (!ID_PATTERN.matches(w.macroId) || !seenIds.add(w.macroId)) {
                return GateResult.HardStop(GateFailure("VR-02", "ERR_MACRO_ID", "Invalid or duplicate macro_id: ${w.macroId}", listOf(w.macroId)))
            }
            if (w.label.isEmpty() || w.label.codePointCount(0, w.label.length) > 32) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_LABEL_LENGTH", "Invalid label length for ${w.macroId}", listOf(w.macroId)))
            }
            if (!MODULE_PATTERN.matches(w.module)) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_MODULE_PATTERN", "Invalid module '${w.module}' on ${w.macroId}", listOf(w.macroId)))
            }
            val layer = MacroLayer.fromWire(w.layer)
                ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_LAYER_ENUM", "Invalid layer '${w.layer}' on ${w.macroId}", listOf(w.macroId)))
            if (w.rankAnchor != layer.requiredRankAnchor) {
                return GateResult.HardStop(
                    GateFailure("VR-02", "ERR_RANK_ANCHOR_MISMATCH", "Layer '${w.layer}' requires rank_anchor '${layer.requiredRankAnchor}', got '${w.rankAnchor}'", listOf(w.macroId))
                )
            }
            if (w.promptTemplate.isEmpty()) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_EMPTY_TEMPLATE", "Empty prompt_template on ${w.macroId}", listOf(w.macroId)))
            }
            ZeroPlaceholderGate.scanText(w.promptTemplate, w.macroId)?.let { return GateResult.HardStop(it) }
            ZeroPlaceholderGate.scanText(w.label, "${w.macroId}.label")?.let { return GateResult.HardStop(it) }

            if (w.exprBytes < 0) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_EXPR_BYTES", "Negative expr_bytes on ${w.macroId}", listOf(w.macroId)))
            }

            val seenDeps = mutableSetOf<String>()
            for (depId in w.deps) {
                if (!ID_PATTERN.matches(depId) || !seenDeps.add(depId)) {
                    return GateResult.HardStop(GateFailure("VR-02", "ERR_DEP_INVALID", "Invalid or duplicate dep '$depId' on ${w.macroId}", listOf(w.macroId)))
                }
                if (depId == w.macroId) {
                    return GateResult.HardStop(GateFailure("VR-02", "ERR_SELF_LOOP", "Self-loop detected on ${w.macroId}", listOf(w.macroId)))
                }
            }

            slots.add(MacroSlot(w.slotIndex, w.macroId, w.label, w.module, layer, w.rankAnchor, w.promptTemplate, w.exprBytes, w.deps))
        }

        val byId = slots.associateBy { it.macroId }

        for (slot in slots) {
            for (depId in slot.deps) {
                val target = byId[depId]
                    ?: return GateResult.HardStop(
                        GateFailure("VR-02", "ERR_UNRESOLVED_DEP", "Unresolved dep '$depId' referenced by '${slot.macroId}'", listOf(slot.macroId, depId))
                    )
                if (slot.layer == MacroLayer.CONTEXT && target.layer == MacroLayer.RETROSPECTIVE_COHERENCE) {
                    return GateResult.HardStop(
                        GateFailure(
                            "VR-05",
                            "ERR_BOUNDARY_LEAK",
                            "Lattice boundary leak: Context macro '${slot.macroId}' depends on Retrospective Coherence macro '${target.macroId}'",
                            listOf(slot.macroId)
                        )
                    )
                }
            }
        }

        detectCycle(slots, byId)?.let { cyclePath ->
            return GateResult.HardStop(
                GateFailure("VR-02", "ERR_CYCLE_DETECTED", "Directed cycle detected: ${cyclePath.joinToString(" -> ")}", cyclePath)
            )
        }

        val canonicalPayload = canonicalizeUnsignedPayload(wireBundle.bundleVersion, wireBundle.keyId, slots)
        val sigStr = wireBundle.signatureEd25519
        val sigBytes = try {
            if ('+' in sigStr || '/' in sigStr) Base64.getDecoder().decode(sigStr)
            else Base64.getUrlDecoder().decode(sigStr)
        } catch (e: IllegalArgumentException) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SIG_MALFORMED", "Invalid base64/base64url signature"))
        }
        if (sigBytes.size != 64) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SIG_MALFORMED", "Ed25519 signature must decode to 64 bytes"))
        }

        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(publicKey)
        verifier.update(canonicalPayload.toByteArray(StandardCharsets.UTF_8))
        if (!verifier.verify(sigBytes)) {
            return GateResult.HardStop(
                GateFailure("VR-10", "ERR_SIG_INVALID", "Ed25519 signature verification failed for key_id=${wireBundle.keyId}", listOf(wireBundle.keyId))
            )
        }

        return GateResult.Pass(MacroBundle(wireBundle.bundleVersion, wireBundle.keyId, sigStr, slots.sortedBy { it.slotIndex }))
    }

    private fun detectCycle(slots: List<MacroSlot>, byId: Map<String, MacroSlot>): List<String>? {
        val color = HashMap<String, Int>()
        val stack = ArrayList<String>()

        fun dfs(u: String): List<String>? {
            color[u] = 1
            stack.add(u)
            val node = byId[u] ?: return null
            for (v in node.deps) {
                when (color[v] ?: 0) {
                    1 -> {
                        val idx = stack.indexOf(v)
                        return stack.subList(idx, stack.size) + v
                    }
                    0 -> dfs(v)?.let { return it }
                }
            }
            stack.removeAt(stack.size - 1)
            color[u] = 2
            return null
        }

        for (slot in slots) {
            if ((color[slot.macroId] ?: 0) == 0) {
                dfs(slot.macroId)?.let { return it }
            }
        }
        return null
    }

    private fun canonicalizeUnsignedPayload(version: String, keyId: String, slots: List<MacroSlot>): String {
        val canonicalSlots = slots.sortedBy { it.slotIndex }.map { s ->
            CanonicalMacroSlot(
                deps = s.deps,
                exprBytes = s.exprBytes,
                label = s.label,
                layer = s.layer.wireName,
                macroId = s.macroId,
                module = s.module,
                promptTemplate = s.promptTemplate,
                rankAnchor = s.rankAnchor,
                slotIndex = s.slotIndex
            )
        }
        val encoded = strictJson.encodeToString(
            CanonicalUnsignedBundle.serializer(),
            CanonicalUnsignedBundle(bundleVersion = version, keyId = keyId, macros = canonicalSlots)
        )
        // Python json.dumps defaults to ensure_ascii=True: every UTF-16 unit outside 0x20-0x7E that kotlinx
        // leaves raw (DEL and all non-ASCII) becomes \uXXXX (lowercase hex). Controls below 0x20 are already escaped.
        return buildString(encoded.length) {
            for (c in encoded) {
                if (c.code >= 0x7F) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
    }
}

/**
 * Runtime entry point for loading signed 12-key macro bundles. Enforces both
 * [MacroBundleValidator.validateAndVerify] and [ZeroPlaceholderGate.validatePreDispatch]
 * on every slot, failing closed ([GateResult.HardStop]) before any slot is exposed.
 */
object MacroBundleLoader {
    fun loadAndVerify(
        rawJson: String,
        keyMap: Map<String, ByteArray> = PinnedEd25519Keys.KEYS
    ): GateResult<MacroBundle> {
        val verified = when (val res = MacroBundleValidator.validateAndVerify(rawJson, keyMap)) {
            is GateResult.HardStop -> return res
            is GateResult.Pass -> res.value
        }
        for (slot in verified.macros) {
            when (val pre = ZeroPlaceholderGate.validatePreDispatch(slot.promptTemplate, slot.macroId)) {
                is GateResult.HardStop -> return pre
                is GateResult.Pass -> Unit
            }
            when (val labelPre = ZeroPlaceholderGate.validatePreDispatch(slot.label, "${slot.macroId}.label")) {
                is GateResult.HardStop -> return labelPre
                is GateResult.Pass -> Unit
            }
        }
        return GateResult.Pass(verified)
    }
}
