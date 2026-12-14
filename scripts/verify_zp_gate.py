#!/usr/bin/env python3
"""Repo-wide ZP-01..06 static zero-placeholder gate for Lattice Edge.

Scans all production source files and schemas under:
  - core/src/main/**
  - app/src/main/**
  - docs/*.schema.json
  - scripts/**

Patterns are loaded from the single canonical registry docs/zp-patterns.json.
"""

from __future__ import annotations

import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
ZP_REGISTRY_PATH = ROOT / "docs" / "zp-patterns.json"

SCAN_DIRS = [
    ROOT / "core" / "src" / "main",
    ROOT / "app" / "src" / "main",
    ROOT / "scripts",
]

SCAN_EXTENSIONS = {
    ".kt",
    ".java",
    ".cpp",
    ".c",
    ".h",
    ".hpp",
    ".py",
    ".sh",
    ".ps1",
    ".json",
    ".xml",
}


def load_zp_patterns(registry_path: pathlib.Path = ZP_REGISTRY_PATH) -> list[tuple[str, str, re.Pattern[str]]]:
    data = json.loads(registry_path.read_text(encoding="utf-8"))
    by_id = {entry["gate_id"]: entry for entry in data["patterns"]}
    ordered: list[tuple[str, str, re.Pattern[str]]] = []
    for gate_id in data["precedence"]:
        entry = by_id[gate_id]
        raw_pat = entry["pattern"]
        if entry.get("word_boundary"):
            raw_pat = rf"\b({raw_pat})\b"
        flags = re.IGNORECASE if entry.get("ignore_case") else 0
        ordered.append((gate_id, entry["code"], re.compile(raw_pat, flags)))
    return ordered


PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    (gate_id, pat) for gate_id, _code, pat in load_zp_patterns()
]

# Intentional, audited non-placeholder constructs that must not trip ZP-02/ZP-03:
# - Runtime IME prompt template token in PromptBuilder / ImeController / Drawer.
# - C/C++ variadic macro parameter list in lattice_gguf.cpp.
# - UI progress/status string literals ending in ellipsis (e.g., "Starting", "Testing").
# - Documented usage/example ellipses in KDoc and CLI usage strings.
ALLOWLIST_LINE_PATTERNS = {
    ("ZP-02", "app/src/main/cpp/lattice_gguf.cpp"): re.compile(
        r"^\s*#define\s+LOG[IE]\(\.\.\.\)"
    ),
    ("ZP-02", "core/src/main/kotlin/dev/lattice/edge/tts/ChatterboxClient.kt"): re.compile(
        r"^\s*\* Accepts "
    ),
    ("ZP-02", "app/src/main/kotlin/dev/lattice/edge/chat/ChatRepository.kt"): re.compile(
        r'^\s*/\*\* Pulls the "switched: \.\.\." part'
    ),
    ("ZP-02", "app/src/main/kotlin/dev/lattice/edge/ui/StatusScreen.kt"): re.compile(
        r'^\s*/\*\* "Ready on GPU"'
    ),
    ("ZP-02", "scripts/check-vulnerable-deps.py"): re.compile(
        r"Usage: check-vulnerable-deps\.py REPORT \[REPORT \.\.\.\]|SNAPSHOT, \.\.\.|releaseRuntimeClasspath - \.\.\."
    ),
}

UI_ELLIPSIS_FILES = {
    "app/src/main/kotlin/dev/lattice/edge/download/ModelDownloadWorker.kt",
    "app/src/main/kotlin/dev/lattice/edge/engine/GemmaEngine.kt",
    "app/src/main/kotlin/dev/lattice/edge/service/AssistantService.kt",
    "app/src/main/kotlin/dev/lattice/edge/ui/SettingsScreen.kt",
}
UI_ELLIPSIS_RE = re.compile(r'"[^"]*\.\.\."')

IME_PROMPT_TOKEN_FILES = {
    "core/src/main/kotlin/dev/lattice/edge/ime/PromptBuilder.kt",
    "app/src/main/kotlin/dev/lattice/edge/ime/ImeController.kt",
    "app/src/main/kotlin/dev/lattice/edge/ime/views/Drawer.kt",
}
IME_PROMPT_TOKEN = "{" + "{text}" + "}"


def collect_targets() -> list[pathlib.Path]:
    targets: list[pathlib.Path] = []
    for base in SCAN_DIRS:
        if not base.exists():
            continue
        for path in sorted(base.rglob("*")):
            if path.is_file() and path.suffix in SCAN_EXTENSIONS:
                targets.append(path)
    docs_dir = ROOT / "docs"
    if docs_dir.exists():
        for path in sorted(docs_dir.glob("*.schema.json")):
            if path.is_file():
                targets.append(path)
    return targets


def is_allowlisted(rel_path: str, gate_id: str, match_text: str, line: str) -> bool:
    if gate_id == "ZP-03" and match_text == IME_PROMPT_TOKEN and rel_path in IME_PROMPT_TOKEN_FILES:
        return True
    if gate_id == "ZP-02" and rel_path in UI_ELLIPSIS_FILES and UI_ELLIPSIS_RE.search(line):
        return True
    allow_re = ALLOWLIST_LINE_PATTERNS.get((gate_id, rel_path))
    if allow_re and allow_re.search(line):
        return True
    return False


def main() -> int:
    targets = collect_targets()
    violations = 0
    for path in targets:
        rel_path = path.relative_to(ROOT).as_posix()
        txt = path.read_text(encoding="utf-8")
        lines = txt.splitlines()
        for gate_id, pat in PATTERNS:
            for m in pat.finditer(txt):
                line_num = txt[: m.start()].count("\n") + 1
                line = lines[line_num - 1]
                if is_allowlisted(rel_path, gate_id, m.group(0), line):
                    continue
                print(f"VIOLATION {gate_id} in {rel_path}:{line_num}: {m.group(0)}")
                violations += 1
    if violations > 0:
        print(f"STATIC_GATE_VIOLATIONS={violations}")
        return 1
    print(f"STATIC_GATE_SCANNED_FILES={len(targets)}")
    print("STATIC_GATE_VIOLATIONS=0")
    return 0


if __name__ == "__main__":
    sys.exit(main())
