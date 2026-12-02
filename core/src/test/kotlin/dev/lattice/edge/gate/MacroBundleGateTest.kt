package dev.lattice.edge.gate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.EdECPrivateKey
import java.security.interfaces.EdECPublicKey
import java.util.Base64

class MacroBundleGateTest {

    private fun generateEd25519TestKey(keyId: String = "test-k1"): Pair<Map<String, ByteArray>, EdECPrivateKey> {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val pub = kp.public as EdECPublicKey
        val priv = kp.private as EdECPrivateKey
        // EdECPublicKey.getEncoded() is X.509 SPKI DER; raw 32-byte Ed25519 key is the final 32 bytes.
        val spki = pub.encoded
        val rawPub = spki.copyOfRange(spki.size - 32, spki.size)
        return mapOf(keyId to rawPub) to priv
    }

    private fun signCanonicalPayload(
        privKey: EdECPrivateKey,
        bundleVersion: String,
        keyId: String,
        slots: List<MacroSlot>,
        urlSafe: Boolean = true
    ): String {
        val sortedMacros = buildJsonArray {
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
        val root = buildJsonObject {
            put("bundle_version", bundleVersion)
            put("key_id", keyId)
            put("macros", sortedMacros)
        }
        val canonical = Json { encodeDefaults = true }.encodeToString(JsonObject.serializer(), root)
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(privKey)
        signer.update(canonical.toByteArray(StandardCharsets.UTF_8))
        val sigBytes = signer.sign()
        return if (urlSafe) {
            Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)
        } else {
            Base64.getEncoder().encodeToString(sigBytes)
        }
    }

    private fun sample12Slots(
        mutateSlot: (Int, MacroSlot) -> MacroSlot = { _, slot -> slot }
    ): List<MacroSlot> {
        return MacroBundleValidator.BUILTIN_12_MACRO_IDS.mapIndexed { idx, id ->
            val isRetro = idx >= 8
            val layer = if (isRetro) MacroLayer.RETROSPECTIVE_COHERENCE else MacroLayer.CONTEXT
            val base = MacroSlot(
                slotIndex = idx,
                macroId = id,
                label = "Slot $idx",
                module = "lattice.core.slot$idx",
                layer = layer,
                rankAnchor = layer.requiredRankAnchor,
                promptTemplate = "Execute deterministic step for $id",
                exprBytes = 64 + idx,
                deps = if (idx == 9) listOf("AUDIT") else emptyList()
            )
            mutateSlot(idx, base)
        }
    }

    private fun buildSignedBundleJson(
        privKey: EdECPrivateKey,
        slots: List<MacroSlot>,
        bundleVersion: String = "1.0.0",
        keyId: String = "test-k1",
        signatureOverride: String? = null,
        urlSafeSig: Boolean = true,
        extraRootKeys: Map<String, String> = emptyMap(),
        omitRootKeys: Set<String> = emptySet(),
        extraSlotKeysAtIndex: Map<Int, Map<String, String>> = emptyMap()
    ): String {
        val sig = signatureOverride ?: signCanonicalPayload(privKey, bundleVersion, keyId, slots, urlSafeSig)
        val macrosJson = buildJsonArray {
            slots.forEachIndexed { idx, s ->
                val extraForSlot = extraSlotKeysAtIndex[idx].orEmpty()
                add(
                    buildJsonObject {
                        put("slot_index", s.slotIndex)
                        put("macro_id", s.macroId)
                        put("label", s.label)
                        put("module", s.module)
                        put("layer", s.layer.wireName)
                        put("rank_anchor", s.rankAnchor)
                        put("prompt_template", s.promptTemplate)
                        put("expr_bytes", s.exprBytes)
                        put("deps", buildJsonArray { s.deps.forEach { d -> add(JsonPrimitive(d)) } })
                        extraForSlot.forEach { (k, v) -> put(k, v) }
                    }
                )
            }
        }
        val root = buildJsonObject {
            if ("bundle_version" !in omitRootKeys) put("bundle_version", bundleVersion)
            if ("key_id" !in omitRootKeys) put("key_id", keyId)
            if ("signature_ed25519" !in omitRootKeys) put("signature_ed25519", sig)
            if ("macros" !in omitRootKeys) put("macros", macrosJson)
            extraRootKeys.forEach { (k, v) -> put(k, v) }
        }
        return Json.encodeToString(JsonObject.serializer(), root)
    }

    private fun assertHardStop(result: GateResult<*>, expectedGateId: String, expectedCode: String) {
        assertTrue("Expected HardStop for $expectedGateId/$expectedCode, got Pass", result is GateResult.HardStop)
        val failure = (result as GateResult.HardStop).failure
        assertEquals(expectedGateId, failure.gateId)
        assertEquals(expectedCode, failure.code)
    }

    @Test
    fun valid_bundle_passes_and_sorts_slots_by_slotIndex() {
        val (keyMap, privKey) = generateEd25519TestKey("test-k1")
        val unorderedSlots = sample12Slots().reversed()
        val rawJson = buildSignedBundleJson(privKey = privKey, slots = unorderedSlots, keyId = "test-k1", urlSafeSig = true)

        val result = MacroBundleValidator.validateAndVerify(rawJson, keyMap)
        assertTrue("Expected Pass, got $result", result is GateResult.Pass)
        val bundle = (result as GateResult.Pass).value
        assertEquals("1.0.0", bundle.bundleVersion)
        assertEquals("test-k1", bundle.keyId)
        assertEquals(12, bundle.macros.size)
        assertEquals((0..11).toList(), bundle.macros.map { it.slotIndex })
    }

    @Test
    fun canonical_signing_is_invariant_to_input_slot_order_and_supports_standard_base64() {
        val (keyMap, privKey) = generateEd25519TestKey("test-k2")
        val slots = sample12Slots()
        val stdSig = signCanonicalPayload(privKey, "1.0.0", "test-k2", slots.shuffled(), urlSafe = false)
        val rawJson = buildSignedBundleJson(
            privKey = privKey,
            slots = slots.reversed(),
            bundleVersion = "1.0.0",
            keyId = "test-k2",
            signatureOverride = stdSig
        )

        val result = MacroBundleValidator.validateAndVerify(rawJson, keyMap)
        assertTrue("Expected Pass with standard base64 signature and shuffled slot order", result is GateResult.Pass)
    }

    @Test
    fun vr01_rejects_malformed_json_additional_or_missing_root_keys_and_bad_version() {
        val (keyMap, privKey) = generateEd25519TestKey()
        val slots = sample12Slots()

        assertHardStop(MacroBundleValidator.validateAndVerify("{not valid json", keyMap), "VR-01", "ERR_INVALID_JSON")

        val extraRootJson = buildSignedBundleJson(privKey, slots, extraRootKeys = mapOf("unexpected_root" to "x"))
        assertHardStop(MacroBundleValidator.validateAndVerify(extraRootJson, keyMap), "VR-01", "ERR_SCHEMA_ADDITIONAL_PROP")

        val missingRootJson = buildSignedBundleJson(privKey, slots, omitRootKeys = setOf("key_id"))
        assertHardStop(MacroBundleValidator.validateAndVerify(missingRootJson, keyMap), "VR-01", "ERR_SCHEMA_REQUIRED")

        val badVersionJson = buildSignedBundleJson(privKey, slots, bundleVersion = "2.0.0")
        assertHardStop(MacroBundleValidator.validateAndVerify(badVersionJson, keyMap), "VR-01", "ERR_SCHEMA_VERSION")
    }

    @Test
    fun vr01_rejects_untrusted_key_id_malformed_sig_wrong_slot_count_and_slot_constraints() {
        val (keyMap, privKey) = generateEd25519TestKey()
        val slots = sample12Slots()

        val untrustedKeyJson = buildSignedBundleJson(privKey, slots, keyId = "unknown-key")
        assertHardStop(MacroBundleValidator.validateAndVerify(untrustedKeyJson, keyMap), "VR-01", "ERR_UNTRUSTED_KEY_ID")

        val shortSigJson = buildSignedBundleJson(privKey, slots, signatureOverride = "abc123")
        assertHardStop(MacroBundleValidator.validateAndVerify(shortSigJson, keyMap), "VR-01", "ERR_SIG_MALFORMED")

        val dupSlotSlots = sample12Slots { idx, slot -> if (idx == 1) slot.copy(slotIndex = 0) else slot }
        val dupSlotJson = buildSignedBundleJson(privKey, dupSlotSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(dupSlotJson, keyMap), "VR-01", "ERR_SLOT_INDEX")

        val longLabelSlots = sample12Slots { idx, slot -> if (idx == 0) slot.copy(label = "L".repeat(33)) else slot }
        val longLabelJson = buildSignedBundleJson(privKey, longLabelSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(longLabelJson, keyMap), "VR-01", "ERR_LABEL_LENGTH")

        val badModuleSlots = sample12Slots { idx, slot -> if (idx == 0) slot.copy(module = "bad module!") else slot }
        val badModuleJson = buildSignedBundleJson(privKey, badModuleSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(badModuleJson, keyMap), "VR-01", "ERR_MODULE_PATTERN")

        val badLayerSlots = sample12Slots { idx, slot ->
            if (idx == 0) slot.copy(rankAnchor = MacroLayer.RETROSPECTIVE_COHERENCE.requiredRankAnchor) else slot
        }
        val badLayerJson = buildSignedBundleJson(privKey, badLayerSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(badLayerJson, keyMap), "VR-02", "ERR_RANK_ANCHOR_MISMATCH")

        val emptyTemplateSlots = sample12Slots { idx, slot -> if (idx == 0) slot.copy(promptTemplate = "") else slot }
        val emptyTemplateJson = buildSignedBundleJson(privKey, emptyTemplateSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(emptyTemplateJson, keyMap), "VR-01", "ERR_EMPTY_TEMPLATE")

        val negBytesSlots = sample12Slots { idx, slot -> if (idx == 0) slot.copy(exprBytes = -1) else slot }
        val negBytesJson = buildSignedBundleJson(privKey, negBytesSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(negBytesJson, keyMap), "VR-01", "ERR_EXPR_BYTES")

        val extraSlotKeyJson = buildSignedBundleJson(privKey, slots, extraSlotKeysAtIndex = mapOf(0 to mapOf("extra_prop" to "1")))
        assertHardStop(MacroBundleValidator.validateAndVerify(extraSlotKeyJson, keyMap), "VR-01", "ERR_SCHEMA_ADDITIONAL_PROP")
    }

    @Test
    fun vr02_rejects_duplicate_macro_id_self_loop_unresolved_dep_and_cycle() {
        val (keyMap, privKey) = generateEd25519TestKey()

        val dupIdSlots = sample12Slots { idx, slot -> if (idx == 1) slot.copy(macroId = "DECONSTRUCT") else slot }
        assertHardStop(MacroBundleValidator.validateAndVerify(buildSignedBundleJson(privKey, dupIdSlots), keyMap), "VR-02", "ERR_MACRO_ID")

        val selfLoopSlots = sample12Slots { idx, slot -> if (idx == 0) slot.copy(deps = listOf("DECONSTRUCT")) else slot }
        assertHardStop(MacroBundleValidator.validateAndVerify(buildSignedBundleJson(privKey, selfLoopSlots), keyMap), "VR-02", "ERR_SELF_LOOP")

        val unresolvedDepSlots = sample12Slots { idx, slot -> if (idx == 0) slot.copy(deps = listOf("DOES_NOT_EXIST")) else slot }
        assertHardStop(MacroBundleValidator.validateAndVerify(buildSignedBundleJson(privKey, unresolvedDepSlots), keyMap), "VR-02", "ERR_UNRESOLVED_DEP")

        val cycleSlots = sample12Slots { idx, slot ->
            when (idx) {
                0 -> slot.copy(deps = listOf("AUDIT"))
                1 -> slot.copy(deps = listOf("DECONSTRUCT"))
                else -> slot
            }
        }
        assertHardStop(MacroBundleValidator.validateAndVerify(buildSignedBundleJson(privKey, cycleSlots), keyMap), "VR-02", "ERR_CYCLE_DETECTED")
    }

    @Test
    fun vr05_rejects_context_macro_depending_on_retrospective_coherence_macro() {
        val (keyMap, privKey) = generateEd25519TestKey()
        val leakSlots = sample12Slots { idx, slot ->
            if (idx == 0) slot.copy(deps = listOf("BUFFER_ONLY")) else slot
        }
        val rawJson = buildSignedBundleJson(privKey, leakSlots)
        assertHardStop(MacroBundleValidator.validateAndVerify(rawJson, keyMap), "VR-05", "ERR_BOUNDARY_LEAK")
    }

    @Test
    fun vr10_rejects_signature_mismatch_when_canonical_payload_or_signature_bytes_tampered() {
        val (keyMap, privKey) = generateEd25519TestKey("test-k1")
        val slots = sample12Slots()
        val signedWithOriginalSlots = buildSignedBundleJson(privKey, slots, keyId = "test-k1")

        val parsed = Json.parseToJsonElement(signedWithOriginalSlots) as JsonObject
        val sigStr = (parsed["signature_ed25519"] as JsonPrimitive).content
        val sigBytes = Base64.getUrlDecoder().decode(sigStr).also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val flippedSig = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)
        val tamperedSigJson = Json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                parsed.forEach { (k, v) ->
                    if (k == "signature_ed25519") put(k, flippedSig) else put(k, v)
                }
            }
        )

        assertHardStop(MacroBundleValidator.validateAndVerify(tamperedSigJson, keyMap), "VR-10", "ERR_SIG_INVALID")
    }

    @Test
    fun zero_placeholder_gate_covers_zp01_zp02_zp03_and_zp04() {
        val f01 = ZeroPlaceholderGate.scanText("TODO: finish this", "M1")
        assertNotNull(f01)
        assertEquals("ZP-01", f01!!.gateId)
        assertEquals("ERR_PLACEHOLDER_MARKER", f01.code)

        val f02 = ZeroPlaceholderGate.scanText("Continue here ... and stop", "M2")
        assertNotNull(f02)
        assertEquals("ZP-02", f02!!.gateId)
        assertEquals("ERR_ELLIPSIS_STUB", f02.code)

        val f03 = ZeroPlaceholderGate.scanText("Use {{target_var}} now", "M3")
        assertNotNull(f03)
        assertEquals("ZP-03", f03!!.gateId)
        assertEquals("ERR_UNRESOLVED_TEMPLATE", f03.code)

        val f04 = ZeroPlaceholderGate.validatePreDispatch("   \n\t ", "M4")
        assertHardStop(f04, "ZP-04", "ERR_EMPTY_DISPATCH")

        val passed = ZeroPlaceholderGate.validatePreDispatch("Clean expanded prompt", "M5")
        assertTrue(passed is GateResult.Pass)
        assertEquals("Clean expanded prompt", (passed as GateResult.Pass).value)
    }
}
