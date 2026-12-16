#!/usr/bin/env python3
"""Check the monitored docs/hex folder against docs/design-tokens.json.

Checks:
  1. docs/hex/GRIMOIRE.md and docs/hex/SOUL.md are raw UTF-8 with no BOM and no HTML entities.
  2. Every hex colour in GRIMOIRE.md exists as a colour token in docs/design-tokens.json.
  3. Every row of the GRIMOIRE.md palette table names a components.hex token whose
     resolved hex matches the row hex, and marks its Pantone match "nearest, approximate".
  4. Every token in components.hex appears in the palette table.
  5. The SOUL.md small-model block at the end has at most 3 lines, each at most 200
     characters, and nothing follows it.
  6. .github/CODEOWNERS names an owner for docs/hex/.

Standard library only, so it runs before any pip install in CI.

Usage:
  python3 tools/check_hex_docs.py
"""
from __future__ import annotations

import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOKENS = ROOT / "docs/design-tokens.json"
GRIMOIRE = ROOT / "docs/hex/GRIMOIRE.md"
SOUL = ROOT / "docs/hex/SOUL.md"
CODEOWNERS = ROOT / ".github/CODEOWNERS"

HEX_RE = re.compile(r"#[0-9A-Fa-f]{6}\b")
TOKEN_PATH_RE = re.compile(r"components\.hex\.[a-z0-9-]+")
HTML_ENTITY_RE = re.compile(r"&(?:[A-Za-z][A-Za-z0-9]{1,31}|#\d+|#x[0-9A-Fa-f]+);")
SOUL_MAX_LINES = 3
SOUL_MAX_LINE_CHARS = 200
PALETTE_PANTONE_NOTE = "nearest, approximate"


class Problem(Exception):
    pass


def read_raw_utf8(path: pathlib.Path) -> str:
    if not path.is_file():
        raise Problem(f"{path.relative_to(ROOT)} is missing")
    raw = path.read_bytes()
    if raw.startswith(b"\xef\xbb\xbf"):
        raise Problem(f"{path.relative_to(ROOT)} starts with a UTF-8 byte order mark")
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise Problem(f"{path.relative_to(ROOT)} is not raw UTF-8: {exc}")
    match = HTML_ENTITY_RE.search(text)
    if match:
        raise Problem(f"{path.relative_to(ROOT)} has an HTML entity: {match.group(0)}")
    return text


def index_tokens(tokens: dict) -> dict[str, dict]:
    out: dict[str, dict] = {}
    for group, body in tokens.get("primitives", {}).items():
        for name, token in body.items():
            out[f"primitives.{group}.{name}"] = token
    for mode, body in tokens.get("semantic", {}).items():
        for name, token in body.items():
            out[f"semantic.{mode}.{name}"] = token
    for component, body in tokens.get("components", {}).items():
        for name, token in body.items():
            out[f"components.{component}.{name}"] = token
    return out


def resolve(path: str, table: dict[str, dict]) -> dict:
    seen = set()
    current = path
    while True:
        if current in seen:
            raise Problem(f"token alias loop at {current}")
        seen.add(current)
        token = table.get(current)
        if token is None:
            raise Problem(f"unknown token {current}")
        value = token.get("$value")
        if isinstance(value, str) and value.startswith("{") and value.endswith("}"):
            current = value[1:-1].strip()
            continue
        return token


def hex_of(path: str, table: dict[str, dict]) -> str:
    value = str(resolve(path, table).get("$value", "")).upper()
    if not re.fullmatch(r"#[0-9A-F]{6}([0-9A-F]{2})?", value):
        raise Problem(f"{path} is not a hex colour token: {value}")
    return value[:7]


def check_grimoire(text: str, table: dict[str, dict]) -> int:
    problems: list[str] = []
    token_hexes = {
        hex_of(path, table)
        for path, token in table.items()
        if token.get("$type") == "color" and path.startswith(("primitives.", "semantic.", "components."))
    }

    for match in HEX_RE.finditer(text):
        value = match.group(0).upper()
        if value not in token_hexes:
            line = text[: match.start()].count("\n") + 1
            problems.append(f"GRIMOIRE.md:{line}: colour {value} is not in design-tokens.json")

    # Palette table rows: | Colour | Hex | Token | Nearest Pantone | Use |
    palette_rows = 0
    seen_tokens: set[str] = set()
    lines = text.splitlines()
    in_palette = False
    for line_no, line in enumerate(lines, start=1):
        if line.startswith("## "):
            in_palette = line.strip() == "## Palette"
            continue
        if not in_palette or not line.strip().startswith("|"):
            continue
        cells = [cell.strip() for cell in line.strip().strip("|").split("|")]
        if len(cells) < 5 or cells[1].startswith("---") or cells[1] == "Hex":
            continue
        hex_match = re.fullmatch(r"`?(#[0-9A-Fa-f]{6})`?", cells[1])
        if not hex_match:
            continue
        palette_rows += 1
        row_hex = hex_match.group(1).upper()
        token_match = TOKEN_PATH_RE.search(cells[2])
        if not token_match:
            problems.append(f"GRIMOIRE.md:{line_no}: palette row has no components.hex token")
            continue
        token_path = token_match.group(0)
        seen_tokens.add(token_path)
        try:
            token_hex = hex_of(token_path, table)
        except Problem as exc:
            problems.append(f"GRIMOIRE.md:{line_no}: {exc}")
            continue
        if token_hex != row_hex:
            problems.append(
                f"GRIMOIRE.md:{line_no}: row hex {row_hex} does not match {token_path} ({token_hex})"
            )
        if PALETTE_PANTONE_NOTE not in cells[3]:
            problems.append(
                f"GRIMOIRE.md:{line_no}: Pantone match must be labelled '{PALETTE_PANTONE_NOTE}'"
            )

    expected_tokens = {
        path for path in table if path.startswith("components.hex.")
    }
    if palette_rows == 0:
        problems.append("GRIMOIRE.md: palette table has no rows")
    for missing in sorted(expected_tokens - seen_tokens):
        problems.append(f"GRIMOIRE.md: palette table is missing token {missing}")
    for extra in sorted(seen_tokens - expected_tokens):
        problems.append(f"GRIMOIRE.md: palette table names a token outside components.hex: {extra}")

    for problem in problems:
        print(f"FAIL  hex-docs: {problem}")
    return len(problems)


def check_soul(text: str) -> int:
    problems: list[str] = []
    lines = text.splitlines()
    heading_index = None
    for i, line in enumerate(lines):
        if line.strip().lower() == "## small-model version":
            heading_index = i
            break
    if heading_index is None:
        print("FAIL  hex-docs: SOUL.md has no '## Small-model version' heading")
        return 1

    after = lines[heading_index + 1 :]
    start = None
    end = None
    for i, line in enumerate(after):
        if start is None and line.strip().startswith("```"):
            start = i
        elif start is not None and line.strip().startswith("```"):
            end = i
            break
    if start is None or end is None:
        print("FAIL  hex-docs: SOUL.md small-model block has no fenced code block")
        return 1

    trailing = [line for line in after[end + 1 :] if line.strip()]
    if trailing:
        problems.append("SOUL.md: the small-model block must be the last content in the file")

    block = after[start + 1 : end]
    if not block:
        problems.append("SOUL.md: the small-model block is empty")
    if len(block) > SOUL_MAX_LINES:
        problems.append(
            f"SOUL.md: the small-model block has {len(block)} lines (max {SOUL_MAX_LINES})"
        )
    for number, line in enumerate(block, start=1):
        if not line.strip():
            problems.append(f"SOUL.md: small-model line {number} is blank")
        if len(line) > SOUL_MAX_LINE_CHARS:
            problems.append(
                f"SOUL.md: small-model line {number} has {len(line)} characters "
                f"(max {SOUL_MAX_LINE_CHARS})"
            )
    total = sum(len(line) for line in block)
    if total > 2400:
        problems.append(f"SOUL.md: the small-model block has {total} characters (max 2400)")

    for problem in problems:
        print(f"FAIL  hex-docs: {problem}")
    return len(problems)


def check_codeowners() -> int:
    if not CODEOWNERS.is_file():
        print("FAIL  hex-docs: .github/CODEOWNERS is missing")
        return 1
    text = CODEOWNERS.read_text(encoding="utf-8")
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("#") or not stripped:
            continue
        parts = stripped.split()
        if parts[0].rstrip("/") in ("docs/hex", "/docs/hex") and len(parts) >= 2 and parts[1].startswith("@"):
            return 0
    print("FAIL  hex-docs: .github/CODEOWNERS does not name an owner for docs/hex/")
    return 1


def main() -> int:
    problems = 0
    try:
        tokens = json.loads(TOKENS.read_text(encoding="utf-8"))
        table = index_tokens(tokens)
        grimoire_text = read_raw_utf8(GRIMOIRE)
        soul_text = read_raw_utf8(SOUL)
    except Problem as exc:
        print(f"FAIL  hex-docs: {exc}")
        return 1
    except Exception as exc:
        print(f"FAIL  hex-docs: {exc}")
        return 1

    problems += check_grimoire(grimoire_text, table)
    problems += check_soul(soul_text)
    problems += check_codeowners()

    if problems:
        print(f"FAIL  hex-docs: {problems} problem(s)")
        return 1
    print("PASS  hex-docs: GRIMOIRE colours match design-tokens.json; SOUL small-model block fits 3 x 200")
    return 0


if __name__ == "__main__":
    sys.exit(main())
