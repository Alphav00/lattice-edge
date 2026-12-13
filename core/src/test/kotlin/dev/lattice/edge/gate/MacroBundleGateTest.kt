package dev.lattice.edge.gate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    // Produced by Python json.dumps(payload, sort_keys=True, separators=(",", ":")), the reference
    // signer in scripts/verify_macro_gate.py (ensure_ascii defaults to True: non-ASCII -> \uXXXX).
    private val pythonCanonicalNonAscii: String =
        """{"bundle_version":"1.0.0","key_id":"k1","macros":[""" +
            """{"deps":[],"expr_bytes":20,"label":"Deconstruct","layer":"Context","macro_id":"DECONSTRUCT","module":"Context.Macros","prompt_template":"Run step DECONSTRUCT","rank_anchor":"context_get","slot_index":0},""" +
            """{"deps":[],"expr_bytes":14,"label":"Audit","layer":"Context","macro_id":"AUDIT","module":"Context.Macros","prompt_template":"Run step AUDIT","rank_anchor":"context_get","slot_index":1},""" +
            """{"deps":[],"expr_bytes":16,"label":"R\u00e9sum\u00e9","layer":"Context","macro_id":"EXTRACT","module":"Context.Macros","prompt_template":"Run step EXTRACT","rank_anchor":"context_get","slot_index":2},""" +
            """{"deps":[],"expr_bytes":17,"label":"Compress","layer":"Context","macro_id":"COMPRESS","module":"Context.Macros","prompt_template":"Run step COMPRESS","rank_anchor":"context_get","slot_index":3},""" +
            """{"deps":[],"expr_bytes":14,"label":"Table","layer":"Context","macro_id":"TABLE","module":"Context.Macros","prompt_template":"Run step TABLE","rank_anchor":"context_get","slot_index":4},""" +
            """{"deps":[],"expr_bytes":18,"label":"Yaml_Spec","layer":"Context","macro_id":"YAML_SPEC","module":"Context.Macros","prompt_template":"Run step YAML_SPEC","rank_anchor":"context_get","slot_index":5},""" +
            """{"deps":[],"expr_bytes":19,"label":"Diff_Patch","layer":"Retrospective Coherence","macro_id":"DIFF_PATCH","module":"Coherence.Macros","prompt_template":"Run step DIFF_PATCH","rank_anchor":"hypo_cognition","slot_index":6},""" +
            """{"deps":[],"expr_bytes":16,"label":"Runbook","layer":"Retrospective Coherence","macro_id":"RUNBOOK","module":"Coherence.Macros","prompt_template":"Run step RUNBOOK","rank_anchor":"hypo_cognition","slot_index":7},""" +
            """{"deps":[],"expr_bytes":20,"label":"Buffer_Only","layer":"Retrospective Coherence","macro_id":"BUFFER_ONLY","module":"Coherence.Macros","prompt_template":"Run step BUFFER_ONLY","rank_anchor":"hypo_cognition","slot_index":8},""" +
            """{"deps":[],"expr_bytes":20,"label":"Verify_Cove","layer":"Retrospective Coherence","macro_id":"VERIFY_COVE","module":"Coherence.Macros","prompt_template":"Run step VERIFY_COVE","rank_anchor":"hypo_cognition","slot_index":9},""" +
            """{"deps":[],"expr_bytes":19,"label":"Synthesize","layer":"Retrospective Coherence","macro_id":"SYNTHESIZE","module":"Coherence.Macros","prompt_template":"Run step SYNTHESIZE","rank_anchor":"hypo_cognition","slot_index":10},""" +
            """{"deps":[],"expr_bytes":39,"label":"Think_Then_Lock","layer":"Retrospective Coherence","macro_id":"THINK_THEN_LOCK","module":"Coherence.Macros","prompt_template":"Reason briefly \u2014 then lock the answer","rank_anchor":"hypo_cognition","slot_index":11}]}"""

    /** Same bundle with DEL, U+2028 and an astral emoji, as python3 json.dumps writes them (all escaped). */
    private val pythonCanonicalEdgeChars: String =
        pythonCanonicalNonAscii.substringBefore("""{"deps":[],"expr_bytes":39,"label":"Think_Then_Lock"""") +
            """{"deps":[],"expr_bytes":31,"label":"Think_Then_Lock","layer":"Retrospective Coherence","macro_id":"THINK_THEN_LOCK","module":"Coherence.Macros","prompt_template":"Edge \u007f del \u2028 ls \ud83d\ude00 emoji \u00e9","rank_anchor":"hypo_cognition","slot_index":11}]}"""

    /** Signs [canonical] (python3 output) and checks the gate accepts the matching wire bundle. */
    private fun verifyPythonSigned(canonical: String): GateResult<*> {
        val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val spki = kp.public.encoded
        val keyMap = mapOf("k1" to spki.copyOfRange(spki.size - 32, spki.size))

        val signer = Signature.getInstance("Ed25519")
        signer.initSign(kp.private)
        signer.update(canonical.toByteArray(StandardCharsets.UTF_8))
        val sig = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())

        // The wire bundle carries the same values, with the non-ASCII characters as real characters.
        val unsigned = json.parseToJsonElement(canonical) as JsonObject
        val wire = JsonObject(unsigned + ("signature_ed25519" to JsonPrimitive(sig))).toString()
        return MacroBundleValidator.validateAndVerify(wire, keyMap)
    }

    @Test fun non_ascii_bundle_signed_by_python_reference_signer_passes() {
        val unsigned = json.parseToJsonElement(pythonCanonicalNonAscii).toString()
        assertTrue("Fixture must contain raw non-ASCII text", unsigned.contains("R\u00e9sum\u00e9") && unsigned.contains("\u2014"))
        val res = verifyPythonSigned(pythonCanonicalNonAscii)
        assertTrue("Expected Pass, got $res", res is GateResult.Pass<*>)
    }

    @Test fun del_line_separator_and_emoji_signed_by_python_reference_signer_pass() {
        val unsigned = json.parseToJsonElement(pythonCanonicalEdgeChars).toString()
        assertTrue("Fixture must contain raw DEL, U+2028 and an emoji", unsigned.contains("\u007f") && unsigned.contains("\u2028") && unsigned.contains("\ud83d\ude00"))
        val res = verifyPythonSigned(pythonCanonicalEdgeChars)
        assertTrue("Expected Pass, got $res", res is GateResult.Pass<*>)
    }

    // ZP-01 word boundaries must match scripts/verify_macro_gate.py. Every expectation below was checked
    // with Python 3.13: re.search(r'\b(TO' + 'DO|FIX' + 'ME|X' + 'XX|TB' + 'D|CHANGE' + 'ME)\b', s). "No fire" means Python
    // returns None, "fires" means it returns a match.

    /** Unicode letters glued to a marker, including a supplementary-plane letter, do not fire ZP-01. */
    @Test fun zp01_does_not_fire_on_marker_glued_to_unicode_letters() {
        // \uD801\uDC00 is U+10400 DESERET CAPITAL LETTER LONG I (Lu), \u4E2D is a CJK ideograph (Lo).
        for (s in listOf("\u00C9TODO", "TODO\u00E9", "\u0394XXX", "na\u00EFveFIXME\u00E9", "\uD801\uDC00TODO", "\u4E2DTODO")) {
            assertNull("ZP-01 fired on '$s' but Python's \\b does not", ZeroPlaceholderGate.scanText(s, "M"))
        }
        // Real markers are still caught.
        assertEquals("ZP-01", ZeroPlaceholderGate.scanText("\u00C9t\u00E9 TODO here", "M")?.gateId)
    }

    /** Digits of any kind (Nd, No) and underscore glued to a marker do not fire ZP-01. */
    @Test fun zp01_does_not_fire_on_marker_glued_to_digits_or_underscore() {
        // \u00B2 SUPERSCRIPT TWO and \u2460 CIRCLED DIGIT ONE are No; \u0661 ARABIC-INDIC ONE is Nd;
        // \uD835\uDFCE is U+1D7CE MATHEMATICAL BOLD DIGIT ZERO (Nd).
        for (s in listOf("1TODO", "TODO2", "_TODO", "TODO_", "\u00B2TODO", "TODO\u00B2", "\u2460TODO", "\u0661TODO", "TODO\uD835\uDFCE")) {
            assertNull("ZP-01 fired on '$s' but Python's \\b does not", ZeroPlaceholderGate.scanText(s, "M"))
        }
    }

    /** Combining marks, ZWJ and ZWNJ are not word characters in Python, so a marker next to them fires. */
    @Test fun zp01_fires_next_to_combining_marks_and_joiners() {
        // \u0301 COMBINING ACUTE ACCENT (Mn), \u200D ZWJ, \u200C ZWNJ, \uD83D\uDE00 is U+1F600 (So).
        for (s in listOf("TODO\u0301", "e\u0301TODO", "\u200DTODO", "TODO\u200D", "TODO\u200C", "\uD83D\uDE00TODO")) {
            assertEquals("ZP-01 missed '$s' but Python's \\b matches", "ZP-01", ZeroPlaceholderGate.scanText(s, "M")?.gateId)
        }
    }

    /** A glued marker that is rejected must not hide a later real marker in the same text. */
    @Test fun zp01_rejected_marker_does_not_hide_later_marker() {
        val res = ZeroPlaceholderGate.scanText("\u0394XXX " + "TB" + "D", "M")
        assertEquals("ZP-01", res?.gateId)
        assertEquals("ERR_PLACEHOLDER_MARKER", res?.code)
        assertTrue(res!!.message.contains("'" + "TB" + "D'"))
    }

    /** Plain ASCII markers still fire ZP-01 exactly as before. */
    @Test fun zp01_still_fires_on_plain_ascii_markers() {
        for (s in listOf("TODO", "x TODO y", "(FIXME)", "see XXX.", "CHANGEME")) {
            assertEquals("ZP-01 missed '$s'", "ZP-01", ZeroPlaceholderGate.scanText(s, "M")?.gateId)
        }
    }

    @Test fun cross_language_golden_vectors_verify_via_macro_bundle_loader() {
        val goldenDir = listOf(java.io.File("fixtures/golden"), java.io.File("../fixtures/golden")).first { it.isDirectory }
        val keysObj = json.parseToJsonElement(java.io.File(goldenDir, "rfc8032_test_keys.json").readText()) as JsonObject
        val keyMap = mapOf(
            "k1" to Base64.getUrlDecoder().decode((keysObj["k1"] as JsonPrimitive).content),
            "k2" to Base64.getUrlDecoder().decode((keysObj["k2"] as JsonPrimitive).content),
        )
        for (file in listOf("rfc8032_valid_k1.json", "rfc8032_valid_k2.json")) {
            val raw = java.io.File(goldenDir, file).readText()
            val res = MacroBundleLoader.loadAndVerify(raw, keyMap)
            assertTrue("Golden vector $file failed: $res", res is GateResult.Pass)
            assertEquals(12, (res as GateResult.Pass).value.macros.size)
        }
    }

    @Test fun zp_corpus_matches_python() {
        // scripts/verify_macro_gate.py test_12 runs the same file; both must give these gate ids.
        val dir = listOf(java.io.File("fixtures/golden"), java.io.File("../fixtures/golden")).first { it.isDirectory }
        val doc = Json.parseToJsonElement(java.io.File(dir, "zp_corpus.json").readText()).jsonObject
        for (case in doc.getValue("cases").jsonArray) {
            val (text, expected) = case.jsonArray.let { it[0].jsonPrimitive.content to it[1].jsonPrimitive.contentOrNull }
            assertEquals(text, expected, ZeroPlaceholderGate.scanText(text, "corpus")?.gateId)
        }
    }
}
