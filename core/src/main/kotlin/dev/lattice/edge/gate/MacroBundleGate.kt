package dev.lattice.edge.gate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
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
    private val ZP_01_MARKER = Regex("""\b(TODO|FIXME|XXX|TBD|CHANGEME)\b""")
    private val ZP_02_ELLIPSIS = Regex("""(?<!\.)\.\.\.(?!\.)""")
    private val ZP_03_TEMPLATE = Regex("""<placeholder[^>]*>|<<NEEDS:[^>]+>>|\{\{[A-Za-z0-9_.-]+\}\}""")

    fun scanText(text: String, targetId: String): GateFailure? {
        ZP_01_MARKER.find(text)?.let {
            return GateFailure("ZP-01", "ERR_PLACEHOLDER_MARKER", "Forbidden marker '${it.value}' in $targetId", listOf(targetId))
        }
        ZP_02_ELLIPSIS.find(text)?.let {
            return GateFailure("ZP-02", "ERR_ELLIPSIS_STUB", "Forbidden ellipsis stub (3-dot) in $targetId", listOf(targetId))
        }
        ZP_03_TEMPLATE.find(text)?.let {
            return GateFailure("ZP-03", "ERR_UNRESOLVED_TEMPLATE", "Unresolved template '${it.value}' in $targetId", listOf(targetId))
        }
        return null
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

    private val canonicalJson = Json { encodeDefaults = true }

    fun validateAndVerify(
        rawJson: String,
        keyMap: Map<String, ByteArray> = PinnedEd25519Keys.KEYS
    ): GateResult<MacroBundle> {
        val parsed = try {
            Json.parseToJsonElement(rawJson)
        } catch (e: Exception) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_INVALID_JSON", "Malformed JSON payload: ${e.message}"))
        }
        val root = parsed as? JsonObject
            ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_INVALID_JSON", "Root JSON value must be an object"))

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

        val bundleVersion = root.optString("bundle_version", "")
        if (bundleVersion != "1.0.0") {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_VERSION", "Unsupported bundle_version: $bundleVersion"))
        }

        val keyId = root.optString("key_id", "")
        val publicKey = PinnedEd25519Keys.resolvePublicKey(keyId, keyMap)
            ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_UNTRUSTED_KEY_ID", "Untrusted key_id: $keyId", listOf(keyId)))

        val sigStr = root.optString("signature_ed25519", "")
        if (!SIG_PATTERN.matches(sigStr)) {
            return GateResult.HardStop(GateFailure("VR-01", "ERR_SIG_MALFORMED", "Malformed Ed25519 signature format"))
        }

        val macrosArray = root["macros"] as? JsonArray
            ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'macros' must be a JSON array"))
        if (macrosArray.size != 12) {
            return GateResult.HardStop(
                GateFailure("VR-01", "ERR_SLOT_COUNT", "Expected exactly 12 macro slots, got ${macrosArray.size}")
            )
        }

        val slots = mutableListOf<MacroSlot>()
        val seenSlots = mutableSetOf<Int>()
        val seenIds = mutableSetOf<String>()

        for (i in 0 until macrosArray.size) {
            val obj = macrosArray[i] as? JsonObject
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

            val slotIndex = obj.optInt("slot_index", -1)
            if (slotIndex !in 0..11 || !seenSlots.add(slotIndex)) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_SLOT_INDEX", "Invalid or duplicate slot_index: $slotIndex"))
            }

            val macroId = obj.optString("macro_id", "")
            if (!ID_PATTERN.matches(macroId) || !seenIds.add(macroId)) {
                return GateResult.HardStop(GateFailure("VR-02", "ERR_MACRO_ID", "Invalid or duplicate macro_id: $macroId", listOf(macroId)))
            }

            val label = obj.optString("label", "")
            if (label.isEmpty() || label.length > 32) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_LABEL_LENGTH", "Invalid label length for $macroId", listOf(macroId)))
            }

            val module = obj.optString("module", "")
            if (!MODULE_PATTERN.matches(module)) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_MODULE_PATTERN", "Invalid module '$module' on $macroId", listOf(macroId)))
            }

            val layerStr = obj.optString("layer", "")
            val layer = MacroLayer.fromWire(layerStr)
                ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_LAYER_ENUM", "Invalid layer '$layerStr' on $macroId", listOf(macroId)))

            val rankAnchor = obj.optString("rank_anchor", "")
            if (rankAnchor != layer.requiredRankAnchor) {
                return GateResult.HardStop(
                    GateFailure("VR-02", "ERR_RANK_ANCHOR_MISMATCH", "Layer '$layerStr' requires rank_anchor '${layer.requiredRankAnchor}', got '$rankAnchor'", listOf(macroId))
                )
            }

            val promptTemplate = obj.optString("prompt_template", "")
            if (promptTemplate.isEmpty()) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_EMPTY_TEMPLATE", "Empty prompt_template on $macroId", listOf(macroId)))
            }
            ZeroPlaceholderGate.scanText(promptTemplate, macroId)?.let { return GateResult.HardStop(it) }
            ZeroPlaceholderGate.scanText(label, "$macroId.label")?.let { return GateResult.HardStop(it) }

            val exprBytes = obj.optInt("expr_bytes", -1)
            if (exprBytes < 0) {
                return GateResult.HardStop(GateFailure("VR-01", "ERR_EXPR_BYTES", "Negative expr_bytes on $macroId", listOf(macroId)))
            }

            val depsArr = obj["deps"] as? JsonArray
                ?: return GateResult.HardStop(GateFailure("VR-01", "ERR_SCHEMA_TYPE", "'deps' must be an array on $macroId", listOf(macroId)))
            val deps = mutableListOf<String>()
            val seenDeps = mutableSetOf<String>()
            for (d in 0 until depsArr.size) {
                val depId = depsArr[d].optString("")
                if (!ID_PATTERN.matches(depId) || !seenDeps.add(depId)) {
                    return GateResult.HardStop(GateFailure("VR-02", "ERR_DEP_INVALID", "Invalid or duplicate dep '$depId' on $macroId", listOf(macroId)))
                }
                if (depId == macroId) {
                    return GateResult.HardStop(GateFailure("VR-02", "ERR_SELF_LOOP", "Self-loop detected on $macroId", listOf(macroId)))
                }
                deps.add(depId)
            }

            slots.add(MacroSlot(slotIndex, macroId, label, module, layer, rankAnchor, promptTemplate, exprBytes, deps))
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

        val canonicalPayload = canonicalizeUnsignedPayload(bundleVersion, keyId, slots)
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
                GateFailure("VR-10", "ERR_SIG_INVALID", "Ed25519 signature verification failed for key_id=$keyId", listOf(keyId))
            )
        }

        return GateResult.Pass(MacroBundle(bundleVersion, keyId, sigStr, slots.sortedBy { it.slotIndex }))
    }

    private fun JsonObject.optString(key: String, default: String): String {
        val el = this[key] ?: return default
        return el.optString(default)
    }

    private fun JsonElement.optString(default: String): String {
        if (this is JsonNull) return default
        val prim = this as? JsonPrimitive ?: return default
        return if (prim.isString) prim.content else default
    }

    private fun JsonObject.optInt(key: String, default: Int): Int {
        val el = this[key] ?: return default
        if (el is JsonNull) return default
        val prim = el as? JsonPrimitive ?: return default
        if (prim.isString) return default
        return prim.intOrNull ?: default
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
        val sortedMacros: JsonArray = buildJsonArray {
            slots.sortedBy { it.slotIndex }.forEach { s ->
                add(
                    buildJsonObject {
                        put("deps", buildJsonArray { s.deps.forEach { d -> add(JsonPrimitive(d)) } })
                        put("expr_bytes", s.exprBytes)
                        put("label", s.label)
                        put("layer", s.layer.wireName)
                        put("macro_id", s.macroId)
                        put("module", s.module)
                        put("prompt_template", s.promptTemplate)
                        put("rank_anchor", s.rankAnchor)
                        put("slot_index", s.slotIndex)
                    }
                )
            }
        }
        val root: JsonObject = buildJsonObject {
            put("bundle_version", version)
            put("key_id", keyId)
            put("macros", sortedMacros)
        }
        return canonicalJson.encodeToString(JsonObject.serializer(), root)
    }
}
