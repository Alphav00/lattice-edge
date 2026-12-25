#!/usr/bin/env python3
"""Event-Driven PR Gatekeeper for Alphav00/lattice-edge (CHI-90).

The gate computes the sha256_12 receipt of every changed file itself and prints it
(and writes it to the job summary). A receipt table in the PR body is checked against
those computed values, but a stale or mismatched row is only a warning: hand-typed
hashes go stale on every push, and the computed receipt is the authoritative one.
Pass --strict-receipts to turn a mismatched PR-body row back into a failure.

Enforces hard build-failure (exit 1) on:
  1. A PR-body receipt path outside the repository (always), or any mismatched
     receipt when --strict-receipts is set.
  2. Unresolved T-B-D tokens in markdown files, changed files, or PR body.
  3. Non-UTF-8 encoding in scanned or changed text files.
  4. ZP-01..06 static zero-placeholder violations (via verify_zp_gate).
  5. A blocking pull-request label: do-not-merge or test-build.
"""

from __future__ import annotations

import argparse
import contextlib
import json
import hashlib
import io
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(pathlib.Path(__file__).resolve().parent) not in sys.path:
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

import verify_zp_gate  # noqa: E402

TEXT_EXTENSIONS = {
    ".md",
    ".py",
    ".kt",
    ".kts",
    ".java",
    ".cpp",
    ".c",
    ".h",
    ".hpp",
    ".json",
    ".yml",
    ".yaml",
    ".xml",
    ".sh",
    ".ps1",
    ".txt",
    ".toml",
    ".properties",
}

SKIP_DIRS = {".git", ".gradle", "build", ".idea", "__pycache__", "node_modules"}

# Constructed dynamically so verify_zp_gate.py ZP-01/ZP-06 does not flag this script.
UNRESOLVED_TBD_RE = re.compile(r"(?:\b" + "TB" + r"D\b|\[" + "TB" + r"D\])")
SHA256_12_HEX_RE = re.compile(r"^[0-9a-f]{12}$")
# A receipt row: | `path` | <bytes> | `<12 hex>` |. Rows only count inside a table
# whose header row names a sha256_12 column (see parse_pr_receipts).
TABLE_RECEIPT_RE = re.compile(
    r"^\|\s*`?([^`|\s]+)`?\s*\|\s*(\d+)\s*\|\s*`?([0-9a-fA-F]{12})`?\s*\|"
)
TABLE_SEPARATOR_RE = re.compile(r"^\|(?:\s*:?-+:?\s*\|)+\s*$")
INLINE_RECEIPT_RE = re.compile(
    r"sha256_12\s*[:=]\s*`?([0-9a-fA-F]{12})`?",
)


def compute_sha256_12(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()[:12]


AGENT_HEAD_RE = re.compile(r"^(batch|claude)/")
BLOCKING_LABELS = {"do-not-merge", "test-build"}


def check_blocking_labels(labels: list[str] | None) -> list[str]:
    """A PR with a hold label must fail the required gate. Label names are case-insensitive."""
    errors: list[str] = []
    for raw in labels or []:
        name = raw.strip().lower()
        if name in BLOCKING_LABELS:
            errors.append(f"BLOCKING_LABEL {name}: remove the label before merge")
    return errors


def _pr_head_ref(pr: dict) -> str:
    head = pr.get("head")
    if isinstance(head, dict):
        ref = head.get("ref")
        if isinstance(ref, str):
            return ref
    for key in ("head_ref", "headRefName"):
        ref = pr.get(key)
        if isinstance(ref, str):
            return ref
    return ""


def check_single_agent_pr(head_ref: str | None, open_prs: list[dict]) -> list[str]:
    """One agent PR at a time. A batch/* or claude/* head fails while another open PR whose
    head matches the same pattern is not this one (a re-run of the same PR passes)."""
    if not head_ref or not AGENT_HEAD_RE.match(head_ref):
        return []
    errors: list[str] = []
    for pr in open_prs or []:
        ref = _pr_head_ref(pr)
        if not ref or ref == head_ref or not AGENT_HEAD_RE.match(ref):
            continue
        number = pr.get("number", "?")
        title = str(pr.get("title", "")).strip()
        errors.append(
            f"Another agent PR is open: #{number} {title}. Fold this change into that branch or close it first."
        )
    return errors


def load_open_prs(path: pathlib.Path) -> list[dict]:
    """Reads open PR JSON. gh api --paginate prints one JSON array per page, one after another."""
    text = path.read_text(encoding="utf-8").strip()
    if not text:
        return []
    decoder = json.JSONDecoder()
    out: list[dict] = []
    index = 0
    while index < len(text):
        while index < len(text) and text[index].isspace():
            index += 1
        if index >= len(text):
            break
        value, index = decoder.raw_decode(text, index)
        if isinstance(value, dict):
            out.append(value)
        elif isinstance(value, list):
            out.extend(item for item in value if isinstance(item, dict))
        else:
            raise ValueError("open PR JSON is not an object or array")
    return out


def check_utf8(path: pathlib.Path) -> tuple[bool, str]:
    try:
        raw = path.read_bytes()
        raw.decode("utf-8", errors="strict")
        return True, ""
    except UnicodeDecodeError as exc:
        return False, f"Non-UTF-8 encoding at byte {exc.start}: {exc.reason}"


def scan_unresolved_tbd(text: str) -> list[tuple[int, str]]:
    hits: list[tuple[int, str]] = []
    for idx, line in enumerate(text.splitlines(), start=1):
        if UNRESOLVED_TBD_RE.search(line):
            hits.append((idx, line.strip()))
    return hits


def parse_pr_receipts(pr_body: str) -> list[tuple[str, int | None, str]]:
    """Extract (rel_path, expected_bytes, expected_sha256_12) rows from a PR body.
    Only rows of a Markdown table whose header names a sha256_12 column are
    receipts, and the hash cell must be exactly 12 hex chars. Ordinary tables
    in a PR body (test counts, build stats) are ignored.
    """
    receipts: list[tuple[str, int | None, str]] = []
    in_receipt_table = False
    prev_line = ""
    for raw_line in pr_body.splitlines():
        line = raw_line.strip()
        if not line.startswith("|"):
            in_receipt_table = False
            prev_line = line
            continue
        if TABLE_SEPARATOR_RE.match(line):
            in_receipt_table = "sha256_12" in prev_line.lower()
            prev_line = line
            continue
        if in_receipt_table:
            match = TABLE_RECEIPT_RE.match(line)
            if match:
                receipts.append(
                    (match.group(1).strip(), int(match.group(2)), match.group(3).lower())
                )
        prev_line = line
    return receipts


def verify_receipt(
    repo_root: pathlib.Path,
    rel_path: str,
    expected_bytes: int | None,
    expected_hash: str,
) -> list[str]:
    errors: list[str] = []
    if not SHA256_12_HEX_RE.match(expected_hash):
        return [f"INVALID_SHA256_12_FORMAT {rel_path}: '{expected_hash}' (must be 12 lowercase hex chars)"]
    root_resolved = repo_root.resolve()
    target = (repo_root / rel_path).resolve()
    if not target.is_relative_to(root_resolved):
        return [f"RECEIPT_PATH_OUTSIDE_REPO {rel_path}"]
    if not target.is_file():
        return [f"MISSING_RECEIPT_TARGET {rel_path}: file does not exist"]
    raw = target.read_bytes()
    actual_hash = compute_sha256_12(raw)
    if expected_bytes is not None and len(raw) != expected_bytes:
        errors.append(
            f"BYTE_COUNT_MISMATCH {rel_path}: expected={expected_bytes} actual={len(raw)}"
        )
    if actual_hash != expected_hash:
        errors.append(
            f"SHA256_12_MISMATCH {rel_path}: expected={expected_hash} actual={actual_hash}"
        )
    return errors


def collect_repo_text_files(repo_root: pathlib.Path) -> list[pathlib.Path]:
    files: list[pathlib.Path] = []
    for path in sorted(repo_root.rglob("*")):
        if not path.is_file():
            continue
        if any(part in SKIP_DIRS for part in path.relative_to(repo_root).parts):
            continue
        if path.suffix in TEXT_EXTENSIONS:
            files.append(path)
    return files


def git_changed_files(repo_root: pathlib.Path, base_sha: str, head_sha: str) -> list[str]:
    proc = subprocess.run(
        ["git", "diff", "--name-only", "--diff-filter=ACMR", base_sha, head_sha],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=True,
    )
    return [line.strip() for line in proc.stdout.splitlines() if line.strip()]


def run_gatekeeper(
    repo_root: pathlib.Path,
    base_sha: str | None = None,
    head_sha: str | None = None,
    pr_body_file: pathlib.Path | None = None,
    run_zp_gate: bool = True,
    strict_receipts: bool = False,
    head_ref: str | None = None,
    open_prs: list[dict] | None = None,
    labels: list[str] | None = None,
) -> int:
    failures: list[str] = []
    warnings: list[str] = []

    # 0. Blocking pull-request labels: a held PR must never pass the required gate.
    failures.extend(check_blocking_labels(labels))

    # 1. ZP-01..06 gate
    if run_zp_gate and verify_zp_gate.main() != 0:
        failures.append("ZP_GATE_FAILED: verify_zp_gate.py reported violations")

    # 2. UTF-8 and unresolved T-B-D scan. On a PR only the changed files are
    # scanned, so a stray token already on main cannot fail unrelated PRs.
    if base_sha and head_sha:
        changed = git_changed_files(repo_root, base_sha, head_sha)
        all_paths = sorted(
            {repo_root / rel for rel in changed if (repo_root / rel).is_file()}
        )
    else:
        all_paths = collect_repo_text_files(repo_root)
        changed = []

    for path in all_paths:
        rel = path.relative_to(repo_root).as_posix()
        if path.suffix in TEXT_EXTENSIONS:
            ok, msg = check_utf8(path)
            if not ok:
                failures.append(f"ENCODING_ERROR {rel}: {msg}")
                continue
            if path.suffix == ".md" or rel in changed:
                txt = path.read_text(encoding="utf-8")
                for line_num, snippet in scan_unresolved_tbd(txt):
                    failures.append(f"UNRESOLVED_T_B_D {rel}:{line_num}: {snippet}")

    # 3. PR body validation (unresolved T-B-D + sha256_12 manifest verification)
    if pr_body_file is not None:
        ok, msg = check_utf8(pr_body_file)
        if not ok:
            failures.append(f"PR_BODY_ENCODING_ERROR: {msg}")
        else:
            pr_body = pr_body_file.read_text(encoding="utf-8")
            for line_num, snippet in scan_unresolved_tbd(pr_body):
                failures.append(f"PR_BODY_UNRESOLVED_T_B_D line {line_num}: {snippet}")
            receipts = parse_pr_receipts(pr_body)
            for rel_path, expected_bytes, expected_hash in receipts:
                for err in verify_receipt(repo_root, rel_path, expected_bytes, expected_hash):
                    # A path outside the repo is never a stale hash: always a failure.
                    if strict_receipts or err.startswith("RECEIPT_PATH_OUTSIDE_REPO"):
                        failures.append(err)
                    else:
                        warnings.append(err)

    # 4. One agent PR at a time: a batch/* or claude/* PR fails while another agent PR is open.
    if head_ref and open_prs is not None:
        failures.extend(check_single_agent_pr(head_ref, open_prs))

    # 5. The gate's own sha256_12 receipts for the changed files: these are authoritative.
    computed: list[tuple[str, int, str]] = []
    for rel in changed:
        target = repo_root / rel
        if target.is_file():
            raw = target.read_bytes()
            computed.append((rel, len(raw), compute_sha256_12(raw)))
            print(f"RECEIPT {rel} bytes={len(raw)} sha256_12={compute_sha256_12(raw)}")
    write_step_summary(computed, warnings)

    for warn in warnings:
        print(f"GATEKEEPER_WARN: {warn} (PR body receipt is stale; the computed RECEIPT line is authoritative)")
        print(f"::warning title=Stale PR-body receipt::{warn}")

    if failures:
        for err in failures:
            print(f"GATEKEEPER_REJECT: {err}")
        print(f"GATEKEEPER_STATUS=REJECTED failures={len(failures)}")
        return 1

    print(f"GATEKEEPER_SCANNED_FILES={len(all_paths)}")
    print("GATEKEEPER_STATUS=PASS")
    return 0


def write_step_summary(computed: list[tuple[str, int, str]], warnings: list[str]) -> None:
    """Appends the computed receipts to the GitHub job summary, when the runner gives one."""
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if not summary or not computed:
        return
    lines = ["### Computed receipts", "", "| File | Bytes | sha256_12 |", "| --- | ---: | --- |"]
    lines += [f"| `{rel}` | {size} | `{digest}` |" for rel, size, digest in computed]
    if warnings:
        lines += ["", f"{len(warnings)} PR-body receipt row(s) were stale; the table above replaces them."]
    with open(summary, "a", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")


def _git(root: pathlib.Path, *args: str) -> str:
    return subprocess.run(
        ["git", "-c", "user.name=t", "-c", "user.email=t@t", *args],
        cwd=root, capture_output=True, text=True, check=True,
    ).stdout.strip()


def main() -> int:
    parser = argparse.ArgumentParser(description="Event-Driven PR Gatekeeper (CHI-90)")
    parser.add_argument("--self-test", action="store_true", help="Run unit self-tests")
    parser.add_argument("--base-sha", default=None, help="PR base commit SHA")
    parser.add_argument("--head-sha", default=None, help="PR head commit SHA")
    parser.add_argument("--pr-body-file", type=pathlib.Path, default=None, help="Path to PR body markdown")
    parser.add_argument(
        "--strict-receipts",
        action="store_true",
        help="Fail on a stale PR-body sha256_12 row instead of warning",
    )
    parser.add_argument("--open-prs", type=pathlib.Path, default=None, help="JSON file of open PRs from gh api")
    parser.add_argument("--head-ref", default=None, help="Pull request head branch name")
    parser.add_argument(
        "--labels",
        default="",
        help="Comma-separated pull request label names; do-not-merge and test-build fail the gate",
    )
    args = parser.parse_args()

    if args.self_test:
        test_script = ROOT / "scripts" / "verify_pr_gatekeeper_tests.py"
        completed = subprocess.run([sys.executable, str(test_script)])
        return int(completed.returncode)

    open_prs = None
    if args.open_prs is not None:
        try:
            open_prs = load_open_prs(args.open_prs)
        except Exception as exc:
            print(f"GATEKEEPER_REJECT: OPEN_PRS_UNREADABLE: {exc}")
            print("GATEKEEPER_STATUS=REJECTED failures=1")
            return 1

    labels = [part for part in args.labels.split(",") if part.strip()]
    return run_gatekeeper(
        repo_root=ROOT,
        base_sha=args.base_sha,
        head_sha=args.head_sha,
        pr_body_file=args.pr_body_file,
        strict_receipts=args.strict_receipts,
        head_ref=args.head_ref,
        open_prs=open_prs,
        labels=labels,
    )


if __name__ == "__main__":
    sys.exit(main())
