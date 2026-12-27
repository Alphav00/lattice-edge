#!/usr/bin/env python3
"""Board DSL v1.2 parser, algorithmic C-validator, and receipt hasher.

Grammar sections:
  nodes:            <ID> | <LABEL> | <SEAT> | files=<csv_or_none> [| status=<state>]
  edges:            <SRC> -> <DST> [label]
  loops:            <SRC> -> <DST> | max=<N> | when=<condition>
  governance_loops: <SRC> -> <DST> | max=<N> | when=<condition>

Enforces:
  - Every endpoint in edges: and loops: exists in nodes:
  - Process-level loops (e.g., audit -> fix -> audit) live in governance_loops:
  - Zero cycles in directed edges:
  - Zero orphan nodes (when len(nodes) > 1)
  - H -> I carries [green]
  - C -> D and C -> E carry [valid only]
  - Algorithmic maxDepth <= 32 (DAG longest path + max loop iterations)
  - Algorithmic disjoint_files across distinct nodes
  - Prints full 64-hex SHA-256 (zero truncation)
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import sys
from dataclasses import dataclass, field

MAX_DEPTH_CEILING = 32
LABEL_RE = re.compile(r"\[([^\]]+)\]")


@dataclass
class DslNode:
    id: str
    label: str
    seat: str
    files: list[str] = field(default_factory=list)
    status: str = "PENDING"


@dataclass
class DslEdge:
    src: str
    dst: str
    label: str = ""


@dataclass
class DslLoop:
    src: str
    dst: str
    max_iterations: int = 1
    when: str = ""


@dataclass
class DslGraph:
    nodes: list[DslNode] = field(default_factory=list)
    edges: list[DslEdge] = field(default_factory=list)
    loops: list[DslLoop] = field(default_factory=list)
    governance_loops: list[DslLoop] = field(default_factory=list)


@dataclass
class DslIssue:
    code: str
    message: str


def sha256_hex(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def parse_dsl(source: str) -> DslGraph:
    graph = DslGraph()
    section = ""
    for raw_line in source.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line in {"nodes:", "edges:", "loops:", "governance_loops:"}:
            section = line[:-1]
            continue
        if section == "nodes":
            parts = [p.strip() for p in line.split("|")]
            node_id = parts[0]
            label = parts[1] if len(parts) > 1 else node_id
            seat = parts[2] if len(parts) > 2 else "S1_BUILDER"
            files: list[str] = []
            status = "PENDING"
            for part in parts[3:]:
                if part.startswith("files="):
                    val = part[len("files="):].strip()
                    if val and val.lower() != "none":
                        files = [f.strip() for f in val.split(",") if f.strip()]
                elif part.startswith("status="):
                    status = part[len("status="):].strip()
            graph.nodes.append(DslNode(node_id, label, seat, files, status))
        elif section == "edges":
            m_label = LABEL_RE.search(line)
            label = m_label.group(1).strip() if m_label else ""
            edge_part = LABEL_RE.sub("", line).strip()
            if "->" in edge_part:
                src, dst = [s.strip() for s in edge_part.split("->", 1)]
                graph.edges.append(DslEdge(src, dst, label))
        elif section in {"loops", "governance_loops"}:
            parts = [p.strip() for p in line.split("|")]
            arrow = parts[0]
            if "->" not in arrow:
                continue
            src, dst = [s.strip() for s in arrow.split("->", 1)]
            max_iter = 1
            when = ""
            for part in parts[1:]:
                if part.startswith("max="):
                    max_iter = int(part[len("max="):].strip())
                elif part.startswith("when="):
                    when = part[len("when="):].strip()
            loop = DslLoop(src, dst, max_iter, when)
            if section == "loops":
                graph.loops.append(loop)
            else:
                graph.governance_loops.append(loop)
    return graph


def _find_cycle(node_ids: set[str], edges: list[DslEdge]) -> list[str]:
    adj: dict[str, list[str]] = {nid: [] for nid in node_ids}
    for e in edges:
        if e.src in adj:
            adj[e.src].append(e.dst)
    color: dict[str, int] = {}

    def dfs(u: str) -> bool:
        color[u] = 1
        for v in adj.get(u, []):
            c = color.get(v, 0)
            if c == 1:
                return True
            if c == 0 and v in adj and dfs(v):
                return True
        color[u] = 2
        return False

    cycle_nodes: list[str] = []
    for nid in sorted(node_ids):
        if color.get(nid, 0) == 0 and dfs(nid):
            cycle_nodes.append(nid)
    return cycle_nodes


def _compute_max_depth(node_ids: set[str], edges: list[DslEdge], loops: list[DslLoop]) -> int:
    adj: dict[str, list[str]] = {nid: [] for nid in node_ids}
    for e in edges:
        if e.src in adj and e.dst in node_ids:
            adj[e.src].append(e.dst)
    memo: dict[str, int] = {}
    visiting: set[str] = set()

    def longest(u: str) -> int:
        if u in memo:
            return memo[u]
        if u in visiting:
            return 0
        visiting.add(u)
        best = 1
        for v in adj.get(u, []):
            cand = 1 + longest(v)
            if cand > best:
                best = cand
        visiting.remove(u)
        memo[u] = best
        return best

    dag_depth = max((longest(nid) for nid in node_ids), default=0)
    loop_depth = sum(max(0, lp.max_iterations) for lp in loops)
    return dag_depth + loop_depth


def validate_dsl(graph: DslGraph, max_depth_ceiling: int = MAX_DEPTH_CEILING) -> tuple[bool, int, list[DslIssue]]:
    issues: list[DslIssue] = []
    node_ids = {n.id for n in graph.nodes}

    for e in graph.edges:
        if e.src not in node_ids:
            issues.append(DslIssue("UNDEFINED_EDGE_ENDPOINT", f"edge src '{e.src}' not defined in nodes:"))
        if e.dst not in node_ids:
            issues.append(DslIssue("UNDEFINED_EDGE_ENDPOINT", f"edge dst '{e.dst}' not defined in nodes:"))
        if e.src == "H" and e.dst == "I" and e.label.lower() != "green":
            issues.append(DslIssue("MISSING_GREEN_GATE", "edge H -> I must carry [green]"))
        if e.src == "C" and e.dst in {"D", "E"} and e.label.lower() != "valid only":
            issues.append(DslIssue("MISSING_VALID_ONLY_GUARD", f"edge C -> {e.dst} must carry [valid only]"))

    for lp in graph.loops:
        if lp.src not in node_ids:
            issues.append(DslIssue("UNDEFINED_LOOP_ENDPOINT", f"loop src '{lp.src}' not defined in nodes:"))
        if lp.dst not in node_ids:
            issues.append(DslIssue("UNDEFINED_LOOP_ENDPOINT", f"loop dst '{lp.dst}' not defined in nodes:"))
        if lp.max_iterations <= 0:
            issues.append(DslIssue("INVALID_LOOP_MAX", f"loop {lp.src} -> {lp.dst} max must be > 0"))

    if len(node_ids) > 1:
        connected: set[str] = set()
        for e in graph.edges:
            connected.add(e.src)
            connected.add(e.dst)
        for nid in sorted(node_ids - connected):
            issues.append(DslIssue("ORPHAN_NODE", f"node '{nid}' has no incident edges"))

    cycles = _find_cycle(node_ids, graph.edges)
    for nid in cycles:
        issues.append(DslIssue("CYCLE_DETECTED", f"cycle reachable from '{nid}'"))

    file_owners: dict[str, str] = {}
    for n in graph.nodes:
        for fpath in n.files:
            if fpath in file_owners and file_owners[fpath] != n.id:
                issues.append(
                    DslIssue(
                        "DISJOINT_FILES_VIOLATION",
                        f"file '{fpath}' claimed by both '{file_owners[fpath]}' and '{n.id}'",
                    )
                )
            else:
                file_owners[fpath] = n.id

    max_depth = _compute_max_depth(node_ids, graph.edges, graph.loops)
    if max_depth > max_depth_ceiling:
        issues.append(
            DslIssue(
                "MAX_DEPTH_EXCEEDED",
                f"computed maxDepth={max_depth} exceeds ceiling {max_depth_ceiling}",
            )
        )

    return (len(issues) == 0, max_depth, issues)


def evaluate_file(path: pathlib.Path) -> dict[str, object]:
    text = path.read_text(encoding="utf-8")
    digest = sha256_hex(text)
    graph = parse_dsl(text)
    valid, max_depth, issues = validate_dsl(graph)
    return {
        "file": str(path),
        "sha256": digest,
        "valid": valid,
        "max_depth": max_depth,
        "nodes": len(graph.nodes),
        "edges": len(graph.edges),
        "loops": len(graph.loops),
        "governance_loops": len(graph.governance_loops),
        "issues": [{"code": i.code, "message": i.message} for i in issues],
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate Board DSL v1.2 .graph files")
    parser.add_argument("graph_file", nargs="?", help="Path to a .graph file")
    parser.add_argument("--all-fixtures", action="store_true", help="Run all fixtures under tools/board-dsl/fixtures")
    parser.add_argument("--json", action="store_true", help="Emit JSON output")
    args = parser.parse_args(argv)

    if args.all_fixtures:
        fixture_dir = pathlib.Path(__file__).resolve().parent / "fixtures"
        targets = sorted(fixture_dir.glob("*.graph"))
    elif args.graph_file:
        targets = [pathlib.Path(args.graph_file)]
    else:
        parser.error("Provide a .graph file path or --all-fixtures")
        return 2

    results = [evaluate_file(t) for t in targets]
    if args.json:
        print(json.dumps(results, indent=2))
    else:
        for r in results:
            status = "VALID" if r["valid"] else "INVALID"
            print(
                f"{status} {r['file']} sha256={r['sha256']} "
                f"maxDepth={r['max_depth']} issues={len(r['issues'])}"
            )
            for issue in r["issues"]:
                print(f"  - {issue['code']}: {issue['message']}")
    return 0 if all(r["valid"] for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
