"""Portable validator for the master-blok-generator skill.

Usage, run from the skill folder:
    python3 scripts/validate.py
        Validate the skill bundle: every bundled JSON file parses, the
        inventory in assets/project.schema.json matches the .blok.xml
        files on disk, and the bundled template passes every document
        check below.
    python3 scripts/validate.py <doc.blok.xml> [schema.json]
        Validate one generated document, independently of the bundle.
        The optional schema argument is the filed schema for the
        document's own OutputContract. More than one document may be
        passed; a .json argument attaches to the document before it.
        A passed document is NOT subject to the inventory check.

Document checks, applied to every document validated:
  - the file parses as XML; root is bloK_Execution, grammar_version 1.0
  - root child order is exactly Agent, TravelingContext, InputPayload,
    Directive, OutputContract
  - Directive and OutputContract are text-only (no child elements);
    Directive is non-empty
  - no DTD or ENTITY anywhere in the raw text
  - Directives and Forbidden contain only Rule children
  - no bare text in container elements (root, Agent, TravelingContext,
    InputPayload, Directives, Forbidden): stripped text must be empty
  - the bundled bloK grammar validator (scripts/blok/grammar.py) passes
  - TravelingContext used_tokens is present and numeric
  - the agent symbol matches ^@[A-Z0-9_]{2,16}$
  - the OutputContract JSON parses, its schema_name is named, and the
    contract JSON equals the filed schema for that schema_name (see
    find_filed_schema). If no filed schema is found, this FAILS.
  - the fields extracted from the parsed XML document (run_id, agent
    symbol, layers present, directive text, output_contract schema_name
    plus schema, and the validator's own checks) are checked against
    the requirements of blok_prompt.v1.schema.json. The contract
    describes the PARSED XML document, not a JSON file: the deliverable
    stays a .blok.xml file, and the checks array is the validator's own
    check results (name, detail, passed).

Only the standard library is used. If the optional `jsonschema`
package is installed, the extracted object is also validated with it;
otherwise the manual field checks above run. Both paths are reported.

Exit 0 when every check passes, 1 otherwise.
"""
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parent
ROOT = SCRIPTS_DIR.parent
ASSETS = ROOT / "assets"

sys.path.insert(0, str(SCRIPTS_DIR))
from blok.grammar import validate_blok_document  # noqa: E402
from blok.compiler import estimate_tokens, render_hbs  # noqa: E402

try:
    import jsonschema  # type: ignore
except Exception:  # noqa: BLE001 - optional dependency
    jsonschema = None

CHILD_ORDER = ("Agent", "TravelingContext", "InputPayload", "Directive", "OutputContract")
CONTAINERS = ("bloK_Execution", "Agent", "TravelingContext", "InputPayload",
              "Directives", "Forbidden")
SYMBOL_RE = re.compile(r"^@[A-Z0-9_]{2,16}$")
PLACEHOLDER_RE = re.compile(r"\{\{\s*this\.([A-Za-z0-9_.]+)\s*\}\}")
DTD_RE = re.compile(r"<!\s*(DOCTYPE|ENTITY)\b", re.IGNORECASE)

fails = []
results = []


def check(cond, msg):
    print(("OK   " if cond else "FAIL ") + msg)
    results.append({"name": msg, "detail": msg, "passed": bool(cond)})
    if not cond:
        fails.append(msg)


def load_json(path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except Exception as exc:  # noqa: BLE001 - report, do not crash
        check(False, "%s parses: %s" % (Path(path).name, exc))
        return None


def resolve(ctx, dotted):
    cur = ctx
    for part in dotted.split("."):
        cur = cur.get(part) if isinstance(cur, dict) else None
        if cur is None:
            return None
    return cur


def render_placeholders(text, ctx):
    """Replace {{this.*}} placeholders. The replacement is a function,
    never the raw binding value, so a value containing backslashes or
    a group reference such as \\1 is inserted literally, not interpreted
    by re.sub."""
    def _one(match):
        value = resolve(ctx, match.group(1))
        return value if isinstance(value, str) else match.group(0)
    return PLACEHOLDER_RE.sub(_one, text)


def find_filed_schema(schema_name, doc_path, schema_arg):
    """Find the filed schema for a document's OutputContract, in order:
    (a) the schema file argument, if given; (b) a JSON file in assets/
    whose $id or title matches the schema_name; (c) a schemas/ folder
    next to the document. Returns (schema_dict, source_label) or
    (None, None) when nothing matches."""
    if schema_arg is not None:
        schema = load_json(schema_arg)
        if schema is not None:
            return schema, "schema argument %s" % schema_arg
        return None, None
    suffix = schema_name.split(".", 1)[-1] if "." in schema_name else schema_name
    candidates = []
    candidates.extend(sorted(ASSETS.glob("*.json")))
    schemas_dir = Path(doc_path).resolve().parent / "schemas"
    if schemas_dir.is_dir():
        candidates.extend(sorted(schemas_dir.glob("*.json")))
    for path in candidates:
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except Exception:  # noqa: BLE001 - not a JSON schema candidate
            continue
        if not isinstance(data, dict):
            continue
        id_text = str(data.get("$id", ""))
        title_text = str(data.get("title", ""))
        if (schema_name in id_text or schema_name in title_text
                or suffix in id_text or suffix in path.name
                or path.stem == schema_name.replace(".", "_")):
            return data, "filed schema %s" % path
    if schemas_dir.is_dir():
        files = sorted(schemas_dir.glob("*.json"))
        if len(files) == 1:
            data = load_json(files[0])
            if data is not None:
                return data, "only schema in %s" % schemas_dir
    return None, None


def extracted_object(root, contract_json, schema_name):
    """The JSON object the contract describes, extracted from the parsed
    XML document. The checks array is this validator's own check results,
    collected so far plus the ones added after this call."""
    agent_el = root.find("Agent")
    directive_el = root.find("Directive")
    return {
        "run_id": root.attrib.get("run_id", ""),
        "agent": agent_el.attrib.get("symbol", "") if agent_el is not None else "",
        "layers": {
            "base": root.tag,
            "agent": agent_el.attrib.get("symbol", "") if agent_el is not None else "",
            "role": schema_name,
        },
        "directive": (directive_el.text or "") if directive_el is not None else "",
        "output_contract": {"schema_name": schema_name, "schema": contract_json},
        "checks": [dict(r) for r in results],
    }


def check_extracted_object(obj, contract_schema, label):
    """Check the extracted object against the requirements of the
    contract schema. Manual field checks always run; jsonschema runs
    too when it is installed."""
    check(isinstance(obj.get("run_id"), str) and bool(obj["run_id"]),
          "%s: run_id is a non-empty string" % label)
    check(isinstance(obj.get("agent"), str) and SYMBOL_RE.match(obj["agent"]) is not None,
          "%s: agent matches ^@[A-Z0-9_]{2,16}$" % label)
    layers = obj.get("layers")
    check(isinstance(layers, dict) and all(
        isinstance(layers.get(k), str) and layers[k] for k in ("base", "agent", "role")),
        "%s: layers has base, agent, role as non-empty strings" % label)
    directive = obj.get("directive")
    check(isinstance(directive, str) and bool(directive.strip()),
          "%s: directive is a non-empty string" % label)
    check(isinstance(directive, str) and "{{this." in directive,
          "%s: directive contains a {{this.*}} placeholder" % label)
    contract = obj.get("output_contract")
    check(isinstance(contract, dict)
          and isinstance(contract.get("schema_name"), str) and bool(contract["schema_name"])
          and isinstance(contract.get("schema"), dict),
          "%s: output_contract has schema_name and a JSON Schema object" % label)
    checks = obj.get("checks")
    check(isinstance(checks, list) and len(checks) >= 1 and all(
        isinstance(c, dict) and isinstance(c.get("name"), str)
        and isinstance(c.get("detail"), str) and isinstance(c.get("passed"), bool)
        for c in checks),
        "%s: checks is a non-empty array of {name, detail, passed}" % label)
    if jsonschema is not None and isinstance(contract_schema, dict):
        try:
            jsonschema.validate(obj, contract_schema)
            check(True, "%s: extracted object validates with jsonschema" % label)
        except Exception as exc:  # noqa: BLE001
            check(False, "%s: jsonschema validation failed: %s" % (label, exc))
    else:
        check(True, "%s: jsonschema not installed, manual field checks used" % label)


def validate_document(doc_path, schema_arg, is_template, proj, bindings, sample_ctx):
    """Validate one .blok.xml document. Returns True when it passes."""
    label = Path(doc_path).name
    start_fails = len(fails)
    try:
        text = Path(doc_path).read_text(encoding="utf-8")
    except Exception as exc:  # noqa: BLE001
        check(False, "%s: readable: %s" % (label, exc))
        return False
    check(not DTD_RE.search(text), "%s: no DTD or ENTITY in raw text" % label)
    try:
        root = ET.fromstring(text)
        check(True, "%s: XML parses" % label)
    except Exception as exc:  # noqa: BLE001
        check(False, "%s: XML parses: %s" % (label, exc))
        return False
    check(root.tag == "bloK_Execution", "%s: root is bloK_Execution" % label)
    check(root.attrib.get("grammar_version") == "1.0",
          "%s: grammar_version is 1.0" % label)
    check(bool(root.attrib.get("run_id", "").strip())
          and bool(root.attrib.get("sprint", "").strip()),
          "%s: run_id and sprint present" % label)
    actual_order = tuple(child.tag for child in root)
    check(actual_order == CHILD_ORDER,
          "%s: root child order is Agent, TravelingContext, InputPayload, "
          "Directive, OutputContract (got %s)" % (label, list(actual_order)))
    for tag in ("Agent", "TravelingContext", "InputPayload", "Directive", "OutputContract"):
        check(root.find(tag) is not None, "%s: %s present" % (label, tag))
    directive_el = root.find("Directive")
    if directive_el is not None:
        check(len(list(directive_el)) == 0, "%s: Directive is text-only" % label)
        check(bool((directive_el.text or "").strip()), "%s: Directive non-empty" % label)
    contract_el = root.find("OutputContract")
    if contract_el is not None:
        check(len(list(contract_el)) == 0, "%s: OutputContract is text-only" % label)
    for tag in ("Directives", "Forbidden"):
        el = root.find("Agent/%s" % tag) if root.find("Agent") is not None else None
        if el is not None:
            check(all(child.tag == "Rule" for child in el),
                  "%s: %s contains only Rule children" % (label, tag))
    for el in root.iter():
        if el.tag in CONTAINERS:
            bare = ((el.text or "") + "".join((c.tail or "") for c in el)).strip()
            check(not bare, "%s: no bare text in <%s>" % (label, el.tag))
    ctx_el = root.find("TravelingContext")
    if ctx_el is not None:
        used = ctx_el.attrib.get("used_tokens")
        check(used is not None and used.isdigit(),
              "%s: used_tokens present and numeric (%s)" % (label, used))
        if used is not None and used.isdigit():
            measured = sum(
                estimate_tokens(ET.tostring(e, encoding="unicode").strip())
                for e in ctx_el)
            check(int(used) >= measured,
                  "%s: used_tokens (%s) covers measured entry tokens (%s)"
                  % (label, used, measured))
    agent_el = root.find("Agent")
    symbol = agent_el.attrib.get("symbol", "") if agent_el is not None else ""
    check(SYMBOL_RE.match(symbol) is not None,
          "%s: agent symbol valid: %s" % (label, symbol))
    try:
        validate_blok_document(text)
        check(True, "%s: bundled bloK grammar validator passes" % label)
    except Exception as exc:  # noqa: BLE001
        check(False, "%s: bundled bloK grammar validator: %s" % (label, exc))
    if contract_el is None:
        return len(fails) == start_fails
    schema_name = contract_el.attrib.get("schema_name", "")
    check(bool(schema_name), "%s: OutputContract schema_name present" % label)
    try:
        contract_json = json.loads(contract_el.text or "")
        check(True, "%s: OutputContract JSON parses" % label)
    except Exception as exc:  # noqa: BLE001
        check(False, "%s: OutputContract JSON parses: %s" % (label, exc))
        return len(fails) == start_fails
    filed, filed_source = find_filed_schema(schema_name, doc_path, schema_arg)
    if filed is None:
        check(False, "%s: no filed schema for %s" % (label, schema_name))
    else:
        check(contract_json == filed,
              "%s: OutputContract equals filed schema (%s)" % (label, filed_source))
    if is_template and proj is not None:
        agents = {v["symbol"] for v in proj.get("agents", {}).values()}
        check(symbol in agents, "%s: agent registered: %s" % (label, symbol))
        names = {v["schema_name"] for v in proj.get("contracts", {}).values()}
        check(schema_name in names, "%s: contract registered: %s" % (label, schema_name))
        entries = proj.get("prompts", [])
        check(any(e.get("run_id") == root.attrib.get("run_id") for e in entries),
              "%s: run_id in inventory: %s" % (label, root.attrib.get("run_id")))
    obj = extracted_object(root, contract_json, schema_name)
    contract_schema = load_json(ASSETS / "blok_prompt.v1.schema.json")
    if contract_schema is not None:
        check_extracted_object(obj, contract_schema, label)
    if is_template and isinstance(bindings, dict):
        placeholders = sorted(set(PLACEHOLDER_RE.findall(text)))
        missing = [ph for ph in placeholders if resolve(sample_ctx, ph) is None]
        check(not missing,
              "%s: placeholders resolve (%d keys, missing=%s)"
              % (label, len(placeholders), missing))
        rendered = render_placeholders(text, sample_ctx)
        check("{{" not in rendered, "%s: render clean, no {{ left" % label)
        check("a pool-maintenance checklist prompt" in rendered,
              "%s: sample topic injected" % label)
        check(bindings.get("generator", {}).get("method", "")[:40] in rendered,
              "%s: method injected" % label)
    return len(fails) == start_fails


def main(argv):
    fails.clear()
    results.clear()
    proj = load_json(ASSETS / "project.schema.json")
    bindings = load_json(ASSETS / "generator-lock.json")
    template_schema = load_json(ASSETS / "blok_prompt.v1.schema.json")
    if proj is not None:
        check(True, "project.schema.json parses")
    if bindings is not None:
        check(True, "generator-lock.json parses")
    if template_schema is not None:
        check(True, "blok_prompt.v1.schema.json parses")
    sample_ctx = {}
    if isinstance(bindings, dict):
        sample_ctx.update(bindings)
    sample_ctx["request"] = {
        "topic": "a pool-maintenance checklist prompt",
        "role": "pool technician",
        "output_format": "numbered checklist",
    }
    template = ASSETS / "01-master-blok-generator.blok.xml"
    if not argv:
        # Bundle mode: inventory both ways, then validate the template.
        if proj is not None:
            disk = sorted(p.name for p in ASSETS.glob("*.blok.xml"))
            listed = sorted(Path(p["file"]).name for p in proj.get("prompts", []))
            check(disk == listed,
                  "inventory matches: disk=%s listed=%s" % (disk, listed))
            for entry in proj.get("prompts", []):
                # Inventory paths are skill-relative (assets/...).
                entry_path = ROOT / entry["file"]
                check(entry_path.exists(),
                      "inventory entry exists on disk: %s" % entry["file"])
        validate_document(template, None, True, proj, bindings, sample_ctx)
    else:
        # Argument mode: each document validated independently; a .json
        # argument attaches as the filed schema for the document before
        # it, matching the usage: doc.blok.xml [schema.json].
        docs = []
        for arg in argv:
            if arg.endswith(".json"):
                if docs and docs[-1][1] is None:
                    docs[-1] = (docs[-1][0], arg)
                else:
                    check(False, "schema argument with no document before it: %s" % arg)
            elif arg.endswith(".xml"):
                docs.append((arg, None))
            else:
                check(False, "unrecognised argument (need .blok.xml or .json): %s" % arg)
        for doc_path, schema_arg in docs:
            validate_document(doc_path, schema_arg, False, proj, bindings, sample_ctx)
    print()
    print("FAILURES:", len(fails))
    for msg in fails:
        print(" -", msg)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
