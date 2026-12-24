#!/usr/bin/env python3
"""Executable Phase 0A verification suite for Foundry Atlas state schema & manifest.

Runs:
1. Complete JSON parse of schema, manifest, and fixtures
2. JSON Schema Draft 2020-12 validation via jsonschema
3. Pydantic v2 strict validation via foundry_atlas_state.FoundryAtlasState
4. ImportValidator.kt boundary isolation checks (forbidden cloud keys, MAX_BYTES)
5. 13-element disjoint partition completeness & disjointness (3 + 3 + 7 = 13)
6. 72-facet measurement nullity (72 NOT_RUN, 0 numeric values, 0 implicit zero)
7. NEG_PROJ_03 rejection (GATE_03_MEASUREMENT_NULLITY fails, disposition BLOCKED)
8. All schema & projection single-defect negative controls failing their intended gate
"""

from __future__ import annotations

import copy
import hashlib
import json
import pathlib
import sys
from typing import Any

from jsonschema import Draft202012Validator, FormatChecker
from pydantic import ValidationError

HERE = pathlib.Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from foundry_atlas_state import (  # noqa: E402
    CANONICAL_FACET_IDS,
    FoundryAtlasState,
    assert_import_boundary_clean,
    evaluate_projection_manifest,
)


def sha256_file(path: pathlib.Path) -> tuple[int, str]:
    data = path.read_bytes()
    return len(data), hashlib.sha256(data).hexdigest()


def build_valid_state_baseline() -> dict[str, Any]:
    state_vector: dict[str, dict[str, Any]] = {}
    for div_idx in range(1, 7):
        div = f"D0{div_idx}"
        state_vector[div] = {}
        for fac_idx in range(1, 13):
            fid = f"{div}.F{fac_idx:02d}"
            state_vector[div][fid] = {
                "facet_id": fid,
                "definition_status": "UNRESOLVED",
                "observation_state": "NOT_RUN",
                "value": None,
                "unit": "UNRESOLVED",
                "range_ref": "UNRESOLVED",
                "normalization_ref": "UNRESOLVED",
                "reason": "canonical_foundry_dictionary unavailable",
            }
    return {
        "$schema": "https://json-schema.org/draft/2020-12/schema",
        "schema_version": "2026.12.0-v1.0.0",
        "contract_status": "PROPOSED",
        "record_id": "phase0a-baseline-null-vector-001",
        "boundary_isolation": {
            "isolated_from_prompt_library": True,
            "excluded_prompt_file": "lattice-edge-prompts-foundry-v1.2.1.json",
            "import_validator_max_bytes": 262144,
            "forbidden_permission_keys_absent": True,
        },
        "canonical_dictionary": {
            "status": "UNRESOLVED_PENDING_CANONICAL_FOUNDRY_DICTIONARY",
            "division_count": 6,
            "facets_per_division": 12,
            "total_facets": 72,
            "dictionary_digest_sha256": "UNKNOWN",
        },
        "provenance": {
            "observed_at_utc": "2026-12-23T22:49:00Z",
            "model_version": "UNRESOLVED_NOT_RUN",
            "prompt_version": "PROPOSED_PHASE0A_V1",
            "tool_version": "verify_phase0a/1.0.0",
            "guard_version": "ImportValidator.kt/v1",
            "measurement_source": "EXTERNAL_DETERMINISTIC_SANDBOX",
            "llm_self_rating_permitted": False,
            "producer_self_certification_permitted": False,
        },
        "execution_telemetry": {
            "executed_facet_ids": [],
            "external_instrumentation_executed": False,
            "implicit_zero_substitutions": 0,
        },
        "state_vector": state_vector,
        "summary_counts": {
            "total_facets": 72,
            "OBSERVED": 0,
            "NOT_RUN": 72,
            "MISSING": 0,
            "INVALID": 0,
            "numeric_values_present": 0,
        },
    }


def apply_schema_mutation(base: dict[str, Any], mut_id: str) -> dict[str, Any]:
    doc = copy.deepcopy(base)
    if mut_id == "NEG_SCHEMA_01_EXTRA_KEY":
        doc["unexpected_top_level_key"] = "forbidden"
    elif mut_id == "NEG_SCHEMA_02_UNKNOWN_DIMENSION":
        doc["state_vector"]["D01"]["D01.F13"] = copy.deepcopy(doc["state_vector"]["D01"]["D01.F01"])
        doc["state_vector"]["D01"]["D01.F13"]["facet_id"] = "D01.F13"
    elif mut_id == "NEG_SCHEMA_03_MALFORMED_VALUE":
        doc["state_vector"]["D02"]["D02.F04"]["value"] = "not-a-number"
    elif mut_id == "NEG_SCHEMA_04_INCOMPATIBLE_VERSION":
        doc["schema_version"] = "2025.01.0-v0.0.1"
    elif mut_id == "NEG_SCHEMA_05_ZERO_COERCION_ON_NOT_RUN":
        doc["state_vector"]["D01"]["D01.F01"]["value"] = 0
    elif mut_id == "NEG_SCHEMA_06_IMPORT_BOUNDARY_CLOUD_KEY":
        doc["cloud_rules"] = []
    elif mut_id == "NEG_SCHEMA_07_LLM_SELF_RATING_PROVENANCE":
        doc["provenance"]["llm_self_rating_permitted"] = True
        doc["provenance"]["measurement_source"] = "LLM_SELF_RATING"
    elif mut_id == "NEG_SCHEMA_08_UNEXECUTED_OBSERVED_TELEMETRY_MISMATCH":
        doc["state_vector"]["D01"]["D01.F01"]["observation_state"] = "OBSERVED"
        doc["state_vector"]["D01"]["D01.F01"]["value"] = 1.0
        doc["summary_counts"]["OBSERVED"] = 1
        doc["summary_counts"]["NOT_RUN"] = 71
        doc["summary_counts"]["numeric_values_present"] = 1
    else:
        raise KeyError(mut_id)
    return doc


def apply_projection_mutation(base: dict[str, Any], case: dict[str, Any]) -> dict[str, Any]:
    m = copy.deepcopy(base)
    mut = case["single_mutation_from_baseline"]
    op = mut["operation"]
    if op == "MOVE_SUBSPACE":
        target_id = mut["target_element_id"]
        from_key = {"B_admissible": "admissible_ids", "B_unresolved": "unresolved_ids", "B_quarantined": "quarantined_ids"}[mut["from_subspace"]]
        to_key = {"B_admissible": "admissible_ids", "B_unresolved": "unresolved_ids", "B_quarantined": "quarantined_ids"}[mut["to_subspace"]]
        m["partition_summary"][from_key].remove(target_id)
        m["partition_summary"][to_key].append(target_id)
        from_cnt = from_key.replace("_ids", "")
        to_cnt = to_key.replace("_ids", "")
        m["partition_summary"]["counts"][from_cnt] -= 1
        m["partition_summary"]["counts"][to_cnt] += 1
        for entry in m["classification_ledger"]:
            if entry["element_id"] == target_id:
                entry.update(mut["mutated_fields"])
                break
    elif op == "REPLACE_FIELDS":
        parts = mut["target_path"].split(".")
        node = m
        for p in parts:
            node = node[p]
        node.update(mut["mutated_fields"])
    elif op == "APPEND_DUPLICATE_ID":
        parts = mut["target_path"].split(".")
        node = m
        for p in parts[:-1]:
            node = node[p]
        node[parts[-1]].append(mut["appended_element_id"])
    else:
        raise ValueError(f"Unknown mutation operation: {op}")
    return m


def main() -> int:
    receipts: list[tuple[str, str, str]] = []
    failed = 0

    def record(check_id: str, ok: bool, detail: str) -> None:
        nonlocal failed
        status = "PASS" if ok else "FAIL"
        if not ok:
            failed += 1
        receipts.append((check_id, status, detail))

    schema_path = HERE / "foundry-atlas-state.schema.json"
    manifest_path = HERE / "phase0a-projection-manifest.json"
    fixtures_path = HERE / "validation-fixtures.json"

    try:
        schema = json.loads(schema_path.read_text(encoding="utf-8"))
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        fixtures = json.loads(fixtures_path.read_text(encoding="utf-8"))
        record("CHECK_01_JSON_PARSE", True, "schema, manifest, fixtures parsed cleanly")
    except Exception as exc:
        record("CHECK_01_JSON_PARSE", False, f"parse error: {exc}")
        print(json.dumps(receipts, indent=2))
        return 1

    Draft202012Validator.check_schema(schema)
    validator = Draft202012Validator(schema, format_checker=FormatChecker())
    baseline = fixtures["valid_baseline_state_vector"]
    schema_errors = list(validator.iter_errors(baseline))
    record(
        "CHECK_02_DRAFT_2020_12_BASELINE",
        len(schema_errors) == 0,
        f"errors={len(schema_errors)}",
    )

    try:
        assert_import_boundary_clean(baseline, len(json.dumps(baseline).encode("utf-8")))
        parsed = FoundryAtlasState.model_validate(baseline)
        ok_pyd = (
            parsed.summary_counts.NOT_RUN == 72
            and parsed.summary_counts.OBSERVED == 0
            and parsed.summary_counts.numeric_values_present == 0
            and len(CANONICAL_FACET_IDS) == 72
        )
        record(
            "CHECK_03_PYDANTIC_V2_BASELINE",
            ok_pyd,
            f"NOT_RUN={parsed.summary_counts.NOT_RUN}, numeric={parsed.summary_counts.numeric_values_present}",
        )
    except Exception as exc:
        record("CHECK_03_PYDANTIC_V2_BASELINE", False, f"pydantic error: {exc}")

    oversize_rejected = False
    try:
        assert_import_boundary_clean({}, raw_bytes_len=262_145)
    except ValueError:
        oversize_rejected = True
    record(
        "CHECK_04_IMPORT_MAX_BYTES",
        oversize_rejected,
        "262145 bytes rejected (> 262144)" if oversize_rejected else "FAILED to reject oversize",
    )

    base_gates = evaluate_projection_manifest(manifest)
    for gid, res in base_gates.items():
        record(f"BASE_{gid}", res["status"] == "PASS", f"{res['disposition']}: {res['detail']}")

    part_counts = manifest["partition_summary"]["counts"]
    p_ok = (
        part_counts["admissible"] == 3
        and part_counts["unresolved"] == 3
        and part_counts["quarantined"] == 7
        and manifest["partition_summary"]["total_elements"] == 13
    )
    record(
        "CHECK_05_PARTITION_3_3_7_EQ_13",
        p_ok,
        f"{part_counts['admissible']}+{part_counts['unresolved']}+{part_counts['quarantined']}={manifest['partition_summary']['total_elements']}",
    )

    for ctrl in fixtures["schema_negative_controls"]:
        cid = ctrl["test_case_id"]
        mutated = apply_schema_mutation(baseline, cid)
        s_errs = list(validator.iter_errors(mutated))
        p_failed = False
        p_err_msg = ""
        try:
            assert_import_boundary_clean(mutated)
            FoundryAtlasState.model_validate(mutated)
        except (ValidationError, ValueError) as exc:
            p_failed = True
            p_err_msg = str(exc).splitlines()[0][:120]
        if cid == "NEG_SCHEMA_08_UNEXECUTED_OBSERVED_TELEMETRY_MISMATCH":
            ok = p_failed
            detail = f"pydantic_rejected={p_failed}, schema_errors={len(s_errs)} ({p_err_msg})"
        else:
            ok = bool(s_errs) and p_failed
            detail = f"schema_errors={len(s_errs)}, pydantic_rejected={p_failed} ({p_err_msg})"
        record(cid, ok, detail)

    for ctrl in fixtures["projection_negative_controls"]:
        cid = ctrl["test_case_id"]
        expected_gate = ctrl["expected_failed_gate"]
        expected_disp = ctrl["expected_disposition"]
        mutated_m = apply_projection_mutation(manifest, ctrl)
        gres = evaluate_projection_manifest(mutated_m)
        target = gres[expected_gate]
        ok = target["status"] == "FAIL" and target["disposition"] == expected_disp
        record(
            cid,
            ok,
            f"failed_gate={expected_gate}, actual={target['status']}/{target['disposition']} ({target['detail']})",
        )

    print("=== PHASE 0A VERIFICATION RECEIPTS ===")
    for cid, status, detail in receipts:
        print(f"[{status}] {cid} :: {detail}")

    print("\n=== FILE CHECKSUMS ===")
    for p in sorted(HERE.iterdir()):
        if p.is_file() and not p.name.startswith("."):
            size, digest = sha256_file(p)
            print(f"{p.name} | {size} B | {digest[:12]} | {digest}")

    total = len(receipts)
    passed = sum(1 for _, s, _ in receipts if s == "PASS")
    print(f"\nSUMMARY: {passed}/{total} PASS, {failed} FAIL")
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
