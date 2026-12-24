#!/usr/bin/env python3
"""Standalone automated unit tests for Phase 0A Foundry Atlas State schema.

Run from docs/foundry-atlas/:
    python3 -m unittest -v test_foundry_atlas_state.py
"""

from __future__ import annotations

import copy
import json
import pathlib
import sys
import unittest

import jsonschema
from pydantic import ValidationError

HERE = pathlib.Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from foundry_atlas_state import (
    FORBIDDEN_CLOUD_KEYS,
    IMPORT_VALIDATOR_MAX_BYTES,
    FoundryAtlasState,
    assert_import_boundary_clean,
    evaluate_projection_manifest,
)
from verify_phase0a import (
    apply_projection_mutation,
    apply_schema_mutation,
    build_valid_state_baseline,
)

EXPECTED_FIVE_FORBIDDEN_KEYS = (
    "cloud_rules",
    "never_ai_packages",
    "allow_cloud_everywhere",
    "allowCloudEverywhere",
    "cloud_everywhere",
)


class TestFoundryAtlasState(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.schema = json.loads((HERE / "foundry-atlas-state.schema.json").read_text(encoding="utf-8"))
        cls.manifest = json.loads((HERE / "phase0a-projection-manifest.json").read_text(encoding="utf-8"))
        cls.fixtures = json.loads((HERE / "validation-fixtures.json").read_text(encoding="utf-8"))
        cls.readme_text = (HERE / "README.md").read_text(encoding="utf-8")
        cls.validator = jsonschema.Draft202012Validator(cls.schema)
        cls.baseline = build_valid_state_baseline()

    def test_valid_baseline_passes_json_schema_and_pydantic(self) -> None:
        schema_errors = list(self.validator.iter_errors(self.baseline))
        self.assertEqual(schema_errors, [], f"Unexpected schema errors: {schema_errors}")

        parsed = FoundryAtlasState.model_validate(self.baseline)
        self.assertEqual(parsed.contract_status, "PROPOSED")
        assert_import_boundary_clean(self.baseline, len(json.dumps(self.baseline).encode("utf-8")))

    def test_valid_fixture_baseline_passes_json_schema_and_pydantic(self) -> None:
        fixture_base = copy.deepcopy(self.fixtures["valid_baseline_state_vector"])
        schema_errors = list(self.validator.iter_errors(fixture_base))
        self.assertEqual(schema_errors, [], f"Fixture baseline schema errors: {schema_errors}")

        parsed = FoundryAtlasState.model_validate(fixture_base)
        self.assertEqual(parsed.contract_status, "PROPOSED")
        assert_import_boundary_clean(fixture_base, len(json.dumps(fixture_base).encode("utf-8")))

    def test_valid_baseline_manifest_passes_all_gates(self) -> None:
        gate_results = evaluate_projection_manifest(self.manifest)
        self.assertGreaterEqual(len(gate_results), 6)
        for gate_id, res in gate_results.items():
            self.assertEqual(res["status"], "PASS", f"Gate {gate_id} failed: {res}")

    def test_all_negative_schema_controls_fail(self) -> None:
        controls = self.fixtures["schema_negative_controls"]
        self.assertEqual(len(controls), 8)
        for ctrl in controls:
            cid = ctrl["test_case_id"]
            with self.subTest(control=cid):
                mutated = apply_schema_mutation(self.baseline, cid)
                schema_errors = list(self.validator.iter_errors(mutated))
                py_failed = False
                try:
                    assert_import_boundary_clean(mutated)
                    FoundryAtlasState.model_validate(mutated)
                except (ValueError, ValidationError):
                    py_failed = True

                self.assertTrue(py_failed, f"{cid} unexpectedly passed Pydantic/boundary validation")
                if cid != "NEG_SCHEMA_08_UNEXECUTED_OBSERVED_TELEMETRY_MISMATCH":
                    self.assertGreater(len(schema_errors), 0, f"{cid} unexpectedly passed JSON Schema")

    def test_all_negative_projection_controls_fail_expected_gate(self) -> None:
        controls = self.fixtures["projection_negative_controls"]
        self.assertEqual(len(controls), 7)
        for ctrl in controls:
            cid = ctrl["test_case_id"]
            expected_gate = ctrl["expected_failed_gate"]
            expected_disp = ctrl["expected_disposition"]
            with self.subTest(control=cid):
                mutated = apply_projection_mutation(self.manifest, ctrl)
                gate_results = evaluate_projection_manifest(mutated)
                self.assertEqual(gate_results[expected_gate]["status"], "FAIL", f"{cid}: {expected_gate} did not FAIL")
                self.assertEqual(
                    gate_results[expected_gate]["disposition"],
                    expected_disp,
                    f"{cid}: expected disposition {expected_disp}, got {gate_results[expected_gate]['disposition']}",
                )

    def test_neg_proj_03_explicit_zero_substitution_blocked_at_gate_03(self) -> None:
        matches = [
            c for c in self.fixtures["projection_negative_controls"]
            if c["test_case_id"].startswith("NEG_PROJ_03")
        ]
        self.assertEqual(len(matches), 1)
        mutated = apply_projection_mutation(self.manifest, matches[0])
        gate_results = evaluate_projection_manifest(mutated)
        self.assertEqual(gate_results["GATE_03_MEASUREMENT_NULLITY"]["status"], "FAIL")
        self.assertEqual(gate_results["GATE_03_MEASUREMENT_NULLITY"]["disposition"], "BLOCKED")

    def test_forbidden_cloud_keys_constant_has_all_five_keys(self) -> None:
        self.assertEqual(FORBIDDEN_CLOUD_KEYS, frozenset(EXPECTED_FIVE_FORBIDDEN_KEYS))
        self.assertEqual(len(FORBIDDEN_CLOUD_KEYS), 5)

    def test_all_five_forbidden_keys_rejected_individually(self) -> None:
        for key in EXPECTED_FIVE_FORBIDDEN_KEYS:
            with self.subTest(forbidden_key=key):
                mutated = copy.deepcopy(self.baseline)
                mutated[key] = True

                with self.assertRaisesRegex(ValueError, key):
                    assert_import_boundary_clean(mutated)

                schema_errors = list(self.validator.iter_errors(mutated))
                self.assertGreater(len(schema_errors), 0, f"JSON Schema accepted forbidden key {key!r}")

                with self.assertRaises(ValidationError):
                    FoundryAtlasState.model_validate(mutated)

    def test_oversize_payload_rejected_above_max_bytes(self) -> None:
        self.assertEqual(IMPORT_VALIDATOR_MAX_BYTES, 262_144)
        # Exact limit passes
        assert_import_boundary_clean(self.baseline, IMPORT_VALIDATOR_MAX_BYTES)
        # 1 byte over limit fails cleanly
        with self.assertRaisesRegex(ValueError, "MAX_BYTES"):
            assert_import_boundary_clean(self.baseline, IMPORT_VALIDATOR_MAX_BYTES + 1)

    def test_unresolved_dictionary_status_and_72_not_run_invariant(self) -> None:
        parsed = FoundryAtlasState.model_validate(self.baseline)
        self.assertEqual(
            parsed.canonical_dictionary.status,
            "UNRESOLVED_PENDING_CANONICAL_FOUNDRY_DICTIONARY",
        )
        self.assertEqual(
            self.fixtures["canonical_dictionary_status"],
            "UNRESOLVED_PENDING_CANONICAL_FOUNDRY_DICTIONARY",
        )
        all_slots = [slot for slots in parsed.state_vector.values() for slot in slots.values()]
        self.assertEqual(len(parsed.state_vector), 6)
        self.assertEqual(len(all_slots), 72)
        self.assertEqual(parsed.summary_counts.total_facets, 72)
        self.assertEqual(parsed.summary_counts.NOT_RUN, 72)
        self.assertEqual(parsed.summary_counts.OBSERVED, 0)
        self.assertEqual(parsed.summary_counts.MISSING, 0)
        self.assertEqual(parsed.summary_counts.INVALID, 0)
        self.assertEqual(parsed.summary_counts.numeric_values_present, 0)
        self.assertTrue(all(f.observation_state == "NOT_RUN" for f in all_slots))
        self.assertTrue(all(f.value is None for f in all_slots))
        self.assertTrue(all(f.definition_status == "UNRESOLVED" for f in all_slots))

    def test_proposed_non_canonical_state_invariant(self) -> None:
        self.assertEqual(self.baseline["contract_status"], "PROPOSED")
        self.assertEqual(self.fixtures["contract_status"], "PROPOSED")
        first_heading = self.readme_text.splitlines()[0]
        self.assertNotIn("canonical", first_heading.lower())
        self.assertIn("PROPOSED", first_heading)
        desc = self.schema.get("description", "")
        self.assertTrue(desc.startswith("PROPOSED"), f"Schema description must start with PROPOSED: {desc!r}")
        self.assertIn("UNRESOLVED_PENDING_CANONICAL_FOUNDRY_DICTIONARY", desc)
        self.assertNotIn("canonical phase 0a", desc.lower())

    def test_no_external_drive_file_id_in_package(self) -> None:
        forbidden_marker = "1AVpPpZ7eaLUw4TJB" + "tNinBnIklcl6DowE"
        for path in sorted(HERE.iterdir()):
            if path.is_file():
                text = path.read_text(encoding="utf-8")
                self.assertNotIn(forbidden_marker, text, f"External Drive ID found in {path.name}")
                forbidden_key = "excluded_prompt_" + "drive_id"
                self.assertNotIn(forbidden_key, text, f"{forbidden_key} found in {path.name}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
