import base64
import copy
import hashlib
import json
import sys
import unittest
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric import ed25519
from jsonschema import Draft202012Validator, ValidationError

ROOT = Path(__file__).resolve().parent.parent
if str(Path(__file__).resolve().parent) not in sys.path:
    sys.path.insert(0, str(Path(__file__).resolve().parent))

import verify_zp_gate  # noqa: E402

SCHEMA_PATH = ROOT / "docs" / "macro-bundle.v1.schema.json"
if not SCHEMA_PATH.exists():
    SCHEMA_PATH = Path(__file__).resolve().parent / "macro-bundle.v1.schema.json"
GOLDEN_DIR = ROOT / "fixtures" / "golden"

# Production Horus pinned Ed25519 public keys (k1, k2)
# Verified against Alphav00/blok/skills/lighthouse/SIGNING.md & lattice.user.js
HORUS_K1_B64URL = "Tn7w4tMXqhckbiOp3zi24sXqwgK9lWunXQJcnJLNeAc"
HORUS_K2_B64URL = "Eu5UsiCbc6CWQ1u9qburyiv4fRMsravcrBqazfy1J08"

def _decode_b64url_32(s: str) -> bytes:
    raw = base64.urlsafe_b64decode(s + "=" * ((-len(s)) % 4))
    assert len(raw) == 32
    return raw

PINNED_HORUS_KEYS = {
    "k1": ed25519.Ed25519PublicKey.from_public_bytes(_decode_b64url_32(HORUS_K1_B64URL)),
    "k2": ed25519.Ed25519PublicKey.from_public_bytes(_decode_b64url_32(HORUS_K2_B64URL)),
}

# Ephemeral test-only keypairs for exercising positive/negative signature paths without private Horus keys
_TEST_K1_PRIV = ed25519.Ed25519PrivateKey.from_private_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
_TEST_K2_PRIV = ed25519.Ed25519PrivateKey.from_private_bytes(bytes.fromhex("4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb"))
_UNTRUSTED_PRIV = ed25519.Ed25519PrivateKey.from_private_bytes(bytes.fromhex("c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b44ad3f"))

TEST_KEYS = {
    "k1": _TEST_K1_PRIV.public_key(),
    "k2": _TEST_K2_PRIV.public_key(),
}

# Exact 12-key row-major hardware mapping from Alphav00/lattice-edge Macros.kt
MACROS_KT_12 = [
    ("DECONSTRUCT", "Deconstruct", "Context", "context_get", "Break the text into its parts: claims, assumptions, and open questions.", []),
    ("AUDIT", "Audit", "Context", "context_get", "Audit the text for errors, ambiguity, and unsupported claims. List each finding.", ["DECONSTRUCT"]),
    ("EXTRACT", "Extract", "Context", "context_get", "Extract the key facts, names, numbers, and actions as a list.", []),
    ("COMPRESS", "Compress", "Context", "context_get", "Compress the text to the fewest words that keep every fact.", ["EXTRACT"]),
    ("TABLE", "Table", "Context", "context_get", "Format the result as a Markdown table.", ["EXTRACT"]),
    ("YAML_SPEC", "YAML Spec", "Context", "context_get", "Format the result as a YAML spec.", ["EXTRACT"]),
    ("DIFF_PATCH", "Diff Patch", "Retrospective Coherence", "hypo_cognition", "Return only the minimal changes needed, as a patch.", ["AUDIT"]),
    ("RUNBOOK", "Runbook", "Retrospective Coherence", "hypo_cognition", "Rewrite as a numbered runbook of concrete steps.", ["EXTRACT"]),
    ("BUFFER_ONLY", "Buffer Only", "Retrospective Coherence", "hypo_cognition", "Produce output for reference only; it will not replace the text.", []),
    ("VERIFY_COVE", "Verify CoVe", "Retrospective Coherence", "hypo_cognition", "Draft, list verification questions, answer them, then give the verified final.", ["AUDIT"]),
    ("SYNTHESIZE", "Synthesize", "Retrospective Coherence", "hypo_cognition", "Synthesize the points into one coherent summary.", ["DECONSTRUCT", "EXTRACT"]),
    ("THINK_THEN_LOCK", "Think & Lock", "Retrospective Coherence", "hypo_cognition", "Reason briefly, then give one final locked answer with no hedging.", ["VERIFY_COVE"]),
]

ZP_PATTERNS = verify_zp_gate.load_zp_patterns()


def canonical_unsigned_bytes(bundle: Dict[str, Any]) -> bytes:
    payload = {
        "bundle_version": bundle["bundle_version"],
        "key_id": bundle["key_id"],
        "macros": sorted(bundle["macros"], key=lambda m: m["slot_index"]),
    }
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("utf-8")


def sign_bundle(bundle: Dict[str, Any], priv_key: ed25519.Ed25519PrivateKey) -> Dict[str, Any]:
    out = copy.deepcopy(bundle)
    sig = priv_key.sign(canonical_unsigned_bytes(out))
    # Unpadded base64url (86 chars), matching Horus /.well-known/horus/<seq>.json.sig
    out["signature_ed25519"] = base64.urlsafe_b64encode(sig).rstrip(b"=").decode("ascii")
    return out


def _decode_sig(sig_str: str) -> bytes:
    padded = sig_str + "=" * ((-len(sig_str)) % 4)
    if "+" in sig_str or "/" in sig_str:
        return base64.b64decode(padded, validate=True)
    return base64.urlsafe_b64decode(padded)


def validate_macro_bundle(
    bundle: Dict[str, Any],
    schema: Dict[str, Any],
    key_map: Optional[Dict[str, ed25519.Ed25519PublicKey]] = None,
) -> Tuple[bool, str, str]:
    keys = key_map if key_map is not None else PINNED_HORUS_KEYS
    try:
        Draft202012Validator(schema).validate(bundle)
    except ValidationError as exc:
        return False, "VR-01", f"ERR_SCHEMA: {exc.message}"

    macros = bundle["macros"]
    slots = [m["slot_index"] for m in macros]
    if sorted(slots) != list(range(12)):
        return False, "VR-01", "ERR_SLOT_INDEX: Must contain unique slots 0..11"

    ids = [m["macro_id"] for m in macros]
    if len(set(ids)) != len(ids):
        return False, "VR-02", "ERR_MACRO_ID: Duplicate macro_id detected"

    by_id = {m["macro_id"]: m for m in macros}

    for m in macros:
        expected_anchor = "context_get" if m["layer"] == "Context" else "hypo_cognition"
        if m["rank_anchor"] != expected_anchor:
            return False, "VR-02", f"ERR_RANK_ANCHOR_MISMATCH: {m['macro_id']}"

        for gate_id, code, pat in ZP_PATTERNS:
            for field in ("prompt_template", "label"):
                if pat.search(m[field]):
                    return False, gate_id, f"{code}: Forbidden token in {m['macro_id']}.{field}"

        for dep in m["deps"]:
            if dep == m["macro_id"]:
                return False, "VR-02", f"ERR_SELF_LOOP: {m['macro_id']}"
            if dep not in by_id:
                return False, "VR-02", f"ERR_UNRESOLVED_DEP: {m['macro_id']} -> {dep}"
            if m["layer"] == "Context" and by_id[dep]["layer"] == "Retrospective Coherence":
                return False, "VR-05", f"ERR_BOUNDARY_LEAK: {m['macro_id']} -> {dep}"

    color: Dict[str, int] = {}
    stack: List[str] = []

    def dfs(u: str) -> Optional[List[str]]:
        color[u] = 1
        stack.append(u)
        for v in by_id[u]["deps"]:
            c = color.get(v, 0)
            if c == 1:
                idx = stack.index(v)
                return stack[idx:] + [v]
            if c == 0:
                res = dfs(v)
                if res:
                    return res
        stack.pop()
        color[u] = 2
        return None

    for mid in by_id:
        if color.get(mid, 0) == 0:
            cyc = dfs(mid)
            if cyc:
                return False, "VR-02", f"ERR_CYCLE_DETECTED: {' -> '.join(cyc)}"

    key_id = bundle["key_id"]
    if key_id not in keys:
        return False, "VR-01", f"ERR_UNTRUSTED_KEY_ID: {key_id}"

    try:
        sig_bytes = _decode_sig(bundle["signature_ed25519"])
        if len(sig_bytes) != 64:
            return False, "VR-01", "ERR_SIG_MALFORMED: Expected 64 raw signature bytes"
        keys[key_id].verify(sig_bytes, canonical_unsigned_bytes(bundle))
    except (ValueError, InvalidSignature):
        return False, "VR-10", f"ERR_SIG_INVALID: Ed25519 verification failed for {key_id}"

    return True, "PASS", "OK"


def make_valid_bundle(key_id: str = "k1", priv: ed25519.Ed25519PrivateKey = _TEST_K1_PRIV) -> Dict[str, Any]:
    macros = []
    for i, (mid, label, layer, anchor, frag, deps) in enumerate(MACROS_KT_12):
        macros.append({
            "slot_index": i,
            "macro_id": mid,
            "label": label,
            "module": "Context.Macros" if layer == "Context" else "Coherence.Macros",
            "layer": layer,
            "rank_anchor": anchor,
            "prompt_template": frag,
            "expr_bytes": len(frag.encode("utf-8")),
            "deps": list(deps),
        })
    return sign_bundle({"bundle_version": "1.0.0", "key_id": key_id, "macros": macros}, priv)


class MacroGateHardStopTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.schema = json.loads(SCHEMA_PATH.read_text(encoding="utf-8"))
        Draft202012Validator.check_schema(cls.schema)

    def test_00_prod_horus_keys_reject_non_horus_signature(self):
        # Verify production Horus k1/k2 keys match lattice.user.js byte arrays and reject test-signed bundles
        k1_expected = bytes([78, 126, 240, 226, 211, 23, 170, 23, 36, 110, 35, 169, 223, 56, 182, 226, 197, 234, 194, 2, 189, 149, 107, 167, 93, 2, 92, 156, 146, 205, 120, 7])
        k2_expected = bytes([18, 238, 84, 178, 32, 155, 115, 160, 150, 67, 91, 189, 169, 187, 171, 202, 43, 248, 125, 19, 44, 173, 171, 220, 172, 26, 154, 205, 252, 181, 39, 79])
        self.assertEqual(_decode_b64url_32(HORUS_K1_B64URL), k1_expected)
        self.assertEqual(_decode_b64url_32(HORUS_K2_B64URL), k2_expected)

        b = make_valid_bundle("k1", _TEST_K1_PRIV)
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=PINNED_HORUS_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-10")
        self.assertIn("ERR_SIG_INVALID", msg)

    def test_01_valid_k1_and_k2_pass(self):
        for kid, priv in [("k1", _TEST_K1_PRIV), ("k2", _TEST_K2_PRIV)]:
            b = make_valid_bundle(kid, priv)
            self.assertEqual(len(b["signature_ed25519"]), 86)
            ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
            self.assertTrue(ok, msg)
            self.assertEqual(gate, "PASS")

    def test_02_tampered_byte_hard_stop(self):
        b = make_valid_bundle()
        b["macros"][3]["prompt_template"] += " "
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-10")
        self.assertIn("ERR_SIG_INVALID", msg)

    def test_03_missing_signature_hard_stop(self):
        b = make_valid_bundle()
        del b["signature_ed25519"]
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-01")
        self.assertIn("ERR_SCHEMA", msg)

    def test_04_malformed_base64_hard_stop(self):
        b = make_valid_bundle()
        b["signature_ed25519"] = "!" * 86
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-01")

    def test_05_untrusted_key_id_hard_stop(self):
        b = make_valid_bundle("k99", _UNTRUSTED_PRIV)
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-01")

    def test_06_slot_count_not_12_hard_stop(self):
        b = make_valid_bundle()
        b["macros"].pop()
        b = sign_bundle(b, _TEST_K1_PRIV)
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-01")

    def test_07_additional_properties_hard_stop(self):
        b = make_valid_bundle()
        b["debug_bypass"] = True
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-01")

    def test_08_cyclic_deps_hard_stop(self):
        b = make_valid_bundle()
        b["macros"][0]["deps"] = ["AUDIT"]
        b = sign_bundle(b, _TEST_K1_PRIV)
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-02")
        self.assertIn("ERR_CYCLE_DETECTED", msg)

    def test_09_boundary_leak_hard_stop(self):
        b = make_valid_bundle()
        b["macros"][2]["deps"].append("RUNBOOK")
        b = sign_bundle(b, _TEST_K1_PRIV)
        ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
        self.assertFalse(ok)
        self.assertEqual(gate, "VR-05")
        self.assertIn("ERR_BOUNDARY_LEAK", msg)

    def test_10_zero_placeholder_gates(self):
        cases = [
            ("ZP-06", "Replace [" + "TB" + "D] token."),
            ("ZP-01", "Rewrite this " + "TO" + "DO before shipping."),
            ("ZP-02", "Continue output" + "." * 3),
            ("ZP-03", "Insert " + "<<" + "NEEDS:CONTEXT" + ">> here."),
            ("ZP-05", "Throw " + "NotImplemented" + "Error here."),
        ]
        for expected_gate, bad_text in cases:
            b = make_valid_bundle()
            b["macros"][4]["prompt_template"] = bad_text
            b = sign_bundle(b, _TEST_K1_PRIV)
            ok, gate, msg = validate_macro_bundle(b, self.schema, key_map=TEST_KEYS)
            self.assertFalse(ok)
            self.assertEqual(gate, expected_gate)

    def test_11_cross_language_golden_vectors(self):
        keys_doc = json.loads((GOLDEN_DIR / "rfc8032_test_keys.json").read_text(encoding="utf-8"))
        golden_keys = {
            kid: ed25519.Ed25519PublicKey.from_public_bytes(_decode_b64url_32(keys_doc[kid]))
            for kid in ("k1", "k2")
        }
        for filename in ("rfc8032_valid_k1.json", "rfc8032_valid_k2.json"):
            bundle = json.loads((GOLDEN_DIR / filename).read_text(encoding="utf-8"))
            ok, gate, msg = validate_macro_bundle(bundle, self.schema, key_map=golden_keys)
            self.assertTrue(ok, f"{filename} failed: {msg}")
            self.assertEqual(gate, "PASS")
            digest = hashlib.sha256(canonical_unsigned_bytes(bundle)).hexdigest()
            self.assertEqual(digest, keys_doc["canonical_sha256"][filename])

    def test_12_zp_corpus_parity(self):
        # The same corpus runs in MacroBundleGateTest; both languages must give these gate ids.
        doc = json.loads((GOLDEN_DIR / "zp_corpus.json").read_text(encoding="utf-8"))
        for text, expected in doc["cases"]:
            found = next((g for g, _c, pat in ZP_PATTERNS if pat.search(text)), None)
            self.assertEqual(found, expected, text)


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(MacroGateHardStopTests)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    sys.exit(0 if result.wasSuccessful() else 1)
