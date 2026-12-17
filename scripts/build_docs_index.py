#!/usr/bin/env python3
"""Build docs/DOCS-INDEX.md: one map of every first-party markdown doc.

Run from anywhere:  python scripts/build_docs_index.py
Check without writing: python scripts/build_docs_index.py --check
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "docs" / "DOCS-INDEX.md"
VENDORED = (".claude", ".git")
LINK_SUFFIXES = {".md", ".kt", ".kts", ".py", ".ps1", ".sh", ".yml", ".yaml", ".json", ".txt", ".html", ".xml"}

TOKEN_RE = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_./-]*\.md")
URL_RE = re.compile(r"https?://\S+")
DATE_RE = re.compile(r"\b(20\d\d-\d\d-\d\d)\b")
VERIFIED_RE = re.compile(r"(?i)(?:\*\*)?verified(?:\*\*)?:\s*(20\d\d-\d\d-\d\d|—|-|none)")
GENERATED_RE = re.compile(r"(?im)^\s*(?:generated|built)\s+(?:from|by)\s+(.+)$")


def is_vendored(path: Path) -> bool:
    return any(part in VENDORED for part in path.relative_to(ROOT).parts)


def all_markdown() -> list[Path]:
    docs = [
        p
        for p in ROOT.rglob("*.md")
        if p.is_file() and not is_vendored(p) and p.resolve() != OUT.resolve()
    ]
    return sorted(docs, key=lambda p: p.relative_to(ROOT).as_posix())


def _strip_code_and_frontmatter(text: str) -> list[str]:
    lines = text.splitlines()
    if lines and lines[0].strip() == "---":
        for i in range(1, len(lines)):
            if lines[i].strip() == "---":
                lines = lines[i + 1 :]
                break
    out: list[str] = []
    fenced = False
    for line in lines:
        if line.lstrip().startswith("```"):
            fenced = not fenced
            continue
        if not fenced:
            out.append(line)
    return out


def purpose(text: str) -> str:
    lines = [line.strip() for line in _strip_code_and_frontmatter(text)]
    heading = ""
    for line in lines:
        if line.startswith("# "):
            heading = line.lstrip("# ").strip()
            break
    body = ""
    for line in lines:
        if not line or line.startswith("#") or line.startswith("|"):
            continue
        body = line.lstrip("> ").strip()
        break
    generic = {"lattice edge", "agents", "docs index"}
    out = heading if heading and heading.lower() not in generic else (body or heading or "—")
    out = out.replace("|", "\\|").strip()
    return out if len(out) <= 140 else out[:137].rstrip() + "…"


def date_field(text: str) -> tuple[str, bool]:
    """Return (date, is_explicit). Explicit = a `Verified:` line; else latest ISO date in the doc."""
    m = VERIFIED_RE.search(text)
    if m:
        return m.group(1), True
    dates = DATE_RE.findall(text)
    if dates:
        return max(dates), False
    return "—", False


def generated(text: str) -> str:
    m = GENERATED_RE.search(text)
    if not m:
        return "—"
    out = re.split(r"\.\s+", m.group(1).strip())[0]
    return out.replace("|", "\\|")


def inbound_map(docs: list[Path]) -> dict[Path, int]:
    docset = {p.resolve() for p in docs}
    counts = {p.resolve(): 0 for p in docs}
    sources = [
        p
        for p in ROOT.rglob("*")
        if p.is_file()
        and p.suffix in LINK_SUFFIXES
        and not is_vendored(p)
        and p.resolve() != OUT.resolve()
    ]
    for src in sources:
        try:
            text = src.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        hit: set[Path] = set()
        src_resolved = src.resolve()
        # Resolve every *.md token against the source dir (sibling link) and repo root (repo path).
        # URLs are stripped first so an external URL path ending in README.md is never read as local.
        cleaned = URL_RE.sub(" ", text).replace("\\", "/")
        for token in TOKEN_RE.findall(cleaned):
            # Paths with '/' may be repo-rooted. A bare filename means the sibling when one exists;
            # in a markdown file with no such sibling, fall back to the repo root (e.g. a root README).
            # Code files get no root fallback: a bare filename there is too ambiguous.
            if "/" in token:
                bases = (src.parent, ROOT)
            elif (src.parent / token).exists() or src.suffix != ".md":
                bases = (src.parent,)
            else:
                bases = (src.parent, ROOT)
            for base in bases:
                try:
                    cand = (base / token).resolve()
                except OSError:
                    continue
                if cand in docset and cand != src_resolved:
                    hit.add(cand)
        for cand in hit:
            counts[cand] = counts.get(cand, 0) + 1
    return counts


def render(docs: list[Path]) -> str:
    counts = inbound_map(docs)
    rows = []
    orphans = []
    for doc in docs:
        rel = doc.relative_to(ROOT).as_posix()
        text = doc.read_text(encoding="utf-8", errors="ignore")
        n = counts.get(doc.resolve(), 0)
        date, explicit = date_field(text)
        rows.append((rel, purpose(text), date, explicit, generated(text), n))
        if n == 0:
            orphans.append(rel)

    lines = [
        "# Docs index",
        "",
        "Generated by `scripts/build_docs_index.py`. Do not edit by hand: run the script.",
        "Scope: every first-party `*.md` in the repository (`.claude/` vendored skill references and `.git/` excluded).",
        "`Date` is the explicit `Verified:` date when present (marked *), otherwise the latest ISO date found in the doc — a hint, not a guarantee.",
        "`Inbound` counts distinct files that link to the doc or name its path.",
        "",
        "## Summary",
        "",
        f"- First-party markdown docs: {len(rows)}",
        f"- Docs with an explicit `Verified:` date: {sum(1 for r in rows if r[3])}",
        f"- Docs with any date found: {sum(1 for r in rows if r[2] != '—')}",
        f"- Generated docs: {sum(1 for r in rows if r[4] != '—')}",
        f"- Orphan docs (0 inbound references): {len(orphans)}",
        "",
        "## Index",
        "",
        "| Doc | Purpose | Date | Generated | Inbound |",
        "| :--- | :--- | :--- | :--- | ---: |",
    ]
    for rel, pur, date, explicit, gen, n in rows:
        shown = f"{date}*" if explicit else date
        lines.append(f"| `{rel}` | {pur} | {shown} | {gen} | {n} |")
    lines += ["", "## Orphan docs", ""]
    if orphans:
        lines += [f"- `{rel}`" for rel in orphans]
    else:
        lines.append("- None")
    lines.append("")
    return "\n".join(lines)


def main(argv: list[str]) -> int:
    docs = all_markdown()
    body = render(docs)
    if "--check" in argv:
        current = OUT.read_text(encoding="utf-8") if OUT.exists() else ""
        if current != body:
            print("docs/DOCS-INDEX.md is out of date; run python scripts/build_docs_index.py")
            return 1
        print("docs/DOCS-INDEX.md is up to date")
        return 0
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(body, encoding="utf-8", newline="\n")
    print(f"wrote {OUT.relative_to(ROOT).as_posix()} ({len(docs)} docs)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
