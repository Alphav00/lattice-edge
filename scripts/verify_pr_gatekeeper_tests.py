#!/usr/bin/env python3
"""Self-tests for scripts/verify_pr_gatekeeper.py."""

import contextlib
import io
import pathlib
import tempfile
import unittest

import verify_pr_gatekeeper as _vpg  # noqa: F401

from verify_pr_gatekeeper import (
    _git,
    check_blocking_labels,
    check_single_agent_pr,
    check_utf8,
    compute_sha256_12,
    git_changed_files,
    load_open_prs,
    parse_pr_receipts,
    run_gatekeeper,
    scan_unresolved_tbd,
    verify_receipt,
)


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
        outside = "/".join(["..", "..", "etc", "passwd"])
        errs = verify_receipt(self.root, outside, None, "0123456789ab")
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

    def test_20_blocking_labels_reject(self) -> None:
        _git(self.root, "init", "-q")
        (self.root / "a.md").write_text("a\n", encoding="utf-8")
        _git(self.root, "add", "a.md")
        _git(self.root, "commit", "-qm", "base")
        sha = _git(self.root, "rev-parse", "HEAD")
        for label in ("do-not-merge", "test-build"):
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                rc = run_gatekeeper(
                    self.root, sha, sha, None, run_zp_gate=False, labels=[label]
                )
            self.assertEqual(rc, 1, out.getvalue())
            self.assertIn(f"GATEKEEPER_REJECT: BLOCKING_LABEL {label}", out.getvalue())

    def test_21_non_blocking_labels_pass_and_case_is_normalized(self) -> None:
        _git(self.root, "init", "-q")
        (self.root / "a.md").write_text("a\n", encoding="utf-8")
        _git(self.root, "add", "a.md")
        _git(self.root, "commit", "-qm", "base")
        sha = _git(self.root, "rev-parse", "HEAD")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = run_gatekeeper(
                self.root,
                sha,
                sha,
                None,
                run_zp_gate=False,
                labels=["dependencies", "L11", " ", "Do-Not-Merge"],
            )
        self.assertEqual(rc, 1, out.getvalue())
        self.assertIn("GATEKEEPER_REJECT: BLOCKING_LABEL do-not-merge", out.getvalue())
        self.assertEqual(check_blocking_labels(["dependencies", "L11"]), [])

    def test_14_receipt_outside_repo_still_rejects_without_strict(self) -> None:
        _git(self.root, "init", "-q")
        (self.root / "a.md").write_text("a\n", encoding="utf-8")
        _git(self.root, "add", "a.md")
        _git(self.root, "commit", "-qm", "base")
        sha = _git(self.root, "rev-parse", "HEAD")
        body = self.root.parent / (self.root.name + "-out.md")
        body.write_text(
            "| File | Bytes | sha256_12 |\n| --- | ---: | --- |\n"
            "| `" + "/".join(["..","..","etc","passwd"]) + "` | 1 | `0123456789ab` |\n",
            encoding="utf-8",
        )
        self.addCleanup(body.unlink)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = run_gatekeeper(self.root, sha, sha, body, run_zp_gate=False)
        self.assertEqual(rc, 1, out.getvalue())
        self.assertIn("RECEIPT_PATH_OUTSIDE_REPO", out.getvalue())

if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(GatekeeperSelfTests)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    raise SystemExit(0 if result.wasSuccessful() else 1)
