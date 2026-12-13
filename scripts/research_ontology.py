#!/usr/bin/env python3
"""Render and check the research Memory Ontology Network catalog.

`docs/research/android-edge-ai-kb-2026-12-13/ontology.json` is the source of
truth for the node and edge catalogs. The two catalog tables in `ONTOLOGY.md`
are generated from it. The narrative sections of `ONTOLOGY.md` stay curated.

Run:
  python scripts/research_ontology.py            # rewrite the catalog tables
  python scripts/research_ontology.py --check    # fail on any drift
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MD = ROOT / "docs" / "research" / "android-edge-ai-kb-2026-12-13" / "ONTOLOGY.md"
JSON = ROOT / "docs" / "research" / "android-edge-ai-kb-2026-12-13" / "ontology.json"

NODE_HEADING = "## 3. Node catalog"
EDGE_HEADING = "## 4. Edge catalog"
NEXT_HEADING = "## 5. Capability matrix"

NODE_HEADER = "| Node | Type | Role | Status | Key sources |"
NODE_RULE = "|---|---|---|---|---|"
EDGE_HEADER = "| From | Relation | To | Meaning | Status |"
EDGE_RULE = "|---|---|---|---|---|"


def load(json_path: pathlib.Path | str = JSON) -> dict:
    return json.loads(pathlib.Path(json_path).read_text(encoding="utf-8"))


def sources(node: dict) -> str:
    return ", ".join(node.get("source_ids") or [])


def node_table(data: dict) -> str:
    lines = [NODE_HEADER, NODE_RULE]
    for node in data["nodes"]:
        lines.append(
            f"| {node['prose_label']} | {node['type_label']} | {node['role']} "
            f"| {node['status_label']} | {sources(node)} |"
        )
    return "\n".join(lines)


def edge_table(data: dict) -> str:
    by_id = {node["id"]: node for node in data["nodes"]}
    lines = [EDGE_HEADER, EDGE_RULE]
    for edge in data["edges"]:
        lines.append(
            f"| {by_id[edge['from']]['prose_label']} | {edge['relation_label']} "
            f"| {by_id[edge['to']]['prose_label']} | {edge['meaning']} "
            f"| {edge['status_label']} |"
        )
    return "\n".join(lines)


def _section_body(text: str, heading: str, next_heading: str) -> str:
    start = text.index(heading) + len(heading)
    end = text.index(next_heading, start)
    return text[start:end]


def _normalise(text: str) -> str:
    return "\n".join(line.rstrip() for line in text.replace("\r\n", "\n").strip().split("\n"))


def validation_problems(data: dict) -> list[str]:
    problems: list[str] = []
    ids: set[str] = set()
    labels: set[str] = set()
    for node in data.get("nodes", []):
        node_id = node.get("id")
        if not node_id:
            problems.append("a node has no id")
            continue
        if node_id in ids:
            problems.append(f"duplicate node id: {node_id}")
        ids.add(node_id)
        for key in ("prose_label", "type_label", "role", "status_label"):
            if not node.get(key):
                problems.append(f"node {node_id} has no {key}")
        label = node.get("prose_label")
        if label and label in labels:
            problems.append(f"duplicate node label: {label}")
        if label:
            labels.add(label)
        for key in ("prose_label", "type_label", "role", "status_label"):
            value = node.get(key, "")
            if "|" in str(value) or "\n" in str(value):
                problems.append(f"node {node_id} {key} contains a table separator")
        if not isinstance(node.get("source_ids", []), list):
            problems.append(f"node {node_id} source_ids is not a list")
    for edge in data.get("edges", []):
        if edge.get("from") not in ids:
            problems.append(f"edge from unknown node: {edge.get('from')}")
        if edge.get("to") not in ids:
            problems.append(f"edge to unknown node: {edge.get('to')}")
        for key in ("relation_label", "status_label"):
            if not edge.get(key):
                problems.append(f"edge {edge.get('from')} -> {edge.get('to')} has no {key}")
        if "meaning" not in edge:
            problems.append(f"edge {edge.get('from')} -> {edge.get('to')} has no meaning")
        for key in ("relation_label", "meaning", "status_label"):
            value = edge.get(key, "")
            if "|" in str(value) or "\n" in str(value):
                problems.append(f"edge {edge.get('from')} -> {edge.get('to')} {key} contains a table separator")
    return problems


def problems(md_path: pathlib.Path | str = MD, json_path: pathlib.Path | str = JSON) -> list[str]:
    data = load(json_path)
    text = pathlib.Path(md_path).read_text(encoding="utf-8")
    found: list[str] = []
    found.extend(validation_problems(data))
    try:
        node_body = _section_body(text, NODE_HEADING, EDGE_HEADING)
        edge_body = _section_body(text, EDGE_HEADING, NEXT_HEADING)
    except ValueError:
        return ["ONTOLOGY.md has no node or edge catalog section"]
    if _normalise(node_body) != node_table(data):
        found.append("the node catalog in ONTOLOGY.md drifts from ontology.json")
    if _normalise(edge_body) != edge_table(data):
        found.append("the edge catalog in ONTOLOGY.md drifts from ontology.json")
    return found


def write(md_path: pathlib.Path | str = MD, json_path: pathlib.Path | str = JSON) -> None:
    data = load(json_path)
    text = pathlib.Path(md_path).read_text(encoding="utf-8")
    node_body = _section_body(text, NODE_HEADING, EDGE_HEADING)
    edge_body = _section_body(text, EDGE_HEADING, NEXT_HEADING)
    text = text.replace(node_body, "\n" + node_table(data) + "\n\n", 1)
    text = text.replace(edge_body, "\n" + edge_table(data) + "\n\n", 1)
    pathlib.Path(md_path).write_text(text, encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="Render or check the research ontology catalog.")
    parser.add_argument("--check", action="store_true", help="verify only, write nothing")
    parser.add_argument("--md", default=str(MD), help="ONTOLOGY.md path")
    parser.add_argument("--json", default=str(JSON), help="ontology.json path")
    args = parser.parse_args()

    if not args.check:
        write(args.md, args.json)
    found = problems(args.md, args.json)
    for item in found:
        print(f"PROBLEM {item}")
    if found:
        print(f"RESEARCH_ONTOLOGY_CHECK_FAILED problems={len(found)}")
        return 1
    data = load(args.json)
    print(
        "RESEARCH_ONTOLOGY_CHECK_PASSED "
        f"nodes={len(data['nodes'])} edges={len(data['edges'])}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
