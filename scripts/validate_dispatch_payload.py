#!/usr/bin/env python3
"""Pre-send JSON Schema Draft 2020-12 gate for final locked agent-dispatch-contracts.v2.2."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

SCHEMA_VERSION = "agent-dispatch-contracts.v2.2"
DEFAULT_SCHEMA_PATH = Path(__file__).resolve().parent.parent / "schemas" / "agent-dispatch-handoff.v2.2.json"
CANONICAL_SEATS = {
    "S1_BUILDER",
    "S2_DEBUGGER",
    "S3_RESEARCHER",
    "S4_AUDITOR",
    "S5_WEAVER",
    "S6_ORCHESTRATOR",
    "HUMAN_AUTHORITY",
}
PASS_AUDITOR_SEATS = {"S4_AUDITOR", "HUMAN_AUTHORITY"}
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


def _check_seat_or_fail_closed(value: Any, loc: str) -> None:
    if not isinstance(value, str) or value not in CANONICAL_SEATS:
        raise ValueError(f"UNKNOWN_SEAT at {loc}: {value!r} is not a canonical v2.2 seat")


def validate_payload(
    raw: str,
    schema_path: Path = DEFAULT_SCHEMA_PATH,
    *,
    signed: bool = False,
) -> tuple[dict[str, Any], dict[str, int]]:
    """Validate raw JSON text against final locked v2.2 contract. Raises ValueError on any failure."""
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

    # Check bold_move BEFORE accepting if raw JSON had invisible Unicode inside the bold_move field
    if "bold_move" in payload:
        try:
            raw_obj = json.loads(raw)
        except json.JSONDecodeError:
            raw_obj = None
        if isinstance(raw_obj, dict) and isinstance(raw_obj.get("bold_move"), str):
            for ch, label in INVISIBLE_CHARS.items():
                if ch in raw_obj["bold_move"]:
                    raise ValueError(f"INVALID_BOLD_MOVE: contains invisible Unicode {label}")
        bm = payload["bold_move"]
        if not isinstance(bm, str) or not bm.strip() or not (1 <= len(bm) <= 1024):
            raise ValueError("INVALID_BOLD_MOVE: must be non-blank string with length 1..1024")

    # Explicit UNKNOWN_SEAT check before generic schema validation
    if "agent_role" in payload:
        _check_seat_or_fail_closed(payload["agent_role"], "agent_role")
    if "auditor_id" in payload:
        _check_seat_or_fail_closed(payload["auditor_id"], "auditor_id")
    if isinstance(payload.get("winning_messages"), dict):
        for k in payload["winning_messages"].keys():
            _check_seat_or_fail_closed(k, f"winning_messages.{k}")

    from jsonschema import Draft202012Validator, ValidationError

    schema = json.loads(schema_path.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    try:
        Draft202012Validator(schema).validate(payload)
    except ValidationError as exc:
        loc = ".".join(str(p) for p in exc.absolute_path) or "<root>"
        raise ValueError(f"SCHEMA_VIOLATION at {loc}: {exc.message}") from exc

    if payload.get("verdict") == "PASS":
        auditor_id = payload.get("auditor_id")
        if auditor_id not in PASS_AUDITOR_SEATS:
            raise ValueError(
                f"INVALID_PASS_AUDITOR: auditor_id {auditor_id!r} must be S4_AUDITOR or HUMAN_AUTHORITY"
            )
        if auditor_id == payload.get("agent_role"):
            raise ValueError(
                f"SELF_CERT: auditor_id {auditor_id!r} must differ from agent_role"
            )

    return payload, stripped


def _base_valid_payload() -> dict[str, Any]:
    return {
        "schema_version": SCHEMA_VERSION,
        "loop_stage": "loop1_build",
        "dag_node": "L1-BOARD-EGRESS",
        "commit_sha": "24b683dded8484bbee4d9f391ba3fe6202ac94bb",
        "parent_trace_sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        "verdict": "HOLD",
        "max_retries": 2,
        "issued_tools": ["desktop-commander:start_process", "github:pull_request_read"],
        "agent_role": "S1_BUILDER",
        "traveling_summary": "Staged handoff at full 40-hex commit SHA; awaiting independent Loop-2 audit.",
        "winning_strategy": "Verify exact tool bindings before dispatch and ship only receipts backed by live disk or API output.",
        "lead_gaining_move": "Fail closed on missing tools immediately instead of burning turns in an unequipped session.",
        "key_entities": ["Alphav00/lattice-edge", "desktop-commander", "github"],
        "winning_messages": {
            "S1_BUILDER": "Preflight passed: tools bound and payload holds at HOLD pending Loop-2.",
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
    # Optional bold_move omitted -> valid
    _, stripped = validate_payload(json.dumps(valid))
    assert stripped == {}

    # Optional bold_move length=1 -> valid (minLength=99 dropped!)
    validate_payload(json.dumps(dict(valid, bold_move="x")))
    # bold_move length=1024 -> valid
    validate_payload(json.dumps(dict(valid, bold_move="y" * 1024)))
    # bold_move length=1025 -> fail
    _expect_fail("bold_move_too_long", json.dumps(dict(valid, bold_move="z" * 1025)), "INVALID_BOLD_MOVE")
    # bold_move blank -> fail
    _expect_fail("bold_move_blank", json.dumps(dict(valid, bold_move="   ")), "INVALID_BOLD_MOVE")
    # bold_move invisible unicode -> fail
    _expect_fail("bold_move_zwsp", json.dumps(dict(valid, bold_move="hi\u200b")), "INVALID_BOLD_MOVE")

    # Valid PASS with S4_AUDITOR and distinct agent_role
    ok_pass = dict(valid, verdict="PASS", receipt_id="rcpt-001", timestamp="2026-12-26T22:00:00Z", auditor_id="S4_AUDITOR")
    validate_payload(json.dumps(ok_pass))
    # Valid PASS with HUMAN_AUTHORITY
    ok_human_pass = dict(ok_pass, auditor_id="HUMAN_AUTHORITY")
    validate_payload(json.dumps(ok_human_pass))
    # PASS with non-auditor seat (S6_ORCHESTRATOR) -> fail closed
    _expect_fail("pass_non_auditor", json.dumps(dict(ok_pass, auditor_id="S6_ORCHESTRATOR")), "SCHEMA_VIOLATION")
    # Self-certification on PASS (HUMAN_AUTHORITY == HUMAN_AUTHORITY) -> SELF_CERT
    _expect_fail("self_cert", json.dumps(dict(ok_human_pass, agent_role="HUMAN_AUTHORITY")), "SELF_CERT")

    # Untrusted wrapper strips ZWSP outside bold_move
    _, stripped2 = validate_payload("\u200b" + json.dumps(valid) + "\ufeff", signed=False)
    assert stripped2 == {"U+200B": 1, "U+FEFF": 1}, stripped2
    # Signed payload rejects invisible Unicode
    _expect_fail("signed_zwsp", "\u200b" + json.dumps(valid), "FAIL_CLOSED", signed=True)

    # Wrong schema_version -> UNKNOWN_SCHEMA
    _expect_fail("unknown_schema", json.dumps(dict(valid, schema_version="agent-dispatch-contracts.v2.1")), "UNKNOWN_SCHEMA")
    # Bare OPERATOR and agent_a -> UNKNOWN_SEAT
    _expect_fail("bare_operator", json.dumps(dict(valid, agent_role="OPERATOR")), "UNKNOWN_SEAT")
    _expect_fail("bare_agent_a", json.dumps(dict(valid, winning_messages={"agent_a": "hi"})), "UNKNOWN_SEAT")
    # Short commit SHA -> SCHEMA_VIOLATION
    _expect_fail("short_sha", json.dumps(dict(valid, commit_sha="24b683dd")), "SCHEMA_VIOLATION")

    print("SELF_TEST_OK cases=16")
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
