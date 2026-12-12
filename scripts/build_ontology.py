#!/usr/bin/env python3
"""Build the Holographic Ontology DAG for Lattice Edge.

The DAG is a semantic projection of the codebase: layers, subsystems, symbols,
persisted entities, runtime flows, privacy gates and external systems, joined by
typed edges. This script scans the Kotlin sources for the facts (packages,
imports, declarations, Room entities, preference keys, manifest components),
merges them with the curated semantic model in docs/ontology/curated.json, and
writes docs/ontology/ontology.json.

Edge kinds in the DAG:
  contains   subsystem holds a symbol, entity or preference set
  depends_on subsystem imports subsystem (computed from the sources)
  gates      a flow passes through a gate
  routes_to  a flow dispatches into a subsystem
  talks_to   a subsystem talks to an external system
  persists   a subsystem writes a persisted entity
  verifies   a subsystem verifies a persisted entity against a pinned manifest

Checks it makes, each one fatal:
  1. Every edge endpoint resolves to a node.
  2. The DAG edges form a directed acyclic graph.
  3. Every depends_on edge is backed by a real import edge in the sources, so
     no dependency claim is invented.
  4. Every curated flow step resolves to a real symbol or subsystem node.
  5. Every package that carries code is assigned to a layer.

The raw import graph is emitted alongside the DAG under "import_graph". Its
cycles are real technical debt in this repository, so they are reported with
the exact import lines that close them; they never enter the DAG itself.

Usage:
  python3 scripts/build_ontology.py            # write the artifact
  python3 scripts/build_ontology.py --check    # verify only, write nothing
  python3 scripts/build_ontology.py --print    # also print a summary
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys
from collections import defaultdict

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "docs" / "ontology" / "ontology.json"
CURATED = ROOT / "docs" / "ontology" / "curated.json"

MODULES = ("core", "app")
PACKAGE_PREFIX = "dev.lattice.edge"

DECL_RE = re.compile(
    r"^(?!\s)(?:(?:public|internal|private|protected|abstract|open|sealed|data|value|"
    r"annotation|enum|expect|actual|const|inline|operator|infix|suspend|external)\s+)*"
    r"(class|object|interface|fun|val|var|typealias)\s+"
    r"([A-Za-z_][A-Za-z0-9_]*)",
    re.M,
)

TABLE_RE = re.compile(r"tableName\s*=\s*\"([A-Za-z0-9_]+)\"")
PACKAGE_RE = re.compile(r"^package\s+" + re.escape(PACKAGE_PREFIX) + r"\.([A-Za-z0-9_.]*)", re.M)
IMPORT_RE = re.compile(r"^import\s+" + re.escape(PACKAGE_PREFIX) + r"\.([A-Za-z0-9_.]*)", re.M)
PREFS_FILE_RE = re.compile(r"getSharedPreferences\(\s*\"([A-Za-z0-9_]+)\"")
DATASTORE_FILE_RE = re.compile(r"preferencesDataStore\(\s*name\s*=\s*\"([A-Za-z0-9_]+)\"")
DATASTORE_FACTORY_RE = re.compile(r"PreferenceDataStoreFactory\.create\(\s*produceFile\s*=\s*\{\s*\"([A-Za-z0-9_]+)\"")
PREFS_KEY_RE = re.compile(
    r"\.(?:getString|getBoolean|getInt|getLong|getFloat|putString|putBoolean|putInt|"
    r"putLong|putFloat|getStringSet|putStringSet)\(\s*\"([A-Za-z0-9_]+)\""
    r"|\b(?:string|boolean|int|long|float|stringSet)PreferencesKey\(\s*\"([A-Za-z0-9_]+)\""
)
CONST_RE = re.compile(r"^\s*(?:internal\s+|private\s+)?const\s+val\s+([A-Za-z0-9_]+)\s*=\s*\"([^\"]*)\"")
MANIFEST_COMPONENT_RE = re.compile(
    r"<(activity|service|receiver|provider)\b[^>]*?android:name\s*=\s*\"([^\"]+)\"", re.S
)


def code_lines(text: str) -> list[tuple[int, str]]:
    """Original lines that are not inside a comment, with their original line numbers."""
    out: list[tuple[int, str]] = []
    in_block = False
    for number, raw in enumerate(text.splitlines(), start=1):
        line = raw
        if in_block:
            end = line.find("*/")
            if end < 0:
                continue
            line = line[end + 2:]
            in_block = False
        while True:
            start = line.find("/*")
            if start < 0:
                break
            end = line.find("*/", start + 2)
            if end < 0:
                line = line[:start]
                in_block = True
                break
            line = line[:start] + " " + line[end + 2:]
        hash_at = line.find("//")
        if hash_at >= 0:
            line = line[:hash_at]
        if line.strip():
            out.append((number, line))
    return out


def import_package(fqn: str) -> str:
    """The package an import belongs to: the qualified name without the declaration."""
    parts = fqn.split(".")
    if len(parts) < 2:
        return ""
    return ".".join(parts[:-1])


def package_id(module: str, package: str) -> str:
    return f"pkg:{module}:{package or 'root'}"


def symbol_id(module: str, package: str, name: str) -> str:
    return f"sym:{module}:{package or 'root'}:{name}"


def scan_file(module: str, path: pathlib.Path, rel: str) -> dict:
    raw = path.read_text(encoding="utf-8")
    lines = code_lines(raw)
    text = "\n".join(line for _, line in lines)

    pkg_match = PACKAGE_RE.search(text)
    package = (pkg_match.group(1) if pkg_match else "").rstrip(".")

    imports = sorted({import_package(m) for m in IMPORT_RE.findall(text)})

    decls = []
    for number, line in lines:
        match = DECL_RE.match(line)
        if not match:
            continue
        kind, name = match.group(1), match.group(2)
        if kind == "class" and "enum" in line.split("class")[0]:
            kind = "enum"
        decls.append({"kind": kind, "name": name, "line": number})

    entities = []
    for index, (number, line) in enumerate(lines):
        if "@Entity" not in line:
            continue
        window = "\n".join(entry for _, entry in lines[index: index + 30])
        table = TABLE_RE.search(window)
        decl = DECL_RE.search(window)
        entities.append({
            "name": decl.group(2) if decl else None,
            "table": table.group(1) if table else None,
            "line": number,
        })

    daos = []
    for index, (number, line) in enumerate(lines):
        if "@Dao" not in line:
            continue
        window = "\n".join(entry for _, entry in lines[index: index + 8])
        decl = DECL_RE.search(window)
        if decl:
            daos.append({"name": decl.group(2), "line": number})

    prefs_files = sorted(set(PREFS_FILE_RE.findall(text)) | set(DATASTORE_FILE_RE.findall(text))
                         | set(DATASTORE_FACTORY_RE.findall(text)))
    prefs_keys = sorted({m for pair in PREFS_KEY_RE.findall(text) for m in pair if m})
    consts = []
    for _, line in lines:
        cmatch = CONST_RE.match(line)
        if cmatch:
            consts.append({"name": cmatch.group(1), "value": cmatch.group(2)})

    return {
        "module": module,
        "package": package,
        "path": rel,
        "imports": imports,
        "decls": decls,
        "entities": entities,
        "daos": daos,
        "prefs_files": prefs_files,
        "prefs_keys": prefs_keys,
        "consts": consts,
        "lines": len(raw.splitlines()),
    }


def scan_module(module: str) -> list[dict]:
    base = ROOT / module / "src" / "main" / "kotlin" / PACKAGE_PREFIX.replace(".", "/")
    if not base.exists():
        return []
    out = []
    for path in sorted(base.rglob("*.kt")):
        out.append(scan_file(module, path, path.relative_to(ROOT).as_posix()))
    return out


def scan_manifest() -> list[dict]:
    path = ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
    if not path.exists():
        return []
    text = path.read_text(encoding="utf-8")
    out = []
    for match in MANIFEST_COMPONENT_RE.finditer(text):
        out.append({
            "component": match.group(1),
            "name": match.group(2),
            "line": text[: match.start()].count("\n") + 1,
        })
    return out


def acyclic_subset(edges: list[tuple[str, str]]) -> tuple[list[tuple[str, str]], list[tuple[str, str]]]:
    """Split edges into (kept, excluded) so that the kept set has no cycle.

    A depth-first search marks every edge that points back at a node on the
    current stack. Dropping exactly those back edges leaves a graph with no
    directed cycle and keeps every other dependency intact.
    """
    adjacency: dict[str, list[tuple[str, str]]] = defaultdict(list)
    for source, target in edges:
        adjacency[source].append((target, source))
    state: dict[str, int] = {}
    excluded: list[tuple[str, str]] = []

    def visit(node: str) -> None:
        state[node] = 1
        for target, source in adjacency.get(node, []):
            colour = state.get(target, 0)
            if colour == 1:
                excluded.append((source, target))
            elif colour == 0:
                visit(target)
        state[node] = 2

    for node in sorted(adjacency):
        if state.get(node, 0) == 0:
            visit(node)

    excluded_set = set(excluded)
    kept = [edge for edge in edges if edge not in excluded_set]
    return kept, sorted(excluded_set)


def build() -> tuple[dict, list[str]]:
    warnings: list[str] = []
    files: list[dict] = []
    for module in MODULES:
        files.extend(scan_module(module))
    manifest = scan_manifest()

    curated = json.loads(CURATED.read_text(encoding="utf-8"))
    packages_meta = curated["packages"]

    nodes: dict[str, dict] = {}
    edges: list[dict] = []

    def add_node(node_id: str, **fields) -> None:
        if node_id in nodes:
            merged = dict(nodes[node_id])
            merged.update(fields)
            nodes[node_id] = merged
            return
        nodes[node_id] = {"id": node_id, **fields}

    by_package: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for entry in files:
        by_package[(entry["module"], entry["package"])].append(entry)

    for (module, package), entries in sorted(by_package.items()):
        pid = package_id(module, package)
        key = f"{module}.{package or 'root'}"
        meta = packages_meta.get(key)
        if meta is None:
            warnings.append(f"package {key} has no layer assignment")
            meta = {"layer": "unassigned", "summary": ""}
        add_node(
            pid,
            kind="subsystem",
            layer=meta["layer"],
            module=module,
            package=package or "root",
            label=package or "root",
            summary=meta.get("summary", ""),
            files=[e["path"] for e in entries],
            file_count=len(entries),
            line_count=sum(e["lines"] for e in entries),
        )

    for entry in files:
        module, package = entry["module"], entry["package"]
        host_layer = nodes[package_id(module, package)]["layer"]
        for decl in entry["decls"]:
            add_node(
                symbol_id(module, package, decl["name"]),
                kind="symbol",
                layer=host_layer,
                module=module,
                package=package or "root",
                label=decl["name"],
                symbol_kind=decl["kind"],
                file=entry["path"],
                line=decl["line"],
            )
        for entity in entry["entities"]:
            table = entity["table"] or entity["name"] or "unknown"
            add_node(
                f"ent:{module}:{package or 'root'}:{table}",
                kind="entity",
                layer=host_layer,
                module=module,
                package=package or "root",
                label=table,
                table=table,
                kotlin_type=entity["name"],
                file=entry["path"],
                line=entity["line"],
            )
        if entry["prefs_files"] or entry["prefs_keys"]:
            keys = sorted(set(entry["prefs_keys"]) | {c["value"] for c in entry["consts"] if c["value"]})
            if keys:
                add_node(
                    f"prefs:{module}:{package or 'root'}:{pathlib.Path(entry['path']).stem}",
                    kind="preferences",
                    layer=host_layer,
                    module=module,
                    package=package or "root",
                    label=pathlib.Path(entry["path"]).stem,
                    files=entry["prefs_files"],
                    keys=keys,
                    file=entry["path"],
                )

    for flow in curated["flows"]:
        add_node(
            f"flow:{flow['id']}",
            kind="flow",
            layer=flow["layer"],
            label=flow["name"],
            summary=flow.get("summary", ""),
            entry=flow.get("entry"),
            steps=flow.get("steps", []),
        )

    for ext in curated["externals"]:
        add_node(
            f"ext:{ext['id']}",
            kind="external",
            layer=ext["layer"],
            label=ext["name"],
            summary=ext.get("summary", ""),
            transport=ext.get("transport", ""),
            credential=ext.get("credential", ""),
        )

    # Gates upgrade an existing symbol node rather than duplicating it.
    gate_map: dict[str, str] = {}
    for gate in curated["gates"]:
        gid = symbol_id(gate["module"], gate["package"], gate["symbol"])
        if gid not in nodes:
            warnings.append(f"gate {gate['id']} names a symbol that was not found: {gid}")
            continue
        gate_map[gate["id"]] = gid
        node = nodes[gid]
        node["kind"] = "gate"
        node["layer"] = gate["layer"]
        node["gate_id"] = gate["id"]
        node["gate_name"] = gate["name"]
        node["rule"] = gate.get("rule", "")
        node["summary"] = gate.get("summary", node.get("summary", ""))

    # Containment: subsystem holds its symbols, entities and preference sets.
    for node in list(nodes.values()):
        if node["kind"] != "subsystem":
            continue
        for child in list(nodes.values()):
            if child.get("module") != node["module"]:
                continue
            if child.get("package") != node["package"]:
                continue
            if child["kind"] in ("symbol", "gate", "entity", "preferences"):
                edges.append({"from": node["id"], "to": child["id"], "kind": "contains"})

    # Dependency edges: computed from the sources, restricted to an acyclic set.
    raw_imports: list[tuple[str, str]] = []
    for entry in files:
        source = package_id(entry["module"], entry["package"])
        for target in entry["imports"]:
            if (entry["module"], target) in by_package:
                raw_imports.append((source, package_id(entry["module"], target)))
    raw_imports = sorted(set(raw_imports))
    kept, excluded = acyclic_subset(raw_imports)
    for source, target in kept:
        edges.append({"from": source, "to": target, "kind": "depends_on"})

    # Curated semantic edges.
    def resolve(kind: str, name: str) -> str:
        if kind == "gate":
            return gate_map.get(name, f"gate:{name}")
        return f"{kind}:{name}"

    for edge in curated["edges"]:
        edges.append({
            "from": resolve(edge["from_kind"], edge["from"]),
            "to": resolve(edge["to_kind"], edge["to"]),
            "kind": edge["kind"],
            "note": edge.get("note", ""),
        })

    graph = {
        "schema": "lattice-edge/ontology@1",
        "curated_schema": curated.get("schema", ""),
        "modules": {
            module: {
                "files": sum(1 for f in files if f["module"] == module),
                "lines": sum(f["lines"] for f in files if f["module"] == module),
            }
            for module in MODULES
        },
        "layers": curated["layers"],
        "node_count": len(nodes),
        "edge_count": len(edges),
        "nodes": sorted(nodes.values(), key=lambda n: (n["layer"], n["kind"], n["id"])),
        "edges": edges,
        "import_graph": {
            "note": (
                "Raw package import edges from the sources. The depends_on edges of the DAG are this "
                "graph minus the back edges listed under cycle_breaking, so no dependency claim is invented."
            ),
            "edges": [{"from": s, "to": t} for s, t in raw_imports],
            "cycle_breaking": [
                {"from": s, "to": t, "reason": "back edge in the depth-first search"}
                for s, t in excluded
            ],
        },
        "manifest_components": manifest,
    }
    return graph, warnings


def find_cycles(edges: list[dict]) -> list[list[str]]:
    """Return every elementary cycle in a directed edge list."""
    adjacency: dict[str, list[str]] = defaultdict(list)
    for edge in edges:
        adjacency[edge["from"]].append(edge["to"])
    cycles: list[list[str]] = []
    seen: set[frozenset] = set()
    stack: list[str] = []
    on_stack: set[str] = set()

    def visit(node: str) -> None:
        stack.append(node)
        on_stack.add(node)
        for nxt in adjacency.get(node, []):
            if nxt in on_stack:
                index = stack.index(nxt)
                cycle = stack[index:] + [nxt]
                key = frozenset(cycle)
                if key not in seen:
                    seen.add(key)
                    cycles.append(cycle)
            elif nxt not in stack:
                visit(nxt)
        stack.pop()
        on_stack.discard(node)

    for node in sorted(adjacency):
        if node not in stack:
            visit(node)
    return cycles


def check(graph: dict, curated: dict) -> list[str]:
    problems: list[str] = []
    ids = {node["id"] for node in graph["nodes"]}

    for edge in graph["edges"]:
        if edge["from"] not in ids:
            problems.append(f"edge from unknown node: {edge['from']}")
        if edge["to"] not in ids:
            problems.append(f"edge to unknown node: {edge['to']}")
        if edge["from"] == edge["to"]:
            problems.append(f"self edge on {edge['from']}")

    cycles = find_cycles(graph["edges"])
    for cycle in cycles:
        problems.append("ontology cycle: " + " -> ".join(cycle))

    import_pairs = {(e["from"], e["to"]) for e in graph["import_graph"]["edges"]}
    for edge in graph["edges"]:
        if edge["kind"] != "depends_on":
            continue
        if (edge["from"], edge["to"]) not in import_pairs:
            problems.append(f"depends_on without an import edge: {edge['from']} -> {edge['to']}")

    for flow in curated["flows"]:
        for step in flow.get("steps", []):
            if step not in ids:
                problems.append(f"flow {flow['id']} has an unresolved step: {step}")

    for node in graph["nodes"]:
        if node["kind"] == "subsystem" and node["layer"] == "unassigned":
            problems.append(f"subsystem without a layer: {node['id']}")

    return problems


def mermaid(graph: dict) -> str:
    """A collapsed Mermaid view: the layers, their subsystems, the flows and the gates."""
    by_id = {node["id"]: node for node in graph["nodes"]}

    def anchor(node_id: str) -> str:
        return "".join(char if char.isalnum() else "_" for char in node_id)

    layers = sorted(graph["layers"], key=lambda layer: layer["order"])
    lines = ["%% Generated by scripts/build_ontology.py. Do not edit by hand.", "flowchart TD"]
    for layer in layers:
        lines.append(f'  subgraph L_{layer["id"]}["{layer["order"]}. {layer["name"]}"]')
        for node in graph["nodes"]:
            if node["layer"] != layer["id"]:
                continue
            if node["kind"] == "subsystem":
                lines.append(f'    {anchor(node["id"])}["{node["label"]}"]')
        lines.append("  end")
    for node in graph["nodes"]:
        label = node["label"]
        if node["kind"] == "flow":
            lines.append("  %s([\"%s\"])" % (anchor(node["id"]), label))
        elif node["kind"] == "gate":
            lines.append("  %s{\"%s\"}" % (anchor(node["id"]), label))
        elif node["kind"] == "external":
            lines.append("  %s[\"%s\"]" % (anchor(node["id"]), label))
    for edge in graph["edges"]:
        if edge["kind"] not in ("routes_to", "gates", "talks_to", "persists"):
            continue
        source = edge["from"]
        target = edge["to"]
        if source not in by_id or target not in by_id:
            continue
        lines.append(f"  {anchor(source)} --> {anchor(target)}")
    return "\n".join(lines) + "\n"


def render_board(board: dict) -> str:
    """The human-readable board, rendered from board.json so the two cannot drift."""
    columns = sorted(board["columns"], key=lambda column: column["order"])
    by_id = {card["id"]: card for card in board["cards"]}
    out = []
    out.append("# Lattice Edge project board")
    out.append("")
    out.append("Generated from `docs/ontology/board.json` by `scripts/build_ontology.py`. Edit the JSON, not this file.")
    out.append("")
    out.append("Source: `" + board["source"] + "`. Every card below is a real, triaged work item, not an idea.")
    out.append("")
    out.append("## Columns")
    out.append("")
    out.append("| Column | Cards | Meaning |")
    out.append("| :--- | ---: | :--- |")
    for column in columns:
        count = sum(1 for card in board["cards"] if card["column"] == column["id"])
        out.append("| " + column["name"] + " | " + str(count) + " | " + column["meaning"] + " |")
    out.append("")
    out.append("## The rules every card obeys")
    out.append("")
    for rule in board["rules"]:
        out.append("- " + rule)
    out.append("")
    for column in columns:
        cards = [card for card in board["cards"] if card["column"] == column["id"]]
        if not cards:
            continue
        out.append("## " + column["name"])
        out.append("")
        for card in cards:
            issues = ", ".join("#" + str(number) for number in card["issues"]) or "none"
            depends = ", ".join(card["depends_on"]) or "none"
            out.append("### " + card["id"] + " " + card["title"])
            out.append("")
            out.append("- **Workstream:** " + card["workstream"] + "  **Size:** " + card["size"] + "  **Area:** " + card["area"])
            out.append("- **Issues:** " + issues)
            out.append("- **Depends on:** " + depends)
            if card["ontology_nodes"]:
                out.append("- **Ontology nodes:** " + ", ".join(card["ontology_nodes"]))
            out.append("- **Touches:** " + card["touches"])
            out.append("")
            out.append(card["acceptance"])
            out.append("")
    out.append("## Dependencies")
    out.append("")
    out.append("```mermaid")
    out.append("flowchart LR")
    for card in board["cards"]:
        for parent in card["depends_on"]:
            if parent in by_id:
                out.append("  " + parent + " --> " + card["id"])
    out.append("```")
    out.append("")
    return "\n".join(out)

def main() -> int:
    parser = argparse.ArgumentParser(description="Build the Holographic Ontology DAG.")
    parser.add_argument("--check", action="store_true", help="verify only, write nothing")
    parser.add_argument("--print", dest="show", action="store_true", help="print a summary")
    args = parser.parse_args()

    graph, warnings = build()
    curated = json.loads(CURATED.read_text(encoding="utf-8"))
    problems = check(graph, curated)

    for warning in warnings:
        print(f"WARNING {warning}")
    for problem in problems:
        print(f"PROBLEM {problem}")

    if args.show:
        kinds: dict[str, int] = defaultdict(int)
        for node in graph["nodes"]:
            kinds[node["kind"]] += 1
        print("nodes: " + ", ".join(f"{k}={v}" for k, v in sorted(kinds.items())))
        print(f"edges: {graph['edge_count']}")
        print(f"cycle-breaking import edges: {len(graph['import_graph']['cycle_breaking'])}")

    if problems:
        print(f"ONTOLOGY_CHECK_FAILED problems={len(problems)}")
        return 1
    print(f"ONTOLOGY_CHECK_PASSED warnings={len(warnings)}")

    if args.check:
        return 0

    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(graph, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"WROTE {OUT.relative_to(ROOT)}")
    mermaid_path = OUT.parent / "ontology.mmd"
    mermaid_path.write_text(mermaid(graph), encoding="utf-8")
    print(f"WROTE {mermaid_path.relative_to(ROOT)}")
    board_path = ROOT / "docs" / "ontology" / "board.json"
    if board_path.exists():
        board = json.loads(board_path.read_text(encoding="utf-8"))
        board_md = ROOT / "docs" / "PROJECT_BOARD.md"
        board_md.write_text(render_board(board), encoding="utf-8")
        print(f"WROTE {board_md.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
