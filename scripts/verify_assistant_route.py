#!/usr/bin/env python3
"""Validate the assistant route contract and its example.

The schema is the machine-readable contract. The example is the route the
app declares on main. The ontology check calls ``problems()`` so a stale
schema, a stale example or a missing README link fails that check too.

Usage:
  python3 scripts/verify_assistant_route.py --check
  python3 scripts/verify_assistant_route.py --self-test
"""

from __future__ import annotations

import argparse
import copy
import json
import sys
from pathlib import Path

from jsonschema import Draft202012Validator, SchemaError, ValidationError

ROOT = Path(__file__).resolve().parent.parent
SCHEMA_PATH = ROOT / "docs" / "assistant-route.v1.schema.json"
EXAMPLE_PATH = ROOT / "docs" / "assistant-route.example.json"
ONTOLOGY_README = ROOT / "docs" / "ontology" / "README.md"

DRAFT_2020_12 = "https://json-schema.org/draft/2020-12/schema"
INVALID_CONFIG = "AR-001_INVALID_CONFIG"
README_MENTIONS = (
    "docs/assistant-route.v1.schema.json",
    "docs/assistant-route.example.json",
    "scripts/verify_assistant_route.py",
)


def _load(path: Path) -> object:
    return json.loads(path.read_text(encoding="utf-8"))


def _json_path(error: ValidationError) -> str:
    out = "$"
    for part in error.absolute_path:
        out += f"[{part}]" if isinstance(part, int) else f".{part}"
    return out


def validate(document: object, schema: object) -> tuple[bool, str, str]:
    """Validate a document. Return (ok, code, message)."""
    try:
        Draft202012Validator.check_schema(schema)
    except SchemaError as exc:
        return False, INVALID_CONFIG, f"schema: {exc.message}"

    errors = sorted(Draft202012Validator(schema).iter_errors(document), key=lambda e: list(e.absolute_path))
    if not errors:
        return True, "PASS", "OK"
    first = errors[0]
    return False, INVALID_CONFIG, f"{_json_path(first)}: {first.message}"


def problems() -> list[str]:
    """Return every contract problem. Used by the ontology gate."""
    found: list[str] = []
    for path in (SCHEMA_PATH, EXAMPLE_PATH):
        if not path.exists():
            found.append(f"the assistant route contract is missing {path.relative_to(ROOT)}")
    if found:
        return found

    try:
        schema = _load(SCHEMA_PATH)
        example = _load(EXAMPLE_PATH)
    except json.JSONDecodeError as exc:
        return [f"the assistant route contract is not valid JSON: {exc}"]

    if not isinstance(schema, dict):
        found.append("the assistant route schema must be a JSON object")
        return found
    if schema.get("$schema") != DRAFT_2020_12:
        found.append("the assistant route schema must use JSON Schema Draft 2020-12")

    ok, code, message = validate(example, schema)
    if not ok:
        found.append(f"the assistant route example fails its schema: {code}: {message}")

    if not ONTOLOGY_README.exists():
        found.append("the ontology README is missing")
    else:
        text = ONTOLOGY_README.read_text(encoding="utf-8")
        for mention in README_MENTIONS:
            if mention not in text:
                found.append(f"the ontology README does not name {mention}")

    return found


def _expect_invalid(example: dict, mutation, label: str) -> list[str]:
    candidate = copy.deepcopy(example)
    mutation(candidate)
    schema = _load(SCHEMA_PATH)
    ok, code, message = validate(candidate, schema)
    if ok:
        return [f"self-test {label}: the invalid document passed"]
    if code != INVALID_CONFIG:
        return [f"self-test {label}: expected {INVALID_CONFIG}, got {code}"]
    return []


def self_test() -> list[str]:
    found = problems()
    if found:
        return found

    schema = _load(SCHEMA_PATH)
    example = _load(EXAMPLE_PATH)
    ok, code, message = validate(example, schema)
    if not ok:
        return [f"the valid example failed: {code}: {message}"]

    cases = (
        ("missing role", lambda doc: doc.pop("role", None)),
        ("wrong package", lambda doc: doc.__setitem__("package", "com.example.other")),
        ("too many screen nodes", lambda doc: doc["screen"].__setitem__("max_nodes", 401)),
        ("screen tree too deep", lambda doc: doc["screen"].__setitem__("max_depth", 65)),
        ("voice must be a string or null", lambda doc: doc["speech"].__setitem__("preferred_voice", 7)),
        ("cloud default must be false", lambda doc: doc["cloud"].__setitem__("allowed_by_default", True)),
        ("unknown service", lambda doc: doc["components"].__setitem__("voice_service", "dev.lattice.edge.Other")),
        ("unknown error action", lambda doc: doc["error_policy"].__setitem__("AR-006_CLOUD_DENIED", "allow")),
        ("extra key", lambda doc: doc.__setitem__("debug_bypass", True)),
        ("too short assist wait", lambda doc: doc["timing"].__setitem__("assist_wait_ms", 100)),
    )
    for label, mutation in cases:
        found.extend(_expect_invalid(example, mutation, label))
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate the assistant route contract.")
    parser.add_argument("--check", action="store_true", help="validate the committed example")
    parser.add_argument("--self-test", action="store_true", help="validate the example and the negative cases")
    args = parser.parse_args()

    found = self_test() if args.self_test else problems()
    for problem in found:
        print(f"ASSISTANT_ROUTE_PROBLEM {problem}")
    if found:
        print(f"ASSISTANT_ROUTE_CONTRACT_FAILED problems={len(found)}")
        return 1
    print("ASSISTANT_ROUTE_CONTRACT_PASSED problems=0")
    return 0


if __name__ == "__main__":
    sys.exit(main())
