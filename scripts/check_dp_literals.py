#!/usr/bin/env python3
"""Ratchet check for raw `N.dp` literals in app UI code (WO-U2).

Every layout size should come from the design tokens (ui/theme: InstrumentSpacing, InstrumentSize,
shapes). This script counts the raw literals still left per file and compares them with
docs/ui/dp-baseline.json. A file may never gain literals, and a file missing from the baseline may
have none. The baseline may only shrink: `--update` rewrites it with today's counts and refuses any
increase.

Not counted: files under ui/theme/ (where the tokens live), `0.dp`, drawing geometry converted to
pixels in the same expression (`4.dp.toPx()`), comments (`//` and `/* */`, KDoc included) and text
inside string literals.

It also checks that the Kotlin tokens and docs/design-tokens.json agree: every `InstrumentSpacing.*` /
`InstrumentSize.*` named in the token file's ANDROID codeSyntax exists in ui/theme/Shape.kt with the
same dp value, and every val in those two objects is named in the token file.

Usage: python3 scripts/check_dp_literals.py [--update]
Exit 0 when the ratchet holds, 1 otherwise (each offending file is printed).
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/kotlin"
THEME = "dev/lattice/edge/ui/theme/"
BASELINE = ROOT / "docs/ui/dp-baseline.json"
SHAPE = ROOT / "app/src/main/kotlin/dev/lattice/edge/ui/theme/Shape.kt"
TOKENS = ROOT / "docs/design-tokens.json"
LITERAL = re.compile(r"(?<![\w.])(\d+(?:\.\d+)?)\.dp\b(?!\s*\.toPx)")


def strip_comments_and_strings(text: str) -> str:
    """Blank out comments and string literals (raw `\"\"\"` strings and templates too), keeping newlines."""
    out: list[str] = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if text.startswith("//", i):
            j = text.find("\n", i)
            i = n if j < 0 else j
        elif text.startswith("/*", i):
            depth, j = 1, i + 2  # Kotlin block comments nest
            while j < n and depth:
                if text.startswith("/*", j):
                    depth, j = depth + 1, j + 2
                elif text.startswith("*/", j):
                    depth, j = depth - 1, j + 2
                else:
                    j += 1
            out.append("\n" * text.count("\n", i, j))
            i = j
        elif text.startswith('"""', i):
            j = text.find('"""', i + 3)
            j = n if j < 0 else j + 3
            out.append("\n" * text.count("\n", i, j))
            i = j
        elif c == '"' or c == "'":
            j = i + 1
            while j < n and text[j] != c and text[j] != "\n":
                j += 2 if text[j] == "\\" else 1
            i = j + 1
            out.append(" ")
        else:
            out.append(c)
            i += 1
    return "".join(out)


def count(text: str) -> int:
    code = strip_comments_and_strings(text)
    return sum(1 for m in LITERAL.finditer(code) if float(m.group(1)) != 0)


def token_mismatches() -> list[str]:
    """Kotlin token objects vs the ANDROID names and values in docs/design-tokens.json."""
    kotlin: dict[str, float] = {}
    shape = SHAPE.read_text(encoding="utf-8")
    for obj in ("InstrumentSpacing", "InstrumentSize"):
        body = re.search(r"object " + obj + r" \{(.*?)^\}", shape, re.S | re.M)
        if body:
            for name, val in re.findall(r"val (\w+) = (\d+(?:\.\d+)?)\.dp", body.group(1)):
                kotlin[f"{obj}.{name}"] = float(val)
    named: dict[str, float] = {}

    def walk(node):
        if isinstance(node, dict):
            syntax = node.get("$extensions", {}).get("com.figma", {}).get("codeSyntax", {})
            android = syntax.get("ANDROID", "")
            value = node.get("$value")
            if android.startswith(("InstrumentSpacing.", "InstrumentSize.")) and isinstance(value, str) and value.endswith("px"):
                named[android] = float(value[:-2])
            for v in node.values():
                walk(v)

    walk(json.loads(TOKENS.read_text(encoding="utf-8")))
    bad = [f"{k}: {v}dp in the token file, {kotlin.get(k)} in Shape.kt" for k, v in sorted(named.items()) if kotlin.get(k) != v]
    bad += [f"{k}: in Shape.kt but not named in docs/design-tokens.json" for k in sorted(kotlin) if k not in named]
    return bad


def scan() -> dict[str, int]:
    out: dict[str, int] = {}
    for path in sorted(SRC.rglob("*.kt")):
        rel = path.relative_to(SRC).as_posix()
        if rel.startswith(THEME):
            continue
        n = count(path.read_text(encoding="utf-8"))
        if n:
            out[rel] = n
    return out


def main(argv: list[str]) -> int:
    now = scan()
    base = json.loads(BASELINE.read_text(encoding="utf-8"))["files"] if BASELINE.exists() else None
    total = sum(now.values())
    if "--update" in argv:
        if base is not None:
            grew = {f: (base.get(f, 0), n) for f, n in now.items() if n > base.get(f, 0)}
            if grew:
                for f, (was, n) in sorted(grew.items()):
                    print(f"[DP_RATCHET] {f}: {was} -> {n} (baseline may only shrink)")
                return 1
        BASELINE.parent.mkdir(parents=True, exist_ok=True)
        BASELINE.write_text(json.dumps({"total": total, "files": now}, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        print(f"baseline written: {total} raw dp literals in {len(now)} files")
        return 0
    mismatches = token_mismatches()
    for m in mismatches:
        print(f"[TOKEN_DRIFT] {m}")
    if base is None:
        print(f"[DP_RATCHET] missing {BASELINE.relative_to(ROOT)}; run with --update")
        return 1
    bad = [(f, base.get(f, 0), n) for f, n in sorted(now.items()) if n > base.get(f, 0)]
    for f, was, n in bad:
        print(f"[DP_RATCHET] {f}: {n} raw dp literals, baseline {was}. Use InstrumentSpacing / InstrumentSize tokens.")
    shrunk = sum(base.values()) - total
    print(f"raw dp literals: {total} (baseline {sum(base.values())}){'; run --update to lock in the drop' if shrunk > 0 else ''}")
    return 1 if bad or mismatches else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
