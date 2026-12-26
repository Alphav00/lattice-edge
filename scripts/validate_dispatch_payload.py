#!/usr/bin/env python3
"""Pre-send JSON Schema Draft 2020-12 gate for agent-dispatch-contracts.v2.2."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

SCHEMA_VERSION = "agent-dispatch-contracts.v2.2"
DEFAULT_SCHEMA_PATH = Path(__file__).resolve().parent.parent / "schemas" / "agent-dispatch-handoff.v2.2.json"
INVISIBLE_CHARS = {
    "\u200b": "U+200B",
    "\u200c": "U+200C",
    "\u200d": "U+200D",
    "\ufeff": "U+FEFF",
}


def apply_unicode_hygiene(raw: str, *, signed: bool = False) -> tuple[str, dict[str, int]]:
    """Strip invisible Unicode on untrusted wrappers; reject on signed payloads."""
    counts: dict[str, int] = {}
    for ch, label in INVISIBLE_CHARS.items():
        n = raw.count(ch)
        if n:
            counts[label] = n
    if counts and signed:
        raise ValueError(f"FAIL_CLOSED: signed payload contains invisible Unicode {counts}")
    cleaned = raw
    if counts:
        for ch in INVISIBLE_CHARS:
            cleaned = cleaned.replace(ch, "")
    return cleaned, counts


def validate_payload(
    raw: str,
    schema_path: Path = DEFAULT_SCHEMA_PATH,
    *,
    signed: bool = False,
) -> tuple[dict[str, Any], dict[str, int]]:
    """Validate raw JSON text against v2.2 contract. Raises ValueError on any failure."""
    cleaned, stripped = apply_unicode_hygiene(raw, signed=signed)
    try:
        payload = json.loads(cleaned)
    except json.JSONDecodeError as exc:
        raise ValueError(f"MALFORMED_JSON: {exc}") from exc

    if not isinstance(payload, dict):
        raise ValueError("INVALID_TYPE: root payload must be a JSON object")

    version = payload.get("schema_version")
    if version != SCHEMA_VERSION:
        raise ValueError(f"UNKNOWN_SCHEMA: expected {SCHEMA_VERSION!r}, got {version!r}")

    from jsonschema import Draft202012Validator, ValidationError

    schema = json.loads(schema_path.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    try:
        Draft202012Validator(schema).validate(payload)
    except ValidationError as exc:
        loc = ".".join(str(p) for p in exc.absolute_path) or "<root>"
        raise ValueError(f"SCHEMA_VIOLATION at {loc}: {exc.message}") from exc

    if payload.get("verdict") == "PASS":
        if payload.get("auditor_id") == payload.get("agent_role"):
            raise ValueError(
                f"SELF_CERT: auditor_id {payload.get('auditor_id')!r} must differ from agent_role"
            )

    return payload, stripped


def _base_valid_payload() -> dict[str, Any]:
    return {
        "schema_version": SCHEMA_VERSION,
        "loop_stage": "loop1_build",
        "dag_node": "L1-SCHEMA-GATE",
        "commit_sha": "0d9b1d56e6c473469291b9ffb163892d91300236",
        "parent_trace_sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        "verdict": "HOLD",
        "max_retries": 2,
        "issued_tools": ["desktop-commander:start_process", "github:pull_request_read"],
        "agent_role": "S2_BUILDER",
        "traveling_summary": "Staged handoff at full 40-hex commit SHA; awaiting independent Loop-2 audit.",
        "winning_strategy": "Verify exact tool bindings before dispatch and ship only receipts backed by live disk or API output.",
        "lead_gaining_move": "Fail closed on missing tools immediately instead of burning turns in an unequipped session.",
        "bold_move": "Lock every fence with machine-verifiable SHA-256 receipts, reject silent downgrades with explicit MISSING_TOOL reports, and enforce single-agent ownership.",
        "key_entities": ["Alphav00/lattice-edge", "desktop-commander", "github"],
        "winning_messages": {
            "S2_BUILDER": "Preflight passed: tools bound and payload holds at HOLD pending Loop-2.",
            "S4_AUDITOR": "Queued for independent verification against full commit SHA and trace digest.",
        },
    }


def _expect_fail(label: str, raw: str, needle: str, *, signed: bool = False) -> None:
    try:
        validate_payload(raw, signed=signed)
    except ValueError as exc:
        if needle not in str(exc):
            raise AssertionError(f"{label}: expected {needle!r} in {exc!r}") from exc
        return
    raise AssertionError(f"{label}: expected failure containing {needle!r}, but passed")


def run_self_test() -> int:
    valid = _base_valid_payload()
    _, stripped = validate_payload(json.dumps(valid))
    assert stripped == {}

    # Valid PASS with distinct auditor seat
    ok_pass = dict(valid, verdict="PASS", receipt_id="rcpt-001", timestamp="2026-12-26T19:00:00Z", auditor_id="S4_AUDITOR")
    validate_payload(json.dumps(ok_pass))

    # Untrusted wrapper strips ZWSP and logs it
    _, stripped2 = validate_payload("\u200b" + json.dumps(valid) + "\ufeff", signed=False)
    assert stripped2 == {"U+200B": 1, "U+FEFF": 1}, stripped2

    # Signed payload rejects invisible Unicode
    _expect_fail("signed_zwsp", "\u200b" + json.dumps(valid), "FAIL_CLOSED", signed=True)
    # Wrong schema_version (including retired v2.1) -> UNKNOWN_SCHEMA
    _expect_fail("unknown_schema", json.dumps(dict(valid, schema_version="v1")), "UNKNOWN_SCHEMA")
    _expect_fail("retired_v21_schema", json.dumps(dict(valid, schema_version="agent-dispatch-contracts.v2.1")), "UNKNOWN_SCHEMA")
    # Short 8-hex commit SHA rejected
    _expect_fail("short_sha", json.dumps(dict(valid, commit_sha="0d9b1d56")), "SCHEMA_VIOLATION")
    # Anonymous key agent_a rejected
    _expect_fail("anon_seat", json.dumps(dict(valid, winning_messages={"agent_a": "hi"})), "SCHEMA_VIOLATION")
    # Self-certification on PASS rejected
    bad_pass = dict(ok_pass, auditor_id="S2_BUILDER")
    _expect_fail("self_cert", json.dumps(bad_pass), "SELF_CERT")
    # Whitespace-only traveling_summary rejected
    _expect_fail("whitespace_bypass", json.dumps(dict(valid, traveling_summary="   \t  ")), "SCHEMA_VIOLATION")
    print("SELF_TEST_OK cases=10")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Pre-send JSON Schema v2.2 gate")
    src = parser.add_mutually_exclusive_group()
    src.add_argument("--file", type=Path, help="Path to JSON payload file")
    src.add_argument("--stdin", action="store_true", help="Read JSON payload from stdin")
    src.add_argument("--self-test", action="store_true", help="Run built-in negative/positive self-tests")
    parser.add_argument("--schema", type=Path, default=DEFAULT_SCHEMA_PATH, help="Schema JSON path")
    parser.add_argument("--signed", action="store_true", help="Fail closed if invisible Unicode is present")
    args = parser.parse_args(argv)

    if args.self_test:
        return run_self_test()

    if args.file:
        raw = args.file.read_text(encoding="utf-8")
    elif args.stdin:
        raw = sys.stdin.read()
    else:
        parser.error("one of --file, --stdin, or --self-test is required")

    try:
        payload, stripped = validate_payload(raw, schema_path=args.schema, signed=args.signed)
    except ValueError as exc:
        print(str(exc), file=sys.stderr)
        return 1

    if stripped:
        print(f"HYGIENE_STRIPPED {json.dumps(stripped, sort_keys=True)}", file=sys.stderr)
    print(f"OK schema={SCHEMA_VERSION} dag_node={payload['dag_node']} verdict={payload['verdict']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
