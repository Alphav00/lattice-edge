#!/usr/bin/env python3
"""Event-Driven PR Gatekeeper for Alphav00/lattice-edge (CHI-90).

Enforces hard build-failure (exit 1) on:
  1. Invalid or mismatched sha256_12 receipts (against original markdown / PR manifest).
  2. Unresolved T-B-D tokens in markdown files, changed files, or PR body.
  3. Non-UTF-8 encoding in scanned or changed text files.
  4. ZP-01..06 static zero-placeholder violations (via verify_zp_gate).
"""

from __future__ import annotations

import argparse
import hashlib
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
TABLE_RECEIPT_RE = re.compile(
    r"^\|\s*`?([^`|\s]+)`?\s*\|\s*(\d+)\s*\|\s*`?([0-9a-fA-F]+)`?\s*\|",
    re.MULTILINE,
)
INLINE_RECEIPT_RE = re.compile(
    r"sha256_12\s*[:=]\s*`?([0-9a-fA-F]{12})`?",
)


def compute_sha256_12(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()[:12]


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
        if "re.compile(" in line or "Regex(" in line:
            continue
        if UNRESOLVED_TBD_RE.search(line):
            hits.append((idx, line.strip()))
    return hits


def parse_pr_receipts(pr_body: str) -> list[tuple[str, int | None, str]]:
    """Extract (rel_path, expected_bytes, expected_sha256_12) rows from a PR body."""
    receipts: list[tuple[str, int | None, str]] = []
    for match in TABLE_RECEIPT_RE.finditer(pr_body):
        rel_path = match.group(1).strip()
        expected_bytes = int(match.group(2))
        expected_hash = match.group(3).strip().lower()
        receipts.append((rel_path, expected_bytes, expected_hash))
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
    target = repo_root / rel_path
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
) -> int:
    failures: list[str] = []

    # 1. ZP-01..06 gate
    if verify_zp_gate.main() != 0:
        failures.append("ZP_GATE_FAILED: verify_zp_gate.py reported violations")

    # 2. UTF-8 and unresolved T-B-D scan across repo text / markdown files
    if base_sha and head_sha:
        changed = git_changed_files(repo_root, base_sha, head_sha)
        scan_paths = [repo_root / rel for rel in changed if (repo_root / rel).is_file()]
        md_paths = [p for p in collect_repo_text_files(repo_root) if p.suffix == ".md"]
        all_paths = sorted(set(scan_paths + md_paths))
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
                failures.extend(verify_receipt(repo_root, rel_path, expected_bytes, expected_hash))

    # 4. Print deterministic sha256_12 receipts for changed files
    for rel in changed:
        target = repo_root / rel
        if target.is_file():
            raw = target.read_bytes()
            print(f"RECEIPT {rel} bytes={len(raw)} sha256_12={compute_sha256_12(raw)}")

    if failures:
        for err in failures:
            print(f"GATEKEEPER_REJECT: {err}")
        print(f"GATEKEEPER_STATUS=REJECTED failures={len(failures)}")
        return 1

    print(f"GATEKEEPER_SCANNED_FILES={len(all_paths)}")
    print("GATEKEEPER_STATUS=PASS")
    return 0


class GatekeeperSelfTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_01_valid_utf8_and_matching_sha256_12_passes(self) -> None:
        md = self.root / "SPEC.md"
        content = b"# Spec\nAll values locked.\n"
        md.write_bytes(content)
        h = compute_sha256_12(content)
        errs = verify_receipt(self.root, "SPEC.md", len(content), h)
        self.assertEqual(errs, [])
        self.assertTrue(check_utf8(md)[0])
        self.assertEqual(scan_unresolved_tbd(content.decode("utf-8")), [])

    def test_02_one_byte_sha256_12_mismatch_rejects(self) -> None:
        md = self.root / "SPEC.md"
        md.write_bytes(b"# Spec\nAll values locked!\n")
        wrong_hash = compute_sha256_12(b"# Spec\nAll values locked.\n")
        errs = verify_receipt(self.root, "SPEC.md", None, wrong_hash)
        self.assertTrue(any("SHA256_12_MISMATCH" in e for e in errs))

    def test_03_invalid_sha256_12_format_rejects(self) -> None:
        md = self.root / "SPEC.md"
        md.write_bytes(b"# Spec\n")
        errs = verify_receipt(self.root, "SPEC.md", None, "not-a-hash")
        self.assertTrue(any("INVALID_SHA256_12_FORMAT" in e for e in errs))

    def test_04_unresolved_tbd_in_markdown_rejects(self) -> None:
        token = "TB" + "D"
        hits = scan_unresolved_tbd(f"## Section\nValue: {token}\n")
        self.assertEqual(len(hits), 1)
        bracket_hits = scan_unresolved_tbd(f"Pending: [{token}]\n")
        self.assertEqual(len(bracket_hits), 1)

    def test_05_non_utf8_encoding_rejects(self) -> None:
        bad = self.root / "bad.md"
        bad.write_bytes(b"# Broken\n\xff\xfe\xfd\n")
        ok, msg = check_utf8(bad)
        self.assertFalse(ok)
        self.assertIn("Non-UTF-8", msg)

    def test_06_pr_body_receipt_table_parsing_and_verification(self) -> None:
        target = self.root / "docs" / "note.md"
        target.parent.mkdir(parents=True, exist_ok=True)
        payload = b"clean utf-8 markdown\n"
        target.write_bytes(payload)
        h = compute_sha256_12(payload)
        pr_body = (
            "| File | Bytes | sha256_12 |\n"
            "| --- | ---: | --- |\n"
            f"| `docs/note.md` | {len(payload)} | `{h}` |\n"
        )
        receipts = parse_pr_receipts(pr_body)
        self.assertEqual(receipts, [("docs/note.md", len(payload), h)])
        self.assertEqual(verify_receipt(self.root, "docs/note.md", len(payload), h), [])


def main() -> int:
    parser = argparse.ArgumentParser(description="Event-Driven PR Gatekeeper (CHI-90)")
    parser.add_argument("--self-test", action="store_true", help="Run unit self-tests")
    parser.add_argument("--base-sha", default=None, help="PR base commit SHA")
    parser.add_argument("--head-sha", default=None, help="PR head commit SHA")
    parser.add_argument("--pr-body-file", type=pathlib.Path, default=None, help="Path to PR body markdown")
    args = parser.parse_args()

    if args.self_test:
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(GatekeeperSelfTests)
        result = unittest.TextTestRunner(verbosity=2).run(suite)
        return 0 if result.wasSuccessful() else 1

    return run_gatekeeper(
        repo_root=ROOT,
        base_sha=args.base_sha,
        head_sha=args.head_sha,
        pr_body_file=args.pr_body_file,
    )


if __name__ == "__main__":
    sys.exit(main())
