package dev.lattice.edge.gate

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class MacroBundleGateTest {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private fun signedValidBundle(): Pair<String, Map<String, ByteArray>> {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val spki = kp.public.encoded
        val rawPub = spki.copyOfRange(spki.size - 32, spki.size)
        val keyMap = mapOf("k1" to rawPub)

        val slots = MacroBundleValidator.BUILTIN_12_MACRO_IDS.mapIndexed { idx, id ->
            val isCtx = idx < 6
            val layer = if (isCtx) MacroLayer.CONTEXT else MacroLayer.RETROSPECTIVE_COHERENCE
            MacroSlot(
                slotIndex = idx,
                macroId = id,
                label = id.lowercase().replace('_', ' ').take(24),
                module = if (isCtx) "Context.Macros" else "Coherence.Macros",
                layer = layer,
                rankAnchor = layer.requiredRankAnchor,
                promptTemplate = "Execute deterministic step for $id",
                exprBytes = 32,
                deps = emptyList(),
            )
        }

        val canonicalSlots = slots.map { s ->
            CanonicalMacroSlot(
                deps = s.deps,
                exprBytes = s.exprBytes,
                label = s.label,
                layer = s.layer.wireName,
                macroId = s.macroId,
                module = s.module,
                promptTemplate = s.promptTemplate,
                rankAnchor = s.rankAnchor,
                slotIndex = s.slotIndex,
            )
        }
        val unsigned = json.encodeToString(
            CanonicalUnsignedBundle.serializer(),
            CanonicalUnsignedBundle(bundleVersion = "1.0.0", keyId = "k1", macros = canonicalSlots),
        )
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(kp.private)
        signer.update(unsigned.toByteArray(StandardCharsets.UTF_8))
        val sig = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())

        val wire = WireMacroBundle(
            bundleVersion = "1.0.0",
            keyId = "k1",
            signatureEd25519 = sig,
            macros = slots.map { s ->
                WireMacroSlot(
                    slotIndex = s.slotIndex,
                    macroId = s.macroId,
                    label = s.label,
                    module = s.module,
                    layer = s.layer.wireName,
                    rankAnchor = s.rankAnchor,
                    promptTemplate = s.promptTemplate,
                    exprBytes = s.exprBytes,
                    deps = s.deps,
                )
            },
        )
        return json.encodeToString(WireMacroBundle.serializer(), wire) to keyMap
    }

    @Test fun valid_signed_bundle_passes_pure_jvm_serialization() {
        val (raw, keys) = signedValidBundle()
        val res = MacroBundleValidator.validateAndVerify(raw, keys)
        assertTrue(res is GateResult.Pass)
        assertEquals(12, (res as GateResult.Pass).value.macros.size)
    }

    @Test fun fail_closed_on_string_slot_index_type_mismatch() {
        val (raw, keys) = signedValidBundle()
        val broken = raw.replace("\"slot_index\":0", "\"slot_index\":\"0\"")
        val res = MacroBundleValidator.validateAndVerify(broken, keys)
        assertTrue(res is GateResult.HardStop)
        assertEquals("ERR_SCHEMA_TYPE", (res as GateResult.HardStop).failure.code)
    }

    @Test fun zero_placeholder_gate_enforces_zp01_through_zp06() {
        val cases = listOf(
            "ZP-01" to ("Fix " + "TO" + "DO item"),
            "ZP-02" to ("Truncated" + "..."),
            "ZP-03" to ("Fill " + "{{" + "VAR_1" + "}}"),
            "ZP-05" to ("Throw " + "NotImplemented" + "Error here"),
            "ZP-06" to ("Replace " + "[TB" + "D] token"),
        )
        for ((expectedGate, text) in cases) {
            val res = ZeroPlaceholderGate.validatePreDispatch(text, "TEST_MACRO")
            assertTrue("Expected HardStop for $expectedGate", res is GateResult.HardStop)
            assertEquals(expectedGate, (res as GateResult.HardStop).failure.gateId)
        }
        val blankRes = ZeroPlaceholderGate.validatePreDispatch("   ", "TEST_MACRO")
        assertTrue(blankRes is GateResult.HardStop)
        assertEquals("ZP-04", (blankRes as GateResult.HardStop).failure.gateId)
    }
}
