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
  6. The committed artifact is exactly what this script produces now, so a
     stale or hand-edited artifact cannot pass.
  7. Every number the ontology README states matches the artifact.
  8. The committed diagram and the committed board match what is written now.
  9. The README, the plan and the board name the same commit, and that commit
     is in this branch's own history.
 10. Every number the README writes about the import graph matches the
     artifact, so a number written in prose cannot drift either.
 11. The README's external-systems table lists exactly the externals the
     artifact has, so a renamed or dropped system cannot hide in one of them.
   12. Every node id the README quotes is an id the artifact has.
  13. The research ONTOLOGY.md catalog matches its ontology.json.
  14. The plan's triage counts match its table, and the board reconciliation
     matches both source files.
  15. The assistant route contract matches its example and is named in this
     README.

The raw import graph is emitted alongside the DAG under "import_graph". Its
cycles are real technical debt in this repository. The generator breaks them
with one rule that does not depend on the order of the traversal: inside a
strongly connected component the canonical order of the package ids decides
which direction is kept. Each broken edge is reported with the import lines
that close it; they never enter the DAG itself.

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
import subprocess
import sys
from collections import Counter, defaultdict

import research_ontology
import verify_assistant_route

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "docs" / "ontology" / "ontology.json"
CURATED = ROOT / "docs" / "ontology" / "curated.json"
README = ROOT / "docs" / "ontology" / "README.md"
DIAGRAM = ROOT / "docs" / "ontology" / "ontology.mmd"
BOARD = ROOT / "docs" / "ontology" / "board.json"
BOARD_MD = ROOT / "docs" / "PROJECT_BOARD.md"
PLAN = ROOT / "docs" / "IMPLEMENTATION_PLAN.md"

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
IMPORT_LINE_RE = re.compile(r"^import\s+" + re.escape(PACKAGE_PREFIX) + r"\.([A-Za-z0-9_.]+)")
CONST_RE = re.compile(r"^\s*(?:internal\s+|private\s+)?const\s+val\s+([A-Za-z0-9_]+)\s*=\s*\"([^\"]*)\"")
MANIFEST_COMPONENT_RE = re.compile(
    r"<(activity|service|receiver|provider)\b[^>]*?android:name\s*=\s*\"([^\"]+)\"", re.S
)

# One stored preference surface per name, not per file: two surfaces can live in one file.
SHARED_PREFS_RE = re.compile(
    r"(\w+)\s*=\s*[^=\n]*?getSharedPreferences\(\s*(?:\"([^\"]+)\"|([A-Za-z_][A-Za-z0-9_]*))"
)
DATASTORE_RE = re.compile(r"(\w+)\s+by\s+preferencesDataStore\(\s*name\s*=\s*\"([^\"]+)\"")
DATASTORE_FACTORY_RE = re.compile(
    r"(\w+)\s*=\s*[^=\n]*?PreferenceDataStoreFactory\.create\(\s*produceFile\s*=\s*\{\s*\"([^\"]+)\""
)
PREFS_CALL_ARG_RE = re.compile(
    r"\.(?:getString|getBoolean|getInt|getLong|getFloat|getStringSet|putString|putBoolean|"
    r"putInt|putLong|putFloat|putStringSet)\(\s*(?:\"([A-Za-z0-9_]+)\"|([A-Za-z_][A-Za-z0-9_]*))"
)
DATASTORE_KEY_RE = re.compile(r"\b(?:string|boolean|int|long|float|stringSet)PreferencesKey\(\s*\"([A-Za-z0-9_]+)\"")
SHA_RE = re.compile(r"\b([0-9a-f]{7,40})\b")
TRIAGE_ROW_RE = re.compile(
    r"^\|\s*#(\d+)\s+([^|]+?)\s*\|\s*`?(SHIPPED|PARTIAL|OPEN|STALE)`?\s*\|", re.M
)
PLAN_COUNTS_RE = re.compile(
    r"Counts:\s*(\d+)\s+issue rows;\s*(\d+)\s+shipped,\s*(\d+)\s+partial,\s*(\d+)\s+open,\s*(\d+)\s+stale", re.I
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

    consts: dict[str, str] = {}
    for _, line in lines:
        cmatch = CONST_RE.match(line)
        if cmatch:
            consts[cmatch.group(1)] = cmatch.group(2)

    imports = []
    for number, line in lines:
        stripped = line.strip()
        if not stripped.startswith("import "):
            continue
        match = IMPORT_LINE_RE.match(stripped)
        if not match:
            continue
        fqn = match.group(1)
        parts = fqn.split(".")
        imports.append({
            "fqn": fqn,
            "package": ".".join(parts[:-1]),
            "symbol": parts[-1],
            "line": number,
        })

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

    # Preference surfaces: the stored name decides the surface, not the file.
    shared_vars: dict[str, str] = {}
    for match in SHARED_PREFS_RE.finditer(text):
        literal, named = match.group(2), match.group(3)
        surface = literal if literal else consts.get(named, named)
        shared_vars[match.group(1)] = surface
    store_vars: dict[str, str] = {}
    for match in DATASTORE_RE.finditer(text):
        store_vars[match.group(1)] = match.group(2)
    for match in DATASTORE_FACTORY_RE.finditer(text):
        store_vars[match.group(1)] = match.group(2).rsplit(".", 1)[0]

    # A call site may be chained (edit().putBoolean(..).putLong(..)), so the owner of a call is
    # the nearest known preference variable before it, not the text right in front of it.
    keys_by_surface: dict[str, set[str]] = defaultdict(set)
    owner_re = None
    if shared_vars:
        owner_re = re.compile(r"\b(" + "|".join(re.escape(name) for name in sorted(shared_vars)) + r")\s*\.")
    if owner_re is not None:
        names = "|".join(re.escape(name) for name in sorted(shared_vars))
        direct_re = re.compile(r"\b(" + names + r")\s*$")
        for match in PREFS_CALL_ARG_RE.finditer(text):
            prefix = text[: match.start()]
            # The call may sit straight on the variable (cloudPrefs.getBoolean) or behind a chain.
            direct = direct_re.search(prefix)
            if direct:
                owner = direct.group(1)
            else:
                owners = list(owner_re.finditer(prefix))
                if not owners:
                    continue
                owner = owners[-1].group(1)
            surface = shared_vars[owner]
            literal, named = match.group(1), match.group(2)
            if literal:
                keys_by_surface[surface].add(literal)
            elif named and named in consts:
                keys_by_surface[surface].add(consts[named])
    for match in DATASTORE_KEY_RE.finditer(text):
        for surface in set(store_vars.values()):
            keys_by_surface[surface].add(match.group(1))

    surfaces = set(shared_vars.values()) | set(store_vars.values())
    prefs = [{"surface": surface, "keys": sorted(keys_by_surface.get(surface, set()))} for surface in sorted(surfaces)]

    return {
        "module": module,
        "package": package,
        "path": rel,
        "imports": imports,
        "decls": decls,
        "entities": entities,
        "daos": daos,
        "prefs": prefs,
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


def strongly_connected_components(edges: list[tuple[str, str]]) -> list[list[str]]:
    """Tarjan, so a cycle is a cycle whatever order the edges come in."""
    adjacency: dict[str, list[str]] = defaultdict(list)
    for source, target in edges:
        adjacency[source].append(target)
    counter = [0]
    index: dict[str, int] = {}
    low: dict[str, int] = {}
    stack: list[str] = []
    on_stack: set[str] = set()
    components: list[list[str]] = []

    def connect(node: str) -> None:
        index[node] = low[node] = counter[0]
        counter[0] += 1
        stack.append(node)
        on_stack.add(node)
        for nxt in sorted(adjacency.get(node, [])):
            if nxt not in index:
                connect(nxt)
                low[node] = min(low[node], low[nxt])
            elif nxt in on_stack:
                low[node] = min(low[node], index[nxt])
        if low[node] == index[node]:
            component = []
            while True:
                item = stack.pop()
                on_stack.discard(item)
                component.append(item)
                if item == node:
                    break
            components.append(sorted(component))

    for node in sorted(adjacency):
        if node not in index:
            connect(node)
    return components


def break_cycles(edges: dict[tuple[str, str], list[str]]) -> tuple[dict, dict]:
    """Split the import edges into kept and broken.

    Inside a strongly connected component the canonical order of the package ids
    decides which direction is kept: only the edges that go forward in that order
    stay. The rule does not depend on the order of the traversal, so the artifact
    is the same on every machine.
    """
    components = strongly_connected_components(list(edges.keys()))
    component_of: dict[str, int] = {}
    order_in_component: dict[str, int] = {}
    for number, component in enumerate(components):
        for position, node in enumerate(component):
            component_of[node] = number
            order_in_component[node] = position
    kept: dict[tuple[str, str], list[str]] = {}
    broken: dict[tuple[str, str], list[str]] = {}
    for (source, target), lines in edges.items():
        same_component = (
            component_of.get(source) is not None
            and component_of.get(source) == component_of.get(target)
        )
        if same_component and order_in_component[target] <= order_in_component[source]:
            broken[(source, target)] = lines
        else:
            kept[(source, target)] = lines
    return kept, broken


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
            if node_id.startswith("prefs:"):
                merged["keys"] = sorted(set(merged.get("keys", [])) | set(fields.get("keys", [])))
                merged["files"] = sorted(set(merged.get("files", [])) | set(fields.get("files", [])))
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
        for surface in entry["prefs"]:
            # The curated half names the keys a surface writes by name, which a scan cannot see.
            overlay = curated.get("preferences", {}).get(surface["surface"], {})
            add_node(
                f"prefs:{module}:{package or 'root'}:{surface['surface']}",
                kind="preferences",
                layer=host_layer,
                module=module,
                package=package or "root",
                label=surface["surface"],
                surface=surface["surface"],
                files=[surface["surface"]],
                keys=sorted(set(surface["keys"]) | set(overlay.get("keys", []))),
                note=overlay.get("note", ""),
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
    declared: dict[str, set[tuple[str, str]]] = defaultdict(set)
    package_modules: dict[str, set[str]] = defaultdict(set)
    for entry in files:
        package_modules[entry["package"]].add(entry["module"])
        for decl in entry["decls"]:
            declared[decl["name"]].add((entry["module"], entry["package"]))

    def resolve_import(source_module: str, imp: dict) -> tuple[str, str] | None:
        """The module that declares the imported symbol, not the module that writes the import."""
        symbol = imp["symbol"]
        package = imp["package"]
        exact = {where for where in declared.get(symbol, set()) if where[1] == package}
        if len(exact) == 1:
            return next(iter(exact))
        if len(exact) > 1:
            own = [where for where in exact if where[0] == source_module]
            return own[0] if own else sorted(exact)[0]
        candidates = declared.get(symbol, set())
        if len(candidates) == 1:
            return next(iter(candidates))
        if source_module in package_modules.get(package, set()):
            return (source_module, package)
        parts = package.split(".")
        for size in range(len(parts) - 1, 0, -1):
            prefix = ".".join(parts[:size])
            modules = package_modules.get(prefix, set())
            if len(modules) == 1:
                return (next(iter(modules)), prefix)
            if source_module in modules:
                return (source_module, prefix)
        return None

    raw_imports: dict[tuple[str, str], list[str]] = defaultdict(list)
    for entry in files:
        source = package_id(entry["module"], entry["package"])
        for imp in entry["imports"]:
            resolved = resolve_import(entry["module"], imp)
            if resolved is None:
                continue
            target = package_id(resolved[0], resolved[1])
            if target == source:
                continue
            raw_imports[(source, target)].append(f"{entry['path']}:{imp['line']} -> {PACKAGE_PREFIX}.{imp['fqn']}")

    kept, broken = break_cycles(raw_imports)
    for source, target in sorted(kept):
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

    layer_stats: dict[str, dict] = {layer["id"]: {"subsystems": 0, "files": 0, "lines": 0} for layer in curated["layers"]}
    for node in nodes.values():
        if node["kind"] != "subsystem":
            continue
        stats = layer_stats.setdefault(node["layer"], {"subsystems": 0, "files": 0, "lines": 0})
        stats["subsystems"] += 1
        stats["files"] += node["file_count"]
        stats["lines"] += node["line_count"]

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
        "layer_stats": layer_stats,
        "node_count": len(nodes),
        "edge_count": len(edges),
        "nodes": sorted(nodes.values(), key=lambda n: (n["layer"], n["kind"], n["id"])),
        "edges": edges,
        "import_graph": {
            "note": (
                "Raw package import edges from the sources. An import is resolved to the module that "
                "declares the imported symbol, not to the module that writes the import line. The "
                "depends_on edges of the DAG are this graph minus the back edges listed under "
                "cycle_breaking, so no dependency claim is invented."
            ),
            "edges": [
                {"from": s, "to": t, "import_count": len(raw_imports[(s, t)])}
                for s, t in sorted(raw_imports)
            ],
            "cycle_breaking": [
                {
                    "from": s,
                    "to": t,
                    "reason": "back edge in the canonical package order",
                    "imports": sorted(lines),
                }
                for (s, t), lines in sorted(broken.items())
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

    for cycle in find_cycles(graph["edges"]):
        problems.append("ontology cycle: " + " -> ".join(cycle))

    import_pairs = {(edge["from"], edge["to"]) for edge in graph["import_graph"]["edges"]}
    for edge in graph["edges"]:
        if edge["kind"] != "depends_on":
            continue
        if (edge["from"], edge["to"]) not in import_pairs:
            problems.append(f"depends_on without an import edge: {edge['from']} -> {edge['to']}")

    for flow in curated["flows"]:
        for step in flow.get("steps", []):
            if step not in ids:
                problems.append(f"flow {flow['id']} has an unresolved step: {step}")
        entry = flow.get("entry") or {}
        if entry.get("file") and entry.get("line"):
            path = ROOT / entry["file"]
            if not path.is_file():
                problems.append(f"flow {flow['id']} names a file that is not there: {entry['file']}")
            else:
                lines = path.read_text(encoding="utf-8").splitlines()
                number = int(entry["line"])
                if number > len(lines) or not lines[number - 1].strip():
                    problems.append(f"flow {flow['id']} entry point moved: {entry['file']}:{number}")
                else:
                    # The entry must still hold the symbol it names, so a moved function is caught.
                    symbol = entry.get("symbol")
                    if symbol and symbol not in lines[number - 1]:
                        problems.append(f"flow {flow['id']} entry point moved: {entry['file']}:{number} does not hold {symbol}")

    for node in graph["nodes"]:
        if node["kind"] == "subsystem" and node["layer"] == "unassigned":
            problems.append(f"subsystem without a layer: {node['id']}")

    return problems


def readme_problems(graph: dict) -> list[str]:
    """Every number the README states must match the artifact."""
    problems: list[str] = []
    if not README.exists():
        return ["the ontology README is missing"]
    text = README.read_text(encoding="utf-8")

    for kind, count in sorted(Counter(node["kind"] for node in graph["nodes"]).items()):
        match = re.search(r"\|\s*`" + re.escape(kind) + r"`\s*\|\s*(\d+)\s*\|", text)
        if match and int(match.group(1)) != count:
            problems.append(f"the README says {kind}={match.group(1)}, the artifact has {count}")

    for kind, count in sorted(Counter(edge["kind"] for edge in graph["edges"]).items()):
        match = re.search(r"\|\s*`" + re.escape(kind) + r"`\s*\|\s*(\d+)\s*\|", text)
        if match and int(match.group(1)) != count:
            problems.append(f"the README says {kind}={match.group(1)}, the artifact has {count}")

    by_name = {layer["name"]: layer["id"] for layer in graph["layers"]}
    for row in re.finditer(r"^\|\s*\d+\s*\|\s*([^|]+?)\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|", text, re.M):
        name = row.group(1).strip()
        layer = by_name.get(name)
        if layer is None:
            continue
        stats = graph.get("layer_stats", {}).get(layer, {})
        for label, value in (("subsystems", row.group(2)), ("files", row.group(3)), ("lines", row.group(4))):
            if label in stats and int(value) != stats[label]:
                problems.append(f"the README says {name} {label}={value}, the artifact has {stats[label]}")

    surfaces = {node["label"]: len(node.get("keys", [])) for node in graph["nodes"] if node["kind"] == "preferences"}
    for row in re.finditer(r"^\|\s*`([A-Za-z0-9_]+)`\s*\|\s*`[^`]+`\s*\|\s*(\d+)\s*\|", text, re.M):
        surface, count = row.group(1), int(row.group(2))
        if surface in surfaces and surfaces[surface] != count:
            problems.append(f"the README says {surface} holds {count} keys, the artifact has {surfaces[surface]}")

    # The gate and flow tables quote a file and a line; both must match the artifact. A row
    # that names something the artifact does not have, or that does not say where it is, is a
    # hole in the doc, so those are reported too.
    by_label = {node["label"]: node for node in graph["nodes"]}
    by_name: dict[str, dict] = {}
    for node in graph["nodes"]:
        for key in ("gate_name", "name"):
            value = node.get(key)
            if value and value not in by_name:
                by_name[value] = node

    def section_rows(heading: str) -> list[list[str]]:
        """The rows of the table under one heading, as lists of cells."""
        start = text.find(heading)
        if start < 0:
            return []
        rest = text[start + len(heading):]
        end = rest.find("\n## ")
        body = rest if end < 0 else rest[:end]
        rows: list[list[str]] = []
        for line in body.splitlines():
            line = line.strip()
            if not line.startswith("|"):
                continue
            cells = [cell.strip() for cell in line.strip("|").split("|")]
            if not cells or cells[0].startswith(":") or cells[0] in ("Gate", "Flow"):
                continue
            rows.append(cells)
        return rows

    for heading, kind in (("## The gates", "gate"), ("## The runtime flows", "flow")):
        rows = section_rows(heading)
        if not rows:
            problems.append(f"the README has no table under {heading}")
            continue
        listed: set[str] = set()
        for cells in rows:
            label = cells[0].strip("`").strip()
            node = by_label.get(label) or by_name.get(label)
            if node is None:
                problems.append(f"the README names {label}, which the artifact does not have")
                continue
            if node["kind"] != kind:
                problems.append(f"the README puts {label} in the {kind} table, but it is a {node['kind']}")
                continue
            listed.add(label)
            where = cells[1].strip("`").strip() if len(cells) > 1 else ""
            match = re.match(r"^(.*):(\d+)$", where)
            if not match:
                problems.append(f"the README does not say where {label} is")
                continue
            file_name, number = match.group(1), int(match.group(2))
            if kind == "gate":
                expected_file, expected_line = node.get("file"), node.get("line")
            else:
                entry = node.get("entry") or {}
                expected_file, expected_line = entry.get("file"), entry.get("line")
            if expected_line is None:
                continue
            if number != expected_line:
                problems.append(f"the README puts {label} at line {number}, the artifact has {expected_line}")
            if expected_file and not file_name.endswith(expected_file.split("/")[-1]):
                problems.append(f"the README puts {label} in {file_name}, the artifact has {expected_file}")
        for node in graph["nodes"]:
            if node["kind"] != kind:
                continue
            names = {node["label"], node.get("gate_name"), node.get("name")}
            if not (names & listed):
                problems.append(f"the README does not list the {kind} {node['label']}")

    match = re.search(r"\*\*(\d+) edges that close a cycle\*\*", text)
    if match:
        broken = len(graph["import_graph"]["cycle_breaking"])
        if int(match.group(1)) != broken:
            problems.append(f"the README says {match.group(1)} edges close a cycle, the artifact has {broken}")

    return problems


def commit_is_in_history(sha: str) -> bool:
    """True when the commit exists and is an ancestor of HEAD.

    A shallow clone cannot answer the question, and a missing git cannot either.
    Neither is proof that the named commit is wrong, so neither is reported.
    """
    try:
        done = subprocess.run(
            ["git", "merge-base", "--is-ancestor", sha, "HEAD"],
            cwd=ROOT, capture_output=True, text=True,
        )
    except OSError:
        return True
    if done.returncode == 0:
        return True
    stderr = (done.stderr or "").lower()
    if "shallow" in stderr or "not a git repository" in stderr:
        return True
    return False


def scope_problems() -> list[str]:
    """The three documents must name the same commit, and it must be real history.

    The README, the plan and the board each say which commit the snapshot was
    taken from. When they disagree, one of them describes a different codebase
    than the other two, and the reader cannot tell which one is right.
    """
    problems: list[str] = []

    def scope_line(path: pathlib.Path, prefix: str) -> str:
        if not path.exists():
            return ""
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.startswith(prefix):
                return line
        return ""

    board_source = ""
    if BOARD.exists():
        board_source = json.loads(BOARD.read_text(encoding="utf-8")).get("source", "")

    named = {
        "README": scope_line(README, "- **Scope:**"),
        "plan": scope_line(PLAN, "Scope:"),
        "board": board_source,
    }
    shas: dict[str, str] = {}
    for name, text in named.items():
        match = SHA_RE.search(text)
        if not match:
            problems.append(f"the {name} does not name the commit the snapshot was taken from")
            continue
        shas[name] = match.group(1)
    if len(shas) == len(named) and len(set(shas.values())) > 1:
        stated = ", ".join(f"the {name} says {sha}" for name, sha in sorted(shas.items()))
        problems.append("the scope commit differs between the documents: " + stated)
    for name, sha in sorted(shas.items()):
        if not commit_is_in_history(sha):
            problems.append(f"the {name} names commit {sha}, which is not in this branch's history")
    return problems


def plan_triage() -> tuple[list[dict], list[str]]:
    """The issue rows in the plan, and the counts the plan states for them."""
    problems: list[str] = []
    if not PLAN.exists():
        return [], ["the plan is missing"]
    text = PLAN.read_text(encoding="utf-8")
    rows: list[dict] = []
    seen: set[int] = set()
    for match in TRIAGE_ROW_RE.finditer(text):
        issue = int(match.group(1))
        if issue in seen:
            problems.append(f"the plan triages #{issue} more than once")
            continue
        seen.add(issue)
        rows.append({"issue": issue, "title": match.group(2).strip(), "verdict": match.group(3)})
    if not rows:
        return [], ["the plan has no triage rows"]

    counts = Counter(row["verdict"] for row in rows)
    stated = PLAN_COUNTS_RE.search(text)
    if stated is None:
        problems.append("the plan does not state its triage counts")
    else:
        expected = {
            "ROWS": int(stated.group(1)),
            "SHIPPED": int(stated.group(2)),
            "PARTIAL": int(stated.group(3)),
            "OPEN": int(stated.group(4)),
            "STALE": int(stated.group(5)),
        }
        if expected["ROWS"] != len(rows):
            problems.append(f"the plan says {expected['ROWS']} issue rows, its triage table has {len(rows)}")
        for verdict in ("SHIPPED", "PARTIAL", "OPEN", "STALE"):
            if counts.get(verdict, 0) != expected[verdict]:
                problems.append(
                    f"the plan says {expected[verdict]} {verdict.lower()}, its triage table has {counts.get(verdict, 0)}"
                )
    return rows, problems


def board_reconciliation(board: dict, rows: list[dict]) -> dict:
    """The card and issue totals, each from its own source file."""
    plan = {row["issue"]: row for row in rows}
    by_issue: dict[int, list[str]] = defaultdict(list)
    slots = 0
    no_issue: list[str] = []
    for card in board["cards"]:
        issues = card.get("issues", [])
        if not issues:
            no_issue.append(card["id"])
        for issue in issues:
            by_issue[issue].append(card["id"])
            slots += 1
    verdicts = Counter(row["verdict"] for row in rows)
    columns = sorted(board["columns"], key=lambda column: column["order"])
    column_counts = Counter(card["column"] for card in board["cards"])
    return {
        "cards": len(board["cards"]),
        "slots": slots,
        "unique": len(by_issue),
        "plan": len(rows),
        "covered": sum(1 for issue in plan if issue in by_issue),
        "plan_only": sorted(issue for issue in plan if issue not in by_issue),
        "board_only": sorted(issue for issue in by_issue if issue not in plan),
        "no_issue": no_issue,
        "two": sorted(issue for issue, cards in by_issue.items() if len(cards) > 1),
        "verdicts": verdicts,
        "open_total": verdicts.get("PARTIAL", 0) + verdicts.get("OPEN", 0),
        "columns": [(column["name"], column_counts[column["id"]]) for column in columns if column_counts[column["id"]]],
    }


def board_count_problems(board: dict, rows: list[dict]) -> list[str]:
    """The board's cards and issues must line up with the plan's triage rows."""
    problems: list[str] = []
    valid_columns = {column["id"] for column in board["columns"]}
    card_ids: set[str] = set()
    for card in board["cards"]:
        card_id = card["id"]
        if card_id in card_ids:
            problems.append(f"the board has more than one card {card_id}")
        card_ids.add(card_id)
        if card["column"] not in valid_columns:
            problems.append(f"the board card {card_id} uses column {card['column']}, which the board does not define")
    for card in board["cards"]:
        for parent in card.get("depends_on", []):
            if parent not in card_ids:
                problems.append(f"the board card {card['id']} depends on {parent}, which is not a card")

    plan = {row["issue"]: row for row in rows}
    by_issue: dict[int, list[str]] = defaultdict(list)
    for card in board["cards"]:
        for issue in card.get("issues", []):
            by_issue[issue].append(card["id"])
    for issue in sorted(set(by_issue) - set(plan)):
        problems.append(f"the board cites #{issue}, which the plan does not triage")
    for card in board["cards"]:
        if card["column"] != "done":
            continue
        for issue in card.get("issues", []):
            verdict = plan.get(issue, {}).get("verdict")
            if verdict != "SHIPPED":
                problems.append(f"the board puts #{issue} in Done, but the plan says {verdict or 'missing'}")
    shipped = {issue for issue, row in plan.items() if row["verdict"] == "SHIPPED"}
    for issue in sorted(shipped):
        if issue not in by_issue:
            problems.append(f"the plan says #{issue} shipped, but no card references it")
    k32 = next((card for card in board["cards"] if card["id"] == "K32"), None)
    if k32 is None:
        problems.append("the board has no K32 card for the shipped issues")
    elif set(k32.get("issues", [])) != shipped:
        problems.append("K32 does not carry exactly the plan's shipped issues")
    return problems


def count_reconciliation_lines(board: dict) -> list[str]:
    """A generated bridge between the card count and the plan's issue count."""
    rows, _ = plan_triage()
    rec = board_reconciliation(board, rows)
    verdicts = rec["verdicts"]
    plan_only = ", ".join("#" + str(issue) for issue in rec["plan_only"]) or "none"
    no_issue = ", ".join(rec["no_issue"]) or "none"
    two = ", ".join("#" + str(issue) for issue in rec["two"]) or "none"
    column_detail = ", ".join(f"{count} {name}" for name, count in rec["columns"]) or "none"
    out = [
        "## Count reconciliation",
        "",
        "The card totals come from `board.json`. The issue totals come from the triage table in "
        "`docs/IMPLEMENTATION_PLAN.md`. They measure different units, so both are shown.",
        "",
        "| Measure | Value | Detail |",
        "| :--- | ---: | :--- |",
        f"| Cards | {rec['cards']} | {column_detail} |",
        f"| Issue references on cards | {rec['slots']} | includes the shipped issues on K32 |",
        f"| Unique issues on cards | {rec['unique']} | board-only issues: {', '.join('#' + str(i) for i in rec['board_only']) or 'none'} |",
        f"| Plan triage issues | {rec['plan']} | issue rows in the plan, not cards |",
        f"| Plan verdicts | {verdicts.get('SHIPPED', 0)} / {verdicts.get('PARTIAL', 0)} / {verdicts.get('OPEN', 0)} / {verdicts.get('STALE', 0)} | shipped / partial / open / stale |",
        f"| Open issues (partial + open) | {rec['open_total']} | the plan's open total |",
        f"| Plan-only issues | {len(rec['plan_only'])} | {plan_only} |",
        f"| Cards with no issue | {len(rec['no_issue'])} | {no_issue} |",
        f"| Issues with two cards | {len(rec['two'])} | {two} |",
        "",
        f"The cards cover {rec['covered']} of {rec['plan']} plan issues. "
        f"Plan-only: {plan_only}. Cards without an issue: {no_issue}. "
        f"Issues with two cards: {two}.",
        "",
    ]
    return out


def prose_problems(graph: dict) -> list[str]:
    """The numbers the README writes in prose must match the artifact.

    A number spelled in words cannot be checked, so these are written in digits
    and each one is held to the graph here.
    """
    problems: list[str] = []
    if not README.exists():
        return ["the ontology README is missing"]
    text = README.read_text(encoding="utf-8")

    subsystems = [node for node in graph["nodes"] if node["kind"] == "subsystem"]
    app_packages = {node["package"] for node in subsystems if node["module"] == "app"}
    core_packages = {node["package"] for node in subsystems if node["module"] == "core"}

    import_edges = [(edge["from"], edge["to"]) for edge in graph["import_graph"]["edges"]]
    components = strongly_connected_components(import_edges)
    app_cycle = max(
        (len([n for n in component if n.startswith("pkg:app")]) for component in components if len(component) > 1),
        default=0,
    )
    core_cycle = max(
        (len([n for n in component if n.startswith("pkg:core")]) for component in components if len(component) > 1),
        default=0,
    )
    root_out = sum(1 for source, _ in import_edges if source == "pkg:app:root")
    root_in = sum(1 for _, target in import_edges if target == "pkg:app:root")
    cycles = find_cycles([{"from": source, "to": target} for source, target in import_edges])
    widget = ("pkg:app:data", "pkg:app:widget")
    through_widget = sum(1 for cycle in cycles if widget in list(zip(cycle, cycle[1:])))

    claims = [
        (r"(\d+) of the (\d+) app packages sit in one strongly connected component",
         (app_cycle, len(app_packages)), "the app packages in one cycle"),
        (r"(\d+) core packages sit in one strongly connected component",
         (core_cycle,), "the core packages in one cycle"),
        (r"(\d+) package names exist in both modules",
         (len(app_packages & core_packages),), "the package names in both modules"),
        (r"it imports (\d+) packages and (\d+) packages import it back",
         (root_out, root_in), "the app.root imports"),
        (r"in (\d+) of the (\d+) elementary cycles",
         (through_widget, len(cycles)), "the cycles through app.data to app.widget"),
    ]
    for pattern, expected, label in claims:
        match = re.search(pattern, text)
        if not match:
            problems.append(f"the README does not say {label}")
            continue
        stated = tuple(int(group) for group in match.groups())
        if stated != expected:
            problems.append(f"the README says {label} {stated}, the artifact has {expected}")
    return problems

def external_table_problems(graph: dict) -> list[str]:
    """The external-systems table must list exactly the externals the artifact has.

    A renamed or dropped external would otherwise sit in the table and in the graph
    under two different names, and a reader would not know which one to trust.
    """
    problems: list[str] = []
    if not README.exists():
        return ["the ontology README is missing"]
    text = README.read_text(encoding="utf-8")
    labels = {node["label"] for node in graph["nodes"] if node["kind"] == "external"}
    section = ""
    if "## The external systems" in text:
        section = text.split("## The external systems", 1)[1].split("\n## ", 1)[0]
    listed: list[str] = []
    for line in section.splitlines():
        line = line.strip()
        if not line.startswith("|"):
            continue
        cells = [cell.strip() for cell in line.strip("|").split("|")]
        if len(cells) != 4:
            continue
        name = cells[0].strip("`")
        if name == "System" or not name or set(name) <= set("-: "):
            continue
        listed.append(name)
    for name in sorted(labels - set(listed)):
        problems.append(f"the README does not list the external {name}")
    for name in sorted(set(listed) - labels):
        problems.append(f"the README lists the external {name}, which the artifact does not have")
    return problems


def node_id_problems(graph: dict) -> list[str]:
    """The node ids the README quotes must be real ids in the artifact.

    A gate does not have an id of its own: it is the symbol it lives in, with a
    gate id beside it. An id that does not exist sends a reader looking for
    something the graph does not have.
    """
    problems: list[str] = []
    if not README.exists():
        return ["the ontology README is missing"]
    text = README.read_text(encoding="utf-8")
    ids = {node["id"] for node in graph["nodes"]}
    gate_ids = {node["gate_id"] for node in graph["nodes"] if node.get("gate_id")}
    marker = "**Node ids**"
    if marker not in text:
        return ["the README does not show the node ids"]
    paragraph = text.split(marker, 1)[1].split("\n\n", 1)[0]
    for token in re.findall(r"`([^`]+)`", paragraph):
        if ":" not in token:
            continue
        if token in ids:
            continue
        if token.startswith("gate:") and token[len("gate:"):] in gate_ids:
            problems.append(f"the README quotes {token} as a node id, but a gate keeps the id of the symbol it lives in")
            continue
        problems.append(f"the README quotes the node id {token}, which the artifact does not have")
    return problems


def mermaid(graph: dict) -> str:
    """A collapsed Mermaid view: the layers, their subsystems, the flows and the gates."""
    by_id = {node["id"]: node for node in graph["nodes"]}
    anchors: dict[str, str] = {}

    def anchor(node_id: str) -> str:
        if node_id in anchors:
            return anchors[node_id]
        base = "".join(char if char.isalnum() else "_" for char in node_id)
        name = base
        number = 1
        while name in anchors.values():
            number += 1
            name = f"{base}_{number}"
        anchors[node_id] = name
        return name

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

    # Every node an edge points at is declared, so Mermaid never invents a box.
    endpoints = set()
    for edge in graph["edges"]:
        if edge["kind"] in ("routes_to", "gates", "talks_to", "persists"):
            endpoints.add(edge["from"])
            endpoints.add(edge["to"])
    for node in graph["nodes"]:
        if node["id"] not in endpoints:
            continue
        label = node["label"]
        if node["kind"] == "flow":
            lines.append("  %s([\"%s\"])" % (anchor(node["id"]), label))
        elif node["kind"] == "gate":
            lines.append("  %s{\"%s\"}" % (anchor(node["id"]), label))
        elif node["kind"] == "external":
            lines.append("  %s[\"%s\"]" % (anchor(node["id"]), label))
        elif node["kind"] == "entity":
            lines.append("  %s{{\"%s\"}}" % (anchor(node["id"]), label))
        elif node["kind"] == "preferences":
            lines.append("  %s[/\"%s\"/]" % (anchor(node["id"]), label))
        else:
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
    """The human-readable board, rendered from board.json and the plan's triage table so the totals cannot drift."""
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
    out.extend(count_reconciliation_lines(board))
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
    board = json.loads(BOARD.read_text(encoding="utf-8")) if BOARD.exists() else None
    triage_rows, triage_problems = plan_triage()
    problems = check(graph, curated)
    # The research ontology's catalog is generated from its JSON. Regenerate it before
    # the check, so a hand edit cannot pass silently.
    if not args.check:
        research_ontology.write()
    # The README is written by hand, so a number that drifted there is a warning while the
    # generator writes its own files, and a failure when the check runs.
    doc_problems = readme_problems(graph)
    doc_problems.extend(prose_problems(graph))
    doc_problems.extend(external_table_problems(graph))
    doc_problems.extend(node_id_problems(graph))
    doc_problems.extend(scope_problems())
    doc_problems.extend(research_ontology.problems())
    doc_problems.extend(verify_assistant_route.problems())
    doc_problems.extend(triage_problems)
    if board is None:
        doc_problems.append("the board is missing")
    else:
        doc_problems.extend(board_count_problems(board, triage_rows))

    if args.check:
        problems.extend(doc_problems)
        if not OUT.exists():
            problems.append("the artifact is missing: run python3 scripts/build_ontology.py")
        elif json.loads(OUT.read_text(encoding="utf-8")) != graph:
            problems.append("the committed artifact is stale: run python3 scripts/build_ontology.py")
        if DIAGRAM.exists() and DIAGRAM.read_text(encoding="utf-8") != mermaid(graph):
            problems.append("the committed diagram is stale: run python3 scripts/build_ontology.py")
        if board is not None and BOARD_MD.exists():
            if BOARD_MD.read_text(encoding="utf-8") != render_board(board):
                problems.append("the committed board is stale: run python3 scripts/build_ontology.py")
    else:
        for problem in doc_problems:
            print(f"WARNING {problem}")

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
    DIAGRAM.write_text(mermaid(graph), encoding="utf-8")
    print(f"WROTE {DIAGRAM.relative_to(ROOT)}")
    if board is not None:
        BOARD_MD.write_text(render_board(board), encoding="utf-8")
        print(f"WROTE {BOARD_MD.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
