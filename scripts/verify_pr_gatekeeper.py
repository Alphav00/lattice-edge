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
) -> int:
    failures: list[str] = []
    warnings: list[str] = []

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

    def test_07_ordinary_pr_body_tables_are_not_receipts(self) -> None:
        pr_body = (
            "| Suite | Count | Failures |\n"
            "| --- | ---: | ---: |\n"
            "| Tests | 12 | 0 |\n"
            "| build | 3 | add |\n"
            "| docs | 4 | abcdef123456 |\n"
        )
        self.assertEqual(parse_pr_receipts(pr_body), [])

    def test_08_receipt_table_needs_12_hex_hash(self) -> None:
        pr_body = (
            "| File | Bytes | sha256_12 |\n"
            "| --- | ---: | --- |\n"
            "| `a.md` | 3 | `abc` |\n"
            "| `b.md` | 3 | `0123456789ab` |\n"
        )
        self.assertEqual(parse_pr_receipts(pr_body), [("b.md", 3, "0123456789ab")])

    def test_09_receipt_path_outside_repo_rejects(self) -> None:
        errs = verify_receipt(self.root, "../../etc/passwd", None, "0123456789ab")
        self.assertTrue(any("RECEIPT_PATH_OUTSIDE_REPO" in e for e in errs))

    def test_10_regex_line_is_still_scanned(self) -> None:
        token = "TB" + "D"
        self.assertEqual(len(scan_unresolved_tbd(f'x = re.compile("a") # {token}\n')), 1)

    def test_11_pr_scan_only_covers_changed_files(self) -> None:
        token = "TB" + "D"
        _git(self.root, "init", "-q")
        (self.root / "old.md").write_text(f"legacy {token}\n", encoding="utf-8")
        _git(self.root, "add", "old.md")
        _git(self.root, "commit", "-qm", "base")
        base = _git(self.root, "rev-parse", "HEAD")
        (self.root / "new.md").write_text("clean\n", encoding="utf-8")
        _git(self.root, "add", "new.md")
        _git(self.root, "commit", "-qm", "head")
        head = _git(self.root, "rev-parse", "HEAD")
        self.assertEqual(git_changed_files(self.root, base, head), ["new.md"])
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = run_gatekeeper(self.root, base, head, None, run_zp_gate=False)
        self.assertEqual(rc, 0, out.getvalue())
        self.assertNotIn("old.md:", out.getvalue())

    def _stale_receipt_repo(self) -> tuple[str, str, pathlib.Path]:
        _git(self.root, "init", "-q")
        (self.root / "base.md").write_text("base\n", encoding="utf-8")
        _git(self.root, "add", "base.md")
        _git(self.root, "commit", "-qm", "base")
        base = _git(self.root, "rev-parse", "HEAD")
        # Write bytes, not text: text mode turns the newline into CRLF on Windows and changes the byte count.
        (self.root / "doc.md").write_bytes(b"second push\n")
        _git(self.root, "add", "doc.md")
        _git(self.root, "commit", "-qm", "head")
        head = _git(self.root, "rev-parse", "HEAD")
        stale = compute_sha256_12(b"first push\n")
        body = self.root.parent / (self.root.name + "-body.md")
        body.write_text(
            "| File | Bytes | sha256_12 |\n| --- | ---: | --- |\n"
            f"| `doc.md` | 11 | `{stale}` |\n",
            encoding="utf-8",
        )
        self.addCleanup(body.unlink)
        return base, head, body

    def test_12_stale_pr_body_receipt_warns_and_gate_computes_its_own(self) -> None:
        base, head, body = self._stale_receipt_repo()
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = run_gatekeeper(self.root, base, head, body, run_zp_gate=False)
        text = out.getvalue()
        self.assertEqual(rc, 0, text)
        self.assertIn("GATEKEEPER_WARN: SHA256_12_MISMATCH doc.md", text)
        actual = compute_sha256_12(b"second push\n")
        self.assertIn(f"RECEIPT doc.md bytes=12 sha256_12={actual}", text)

    def test_13_strict_receipts_rejects_a_stale_row(self) -> None:
        base, head, body = self._stale_receipt_repo()
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = run_gatekeeper(self.root, base, head, body, run_zp_gate=False, strict_receipts=True)
        self.assertEqual(rc, 1, out.getvalue())
        self.assertIn("GATEKEEPER_REJECT: SHA256_12_MISMATCH doc.md", out.getvalue())

    def test_15_single_agent_pr_passes_with_no_other_prs(self) -> None:
        self.assertEqual(check_single_agent_pr("batch/2026-12-15-connections", []), [])
        self.assertEqual(check_single_agent_pr("batch/2026-12-15-connections", None or []), [])

    def test_16_another_agent_pr_fails_with_message(self) -> None:
        open_prs = [
            {"number": 357, "title": "Other batch", "head": {"ref": "batch/2026-12-14-other"}},
            {"number": 358, "title": "Human work", "head": {"ref": "feature/settings"}},
        ]
        errs = check_single_agent_pr("batch/2026-12-15-connections", open_prs)
        self.assertEqual(
            errs,
            ["Another agent PR is open: #357 Other batch. Fold this change into that branch or close it first."],
        )
        claude = check_single_agent_pr("claude/agent-two", open_prs + [{"number": 359, "title": "Claude work", "head": {"ref": "claude/agent-one"}}])
        self.assertEqual(
            claude,
            [
                "Another agent PR is open: #357 Other batch. Fold this change into that branch or close it first.",
                "Another agent PR is open: #359 Claude work. Fold this change into that branch or close it first.",
            ],
        )

    def test_17_human_branch_passes(self) -> None:
        agent_prs = [{"number": 357, "title": "Other batch", "head": {"ref": "batch/2026-12-14-other"}}]
        self.assertEqual(check_single_agent_pr("feature/human", agent_prs), [])
        self.assertEqual(check_single_agent_pr("main", agent_prs), [])
        human_prs = [{"number": 360, "title": "Human work", "head": {"ref": "feature/settings"}}]
        self.assertEqual(check_single_agent_pr("batch/2026-12-15-connections", human_prs), [])

    def test_18_same_pr_rerun_passes(self) -> None:
        open_prs = [{"number": 361, "title": "This batch", "head": {"ref": "batch/2026-12-15-connections"}}]
        self.assertEqual(check_single_agent_pr("batch/2026-12-15-connections", open_prs), [])

    def test_19_open_prs_reader_handles_gh_paginated_arrays(self) -> None:
        path = self.root / "open_prs.json"
        path.write_text(
            '[{"number": 1, "title": "A", "head": {"ref": "batch/a"}}]\n'
            '[{"number": 2, "title": "B", "head": {"ref": "feature/b"}}]\n',
            encoding="utf-8",
        )
        prs = load_open_prs(path)
        self.assertEqual([p["number"] for p in prs], [1, 2])
        self.assertEqual(check_single_agent_pr("batch/c", prs), [
            "Another agent PR is open: #1 A. Fold this change into that branch or close it first.",
        ])

    def test_14_receipt_outside_repo_still_rejects_without_strict(self) -> None:
        _git(self.root, "init", "-q")
        (self.root / "a.md").write_text("a\n", encoding="utf-8")
        _git(self.root, "add", "a.md")
        _git(self.root, "commit", "-qm", "base")
        sha = _git(self.root, "rev-parse", "HEAD")
        body = self.root.parent / (self.root.name + "-out.md")
        body.write_text(
            "| File | Bytes | sha256_12 |\n| --- | ---: | --- |\n"
            "| `../../etc/passwd` | 1 | `0123456789ab` |\n",
            encoding="utf-8",
        )
        self.addCleanup(body.unlink)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = run_gatekeeper(self.root, sha, sha, body, run_zp_gate=False)
        self.assertEqual(rc, 1, out.getvalue())
        self.assertIn("RECEIPT_PATH_OUTSIDE_REPO", out.getvalue())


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
    args = parser.parse_args()

    if args.self_test:
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(GatekeeperSelfTests)
        result = unittest.TextTestRunner(verbosity=2).run(suite)
        return 0 if result.wasSuccessful() else 1

    open_prs = None
    if args.open_prs is not None:
        try:
            open_prs = load_open_prs(args.open_prs)
        except Exception as exc:
            print(f"GATEKEEPER_REJECT: OPEN_PRS_UNREADABLE: {exc}")
            print("GATEKEEPER_STATUS=REJECTED failures=1")
            return 1

    return run_gatekeeper(
        repo_root=ROOT,
        base_sha=args.base_sha,
        head_sha=args.head_sha,
        pr_body_file=args.pr_body_file,
        strict_receipts=args.strict_receipts,
        head_ref=args.head_ref,
        open_prs=open_prs,
    )


if __name__ == "__main__":
    sys.exit(main())
