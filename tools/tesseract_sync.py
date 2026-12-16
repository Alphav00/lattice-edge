#!/usr/bin/env python3
"""Sync the lab physics constants from the Kotlin fixture into the HTML testbed.

The TesseractConstants object in fixtures/tesseract/TesseractConstants.kt is the source.
This script copies its numeric constants into the generated block of the HTML testbed,
so the JS port can never drift from the Kotlin constants. Constants are emitted in the
order they are declared in the Kotlin file.

Usage:
  python tools/tesseract_sync.py          # rewrite the constants block in the HTML
  python tools/tesseract_sync.py --check  # exit 1 if the HTML block is out of date
"""
import argparse
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
KOTLIN = ROOT / "fixtures/tesseract/TesseractConstants.kt"
HTML = ROOT / "docs/lab/hexcore-tesseract-testbed.html"
BEGIN = "// BEGIN TESSERACT CONSTANTS (generated from TesseractConstants.kt)"
END = "// END TESSERACT CONSTANTS"

# Every constant must be a plain numeric expression so it is valid JavaScript too
# (for example: 1.0 / 120.0, 1e-9).
NUMERIC = re.compile(r"^[0-9eE+\-*/().\s]+$")


def kotlin_constants(text):
    """Return [(name, expression)] for every `const val` in the Kotlin source, in order."""
    out = []
    for m in re.finditer(r"^\s*const val (\w+)\s*=\s*(.+?)\s*$", text, re.M):
        name = m.group(1)
        value = m.group(2).split("//", 1)[0].strip()
        if not NUMERIC.match(value):
            raise SystemExit(f"Constant {name} is not a numeric expression: {value!r}")
        out.append((name, value))
    if not out:
        raise SystemExit("No constants found in " + str(KOTLIN))
    return out


def render_block(consts, indent):
    lines = [BEGIN, "const TESSERACT = {"]
    for name, value in consts:
        lines.append(f"  {name}: {value},")
    lines += ["};", END]
    return ("\n" + indent).join(lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()

    kotlin_text = KOTLIN.read_text(encoding="utf-8")
    html = HTML.read_text(encoding="utf-8")
    consts = kotlin_constants(kotlin_text)

    a = html.find(BEGIN)
    b = html.find(END)
    if a < 0 or b < 0 or b < a:
        raise SystemExit("Constants markers not found in " + str(HTML))
    line_start = html.rfind("\n", 0, a) + 1
    indent = html[line_start:a]
    end = b + len(END)
    block = render_block(consts, indent)

    if args.check:
        if html[a:end] != block:
            print("FAIL  constants: HTML block is out of date (run python tools/tesseract_sync.py)")
            return 1
        print(f"PASS  constants: {len(consts)} values match TesseractConstants.kt")
        return 0

    if html[a:end] == block:
        print(f"Constants already in sync: {len(consts)} values.")
        return 0
    HTML.write_text(html[:a] + block + html[end:], encoding="utf-8")
    print(f"Synced {len(consts)} constants into {HTML.relative_to(ROOT)}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
