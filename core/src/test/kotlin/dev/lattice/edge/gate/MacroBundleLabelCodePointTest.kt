package dev.lattice.edge.gate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The schema (docs/macro-bundle.v1.schema.json) caps label at maxLength 32, which JSON Schema counts in
 * code points; the reference verifier scripts/verify_macro_gate.py (jsonschema) does the same.
 *
 * Fixtures were produced with scripts/verify_macro_gate.py and its shipped test key, no new key.
 * Run from the repo root with `python3 -c "..."` or as a script there (needs `cryptography` and `jsonschema`):
 *   import json, sys; sys.path.insert(0, "scripts")
 *   from verify_macro_gate import make_valid_bundle, sign_bundle, validate_macro_bundle, _TEST_K1_PRIV, TEST_KEYS, SCHEMA_PATH
 *   schema = json.loads(SCHEMA_PATH.read_text(encoding="utf-8"))
 *   for n in (20, 32, 33):
 *       b = make_valid_bundle(); b["macros"][0]["label"] = "\U0001F600" * n; b = sign_bundle(b, _TEST_K1_PRIV)
 *       print(n, validate_macro_bundle(b, schema, key_map=TEST_KEYS), json.dumps(b, separators=(",", ":")))
 * n = 20 and n = 32: (True, 'PASS', 'OK'). n = 32 is 64 UTF-16 units, exactly at the cap.
 * n = 33: (False, 'VR-01', "ERR_SCHEMA: ... is too long"). Its signature is valid, so in Python maxLength is the
 *         only failing check. In Kotlin the label check (MacroBundleGate) runs before signature verification,
 *         so that test only guards that the label is rejected, not that the signature would otherwise pass.
 * Ed25519 is deterministic, so rerunning the snippet reproduces all three signatures exactly.
 */
class MacroBundleLabelCodePointTest {
    // Public key of _TEST_K1_PRIV (RFC 8032 test vector 1).
    private val keys = mapOf("k1" to Base64.getUrlDecoder().decode("11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo="))

    private val pythonSignedEmojiLabel = """{"bundle_version":"1.0.0","key_id":"k1","macros":[{"slot_index":0,"macro_id":"DECONSTRUCT","label":"\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00","module":"Context.Macros","layer":"Context","rank_anchor":"context_get","prompt_template":"Break the text into its parts: claims, assumptions, and open questions.","expr_bytes":71,"deps":[]},{"slot_index":1,"macro_id":"AUDIT","label":"Audit","module":"Context.Macros","layer":"Context","rank_anchor":"context_get","prompt_template":"Audit the text for errors, ambiguity, and unsupported claims. List each finding.","expr_bytes":80,"deps":["DECONSTRUCT"]},{"slot_index":2,"macro_id":"EXTRACT","label":"Extract","module":"Context.Macros","layer":"Context","rank_anchor":"context_get","prompt_template":"Extract the key facts, names, numbers, and actions as a list.","expr_bytes":61,"deps":[]},{"slot_index":3,"macro_id":"COMPRESS","label":"Compress","module":"Context.Macros","layer":"Context","rank_anchor":"context_get","prompt_template":"Compress the text to the fewest words that keep every fact.","expr_bytes":59,"deps":["EXTRACT"]},{"slot_index":4,"macro_id":"TABLE","label":"Table","module":"Context.Macros","layer":"Context","rank_anchor":"context_get","prompt_template":"Format the result as a Markdown table.","expr_bytes":38,"deps":["EXTRACT"]},{"slot_index":5,"macro_id":"YAML_SPEC","label":"YAML Spec","module":"Context.Macros","layer":"Context","rank_anchor":"context_get","prompt_template":"Format the result as a YAML spec.","expr_bytes":33,"deps":["EXTRACT"]},{"slot_index":6,"macro_id":"DIFF_PATCH","label":"Diff Patch","module":"Coherence.Macros","layer":"Retrospective Coherence","rank_anchor":"hypo_cognition","prompt_template":"Return only the minimal changes needed, as a patch.","expr_bytes":51,"deps":["AUDIT"]},{"slot_index":7,"macro_id":"RUNBOOK","label":"Runbook","module":"Coherence.Macros","layer":"Retrospective Coherence","rank_anchor":"hypo_cognition","prompt_template":"Rewrite as a numbered runbook of concrete steps.","expr_bytes":48,"deps":["EXTRACT"]},{"slot_index":8,"macro_id":"BUFFER_ONLY","label":"Buffer Only","module":"Coherence.Macros","layer":"Retrospective Coherence","rank_anchor":"hypo_cognition","prompt_template":"Produce output for reference only; it will not replace the text.","expr_bytes":64,"deps":[]},{"slot_index":9,"macro_id":"VERIFY_COVE","label":"Verify CoVe","module":"Coherence.Macros","layer":"Retrospective Coherence","rank_anchor":"hypo_cognition","prompt_template":"Draft, list verification questions, answer them, then give the verified final.","expr_bytes":78,"deps":["AUDIT"]},{"slot_index":10,"macro_id":"SYNTHESIZE","label":"Synthesize","module":"Coherence.Macros","layer":"Retrospective Coherence","rank_anchor":"hypo_cognition","prompt_template":"Synthesize the points into one coherent summary.","expr_bytes":48,"deps":["DECONSTRUCT","EXTRACT"]},{"slot_index":11,"macro_id":"THINK_THEN_LOCK","label":"Think & Lock","module":"Coherence.Macros","layer":"Retrospective Coherence","rank_anchor":"hypo_cognition","prompt_template":"Reason briefly, then give one final locked answer with no hedging.","expr_bytes":66,"deps":["VERIFY_COVE"]}],"signature_ed25519":"pfMIkQAkUg_v6GKaBlReYFStcUft7g9MhV7wwsP35gFvco_IKJIZMhCmNFxfXd7A9pyObGm4CI_GRAXpgNyzBQ"}"""

    private val emoji20 = "\\ud83d\\ude00".repeat(20)
    private val emoji33 = "\\ud83d\\ude00".repeat(33)

    /** Same bundle with label = 33 x U+1F600, signed by the same Python signer and key (see class comment). */
    private val pythonSignedEmojiLabel33 = pythonSignedEmojiLabel
        .replace("\"label\":\"$emoji20\"", "\"label\":\"$emoji33\"")
        .replace(Regex("\"signature_ed25519\":\"[^\"]+\""), "\"signature_ed25519\":\"uozVI3EGhrMsfRtonccgnQj3zeDyTtio365dvIMa1ZM3pk79yQrs3yOCEtVb71fyjsQ5a0D3yzc52TP8S9yiBw\"")

    private val emoji32 = "\\ud83d\\ude00".repeat(32)

    /** Same bundle with label = 32 x U+1F600 (64 UTF-16 units), signed by the same Python signer and key. */
    private val pythonSignedEmojiLabel32 = pythonSignedEmojiLabel
        .replace("\"label\":\"$emoji20\"", "\"label\":\"$emoji32\"")
        .replace(Regex("\"signature_ed25519\":\"[^\"]+\""), "\"signature_ed25519\":\"8pEZaL19HX6XsFIbwoyBWvlubfgLC74vjwGf3PgN8OzwqGRFh8zivz8YI30kbiEmw-mG7vJ0OBqmJ5tVVo1cCA\"")

    @Test fun label_of_exactly_32_astral_code_points_is_at_the_cap_and_passes() {
        assertTrue("fixture rewrite did not apply", pythonSignedEmojiLabel32.contains(emoji32) && !pythonSignedEmojiLabel32.contains(emoji33))
        val res = MacroBundleValidator.validateAndVerify(pythonSignedEmojiLabel32, keys)
        assertTrue("Expected Pass for a 32-code-point (64 UTF-16 unit) label, got $res", res is GateResult.Pass<*>)
    }

    @Test fun label_of_20_astral_code_points_is_within_the_32_character_cap() {
        val res = MacroBundleValidator.validateAndVerify(pythonSignedEmojiLabel, keys)
        assertTrue("Expected Pass for a 20-code-point label, got $res", res is GateResult.Pass<*>)
    }

    @Test fun label_of_33_astral_code_points_is_still_rejected_with_err_label_length() {
        assertTrue("fixture rewrite did not apply", pythonSignedEmojiLabel33.contains(emoji33))
        val res = MacroBundleValidator.validateAndVerify(pythonSignedEmojiLabel33, keys)
        assertTrue("Expected HardStop for a 33-code-point label, got $res", res is GateResult.HardStop)
        assertEquals("ERR_LABEL_LENGTH", (res as GateResult.HardStop).failure.code)
    }
}
