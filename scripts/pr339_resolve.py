#!/usr/bin/env python3
"""Resolve the #339 merge with main, from the two sides only.

Run from the repository root while `git merge --no-commit origin/main` stopped
on conflicts. Nothing is copied by hand: each rule takes main's newer text and
splices in the roam slice that the branch already carries, or unions the two
sides. Every anchor is asserted, so a changed input fails before a commit.
"""

from __future__ import annotations

import json
import pathlib
import subprocess
import sys

S, M, E = "<<<<<<< HEAD\n", "=======\n", ">>>>>>> origin/main\n"
ROOT = pathlib.Path.cwd()
MAIN = "f382d66"


def ours(path: str) -> str:
    return subprocess.run(["git", "show", f":2:{path}"], capture_output=True, text=True, check=True).stdout


def their(path: str) -> str:
    return subprocess.run(["git", "show", f":3:{path}"], capture_output=True, text=True, check=True).stdout


def take(path: str) -> None:
    subprocess.run(["git", "checkout", "--theirs", "--", path], check=True)


def cut(text: str, start: str, end: str) -> tuple[int, int]:
    i = text.index(start)
    return i, text.index(end, i)


def cut_block(text: str, start: str, end: str) -> str:
    i, j = cut(text, start, end)
    return text[i:j]


def swap_once(text: str, old: str, new: str) -> str:
    if text.count(old) != 1:
        raise SystemExit(f"anchor not unique: {old[:60]} count={text.count(old)}")
    return text.replace(old, new)


def union(path: pathlib.Path, custom: dict[int, str]) -> None:
    text, res, n, i = path.read_text(encoding="utf-8"), [], 0, 0
    while True:
        a = text.find(S, i)
        if a < 0:
            res.append(text[i:])
            break
        res.append(text[i:a])
        b = text.find(M, a + len(S))
        c = text.find(E, b + len(M))
        if b < 0 or c < 0:
            raise SystemExit(f"bad conflict block in {path}")
        left, right = text[a + len(S) : b], text[b + len(M) : c]
        if n in custom:
            res.append(custom[n])
        else:
            res.append(left + ("" if left.endswith("\n") or not left else "\n") + right)
        n += 1
        i = c + len(E)
    out = "".join(res)
    if S in out or E.strip() in out:
        raise SystemExit(f"markers left in {path}")
    path.write_text(out, encoding="utf-8")
    print(f"RESOLVED {path} ({n} blocks)")


def line_of(symbol: str) -> int:
    source = (ROOT / "app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt").read_text(encoding="utf-8")
    for number, line in enumerate(source.splitlines(), 1):
        if line.strip().startswith(symbol):
            return number
    raise SystemExit(f"missing symbol {symbol}")


def main() -> int:
    # Main's newer text wins for these three.
    for path in ("README.md", "docs/ontology/README.md", ".github/workflows/ontology.yml"):
        take(path)

    # The Kotlin files: both sides, minus main's duplicate avatarRoam mapping
    # and its older setAvatarRoam.
    settings = ROOT / "app/src/main/kotlin/dev/lattice/edge/data/SettingsRepository.kt"
    text = settings.read_text(encoding="utf-8")
    blocks, i = [], 0
    while (a := text.find(S, i)) >= 0:
        b = text.find(M, a + len(S))
        c = text.find(E, b + len(M))
        blocks.append((text[a + len(S) : b], text[b + len(M) : c]))
        i = c + len(E)
    if len(blocks) != 4:
        raise SystemExit(f"SettingsRepository blocks: {len(blocks)}")
    third = blocks[2][1].replace("            avatarRoam = this[K.avatarRoam] ?: d.avatarRoam,\n", "")
    drop = (
        '    /** "Roam on screen": the roaming clock follows this switch while the bubble is shown. */\n'
        "    suspend fun setAvatarRoam(v: Boolean) = ctx.settingsStore.edit { it[K.avatarRoam] = v }\n"
    )
    if drop not in blocks[3][1]:
        raise SystemExit("main's setAvatarRoam block changed")
    union(settings, {2: third, 3: blocks[3][0] + blocks[3][1].replace(drop, "")})
    union(ROOT / "app/src/main/kotlin/dev/lattice/edge/ui/StatusScreen.kt", {})

    # Research notes: main's file, with the branch's roam tail from restartRoam.
    res, branch = their("docs/RESEARCH.md"), ours("docs/RESEARCH.md")
    mi, mj = cut(res, "- `AvatarOverlay.restartRoam`", "## Open risks")
    oi, oj = cut(branch, "- `AvatarOverlay.restartRoam`", "## Open risks")
    research = res[:mi] + branch[oi:oj] + res[mj:]
    research = swap_once(
        research,
        "is built on `feat/hex-roam-memory`; K37 is in review",
        "is on `feat/hex-roam-memory`, updated with `main`; K37 is in review",
    )
    (ROOT / "docs/RESEARCH.md").write_text(research, encoding="utf-8")

    # The plan: main's text, the new scope commit, and the branch's K37 block.
    plan, branch = their("docs/IMPLEMENTATION_PLAN.md"), ours("docs/IMPLEMENTATION_PLAN.md")
    plan = swap_once(plan, "at `origin/main` = `8a3385b`", f"at `origin/main` = `{MAIN}`")
    plan = swap_once(plan, "Current `main` is `8a3385b`.", f"Current `main` is `{MAIN}`.")
    block = cut_block(branch, "The follow-up on `feat/hex-roam-memory` adds K37.", "## Part 2: the workstreams")
    block = swap_once(
        block,
        "Built on `feat/hex-roam-memory`, stacked on the ontology branch.",
        "On `feat/hex-roam-memory`, updated with `main`.",
    )
    plan = swap_once(plan, "## Part 2: the workstreams", block + "## Part 2: the workstreams")
    plan = swap_once(plan, "(K1, K2, K3, K36)", "(K1, K2, K3, K36, K37)")
    (ROOT / "docs/IMPLEMENTATION_PLAN.md").write_text(plan, encoding="utf-8")

    # The ontology README names the merged commit; counts are fixed below.
    readme = ROOT / "docs/ontology/README.md"
    readme.write_text(
        swap_once(readme.read_text(encoding="utf-8"), "at `8a3385b`", f"at `{MAIN}`"), encoding="utf-8"
    )

    # Curated model: main's file, the branch's roam flow and avatar package.
    cur = their("docs/ontology/curated.json")
    bjson, mjson = json.loads(ours("docs/ontology/curated.json")), json.loads(cur)
    flow_o = next(f for f in bjson["flows"] if f["id"] == "roam_on_screen")
    flow_m = next(f for f in mjson["flows"] if f["id"] == "roam_on_screen")
    cur = swap_once(cur, json.dumps(flow_m["summary"]), json.dumps(flow_o["summary"]))
    cur = swap_once(
        cur,
        '"Avatar poses, motion, mood, the edge dock and the feedback ledger."',
        '"Avatar poses, motion, mood, the roam trail, the edge dock and the feedback ledger."',
    )
    if flow_o["steps"] != flow_m["steps"]:
        extra = [s for s in flow_o["steps"] if s not in flow_m["steps"]]
        anchor = '        "sym:core:avatar:Roam",\n'
        cur = swap_once(cur, anchor, anchor + "".join(f'        "{s}",\n' for s in extra))
    restart, ask = line_of("private fun restartRoam("), line_of("private fun ask(")
    cur = swap_once(cur, '"line": 448,', f'"line": {restart},')
    cur = swap_once(cur, '"line": 628,', f'"line": {ask},')
    (ROOT / "docs/ontology/curated.json").write_text(cur, encoding="utf-8")

    # Board: main's cards, the branch's K37 card before K38.
    board = json.loads(their("docs/ontology/board.json"))
    branch_board = json.loads(ours("docs/ontology/board.json"))
    card = next(c for c in branch_board["cards"] if c["id"] == "K37")
    card["acceptance"] = card["acceptance"].replace(
        "built on feat/hex-roam-memory, not merged.", "the Pixel 10 run is still open."
    )
    ids = [c["id"] for c in board["cards"]]
    if "K37" in ids or "K38" not in ids:
        raise SystemExit("board card ids changed")
    board["cards"].insert(ids.index("K38"), card)
    board["source"] = f"origin/main @ {MAIN}"
    (ROOT / "docs/ontology/board.json").write_text(
        json.dumps(board, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )

    build = subprocess.run([sys.executable, "scripts/build_ontology.py"], capture_output=True, text=True)
    if build.returncode != 0:
        print(build.stdout, build.stderr)
        raise SystemExit("generator failed")

    text = readme.read_text(encoding="utf-8")
    for old, new in [
        ("| `symbol` | 1083 |", "| `symbol` | 1093 |"),
        ("| `contains` | 1123 |", "| `contains` | 1133 |"),
        ("| `depends_on` | 199 |", "| `depends_on` | 200 |"),
        ("| 0 | Surface | 9 | 64 | 20066 |", "| 0 | Surface | 9 | 64 | 20202 |"),
        ("| 1 | App orchestration | 19 | 60 | 11564 |", "| 1 | App orchestration | 19 | 62 | 11860 |"),
        ("| 2 | Engines and routing | 3 | 33 | 3862 |", "| 2 | Engines and routing | 3 | 34 | 3915 |"),
        ("| 4 | Domain | 10 | 81 | 9608 |", "| 4 | Domain | 10 | 83 | 9895 |"),
        ("`app/.../data/SettingsRepository.kt` | 52 |", "`app/.../data/SettingsRepository.kt` | 53 |"),
        ("AvatarOverlay.kt:448`", f"AvatarOverlay.kt:{restart}`"),
        ("AvatarOverlay.kt:628`", f"AvatarOverlay.kt:{ask}`"),
    ]:
        text = swap_once(text, old, new)
    readme.write_text(text, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
