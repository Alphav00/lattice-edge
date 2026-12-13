"""Layer 0.5: Strict ISO-EBNF & Structural XML Grammar Validator for bloK."""

from __future__ import annotations

import json
import re
import xml.etree.ElementTree as ET
from typing import Any, Dict, Final, Tuple

from blok.compiler import estimate_tokens

GRAMMAR_VERSION: Final[str] = "1.0"
EXECUTION_ROOT_TAG: Final[str] = "bloK_Execution"
EXECUTION_ALLOWED_ATTRS: Final[frozenset[str]] = frozenset(
    {"run_id", "sprint", "grammar_version"}
)
EXECUTION_CHILD_ORDER: Final[Tuple[str, ...]] = (
    "Agent",
    "TravelingContext",
    "InputPayload",
    "Directive",
    "OutputContract",
)
AGENT_ALLOWED_ATTRS: Final[frozenset[str]] = frozenset({"symbol", "version"})
AGENT_ALLOWED_ORDER: Final[Tuple[str, ...]] = ("Role", "Soul", "Directives", "Forbidden")
CONTEXT_ALLOWED_ATTRS: Final[frozenset[str]] = frozenset(
    {"handoff_count", "max_tokens", "used_tokens"}
)
ENTRY_ALLOWED_ATTRS: Final[frozenset[str]] = frozenset(
    {"artifact_key", "source", "priority", "collapsed"}
)
CONTRACT_ALLOWED_ATTRS: Final[frozenset[str]] = frozenset({"schema_name"})
NO_ATTRS: Final[frozenset[str]] = frozenset()

SYMBOL_RE: Final[re.Pattern[str]] = re.compile(r"^@[A-Z0-9_]{2,16}$")
VALID_PRIORITIES: Final[frozenset[str]] = frozenset({"PINNED", "HIGH", "NORMAL", "EPHEMERAL"})
VALID_BOOLS: Final[frozenset[str]] = frozenset({"true", "false"})
VALID_JSON_SCHEMA_TYPES: Final[frozenset[str]] = frozenset(
    {"object", "array", "string", "number", "integer", "boolean", "null"}
)
_XML_COMMENT_RE: Final[re.Pattern[str]] = re.compile(r"<!--.*?-->", re.DOTALL)
_FORBIDDEN_XML_DECL_RE: Final[re.Pattern[str]] = re.compile(
    r"<!\s*(DOCTYPE|ENTITY)\b", re.IGNORECASE
)


class BloKGrammarError(ValueError):
    """Raised when a compiled bloK prompt violates the EBNF / XML grammar."""

    def __init__(self, code: str, message: str) -> None:
        self.code = code
        super().__init__(f"[{code}] {message}")


def _assert_allowed_attrs(el: ET.Element, allowed: frozenset[str]) -> None:
    """Rejects any undeclared/unknown attributes (closes G5)."""
    unknown = sorted(set(el.attrib) - allowed)
    if unknown:
        raise BloKGrammarError(
            "UNKNOWN_ATTRIBUTE",
            f"<{el.tag}> contains unknown attribute(s): {unknown}. Allowed: {sorted(allowed)}.",
        )


def _assert_container_only(el: ET.Element, *, code: str = "STRAY_TEXT") -> None:
    """Rejects non-whitespace bare text and child.tail text inside container elements (closes G3)."""
    if (el.text or "").strip():
        raise BloKGrammarError(
            code, f"<{el.tag}> cannot contain bare text: {el.text.strip()!r}."
        )
    for child in el:
        if (child.tail or "").strip():
            raise BloKGrammarError(
                code,
                f"<{el.tag}> contains stray trailing text after <{child.tag}>: {child.tail.strip()!r}.",
            )


def _assert_text_only(
    el: ET.Element, *, empty_code: str, tag_code: str
) -> str:
    """Enforces that an element holds non-empty text and zero nested child tags (closes G4)."""
    if list(el):
        raise BloKGrammarError(
            tag_code,
            f"<{el.tag}> is text-only and cannot contain nested child tags: {[c.tag for c in el]}.",
        )
    text = (el.text or "").strip()
    if not text:
        raise BloKGrammarError(empty_code, f"<{el.tag}> must be non-empty.")
    return text


def _parse_int_attr(el: ET.Element, attr: str, *, min_value: int, code: str) -> int:
    raw = el.attrib.get(attr)
    if raw is None or not re.fullmatch(r"-?\d+", raw):
        raise BloKGrammarError(
            code, f"<{el.tag}> attribute '{attr}' must be an integer, got {raw!r}."
        )
    val = int(raw)
    if val < min_value:
        raise BloKGrammarError(
            code, f"<{el.tag}> attribute '{attr}' must be >= {min_value}, got {val}."
        )
    return val


def validate_xml_fragment(xml_str: str) -> ET.Element:
    """Safely parses XML while rejecting DTD/XXE declarations outside comments (closes G6)."""
    if not xml_str or not xml_str.strip():
        raise BloKGrammarError("EMPTY_DOCUMENT", "XML document is empty.")
    without_comments = _XML_COMMENT_RE.sub("", xml_str)
    if _FORBIDDEN_XML_DECL_RE.search(without_comments):
        raise BloKGrammarError(
            "XML_DTD_FORBIDDEN",
            "DTD/ENTITY declarations are strictly forbidden in bloK prompts.",
        )
    try:
        return ET.fromstring(xml_str)
    except ET.ParseError as exc:
        raise BloKGrammarError("MALFORMED_XML", f"XML parse error: {exc}") from exc


def validate_agent_element(agent_el: ET.Element) -> None:
    """Validates <Agent> symbol, version, attributes, EBNF order, and text-only leaves."""
    if agent_el.tag != "Agent":
        raise BloKGrammarError("INVALID_AGENT_TAG", f"Expected <Agent>, got <{agent_el.tag}>.")

    _assert_allowed_attrs(agent_el, AGENT_ALLOWED_ATTRS)
    _assert_container_only(agent_el)

    symbol = agent_el.attrib.get("symbol", "")
    if not SYMBOL_RE.fullmatch(symbol):
        raise BloKGrammarError(
            "INVALID_AGENT_SYMBOL",
            f"Agent symbol {symbol!r} does not match ^@[A-Z0-9_]{{2,16}}$.",
        )
    if not agent_el.attrib.get("version", "").strip():
        raise BloKGrammarError("MISSING_AGENT_VERSION", "<Agent> missing non-empty 'version' attribute.")

    children = list(agent_el)
    tags = [c.tag for c in children]

    last_rank = -1
    for tag in tags:
        if tag not in AGENT_ALLOWED_ORDER:
            raise BloKGrammarError("UNKNOWN_AGENT_CHILD", f"Unexpected child <{tag}> inside <Agent>.")
        rank = AGENT_ALLOWED_ORDER.index(tag)
        if rank <= last_rank:
            raise BloKGrammarError(
                "INVALID_AGENT_ORDER",
                f"<Agent> children {tags} violate EBNF order {list(AGENT_ALLOWED_ORDER)}.",
            )
        last_rank = rank

    for mandatory in ("Role", "Soul"):
        el = agent_el.find(mandatory)
        if el is None:
            raise BloKGrammarError(
                "MISSING_AGENT_CORE_FIELD",
                f"<Agent> requires <{mandatory}> element.",
            )
        _assert_allowed_attrs(el, NO_ATTRS)
        _assert_text_only(
            el,
            empty_code="MISSING_AGENT_CORE_FIELD",
            tag_code="INJECTED_AGENT_CHILD_TAG",
        )

    for rule_container in ("Directives", "Forbidden"):
        container = agent_el.find(rule_container)
        if container is not None:
            _assert_allowed_attrs(container, NO_ATTRS)
            _assert_container_only(container)
            for rule in container:
                if rule.tag != "Rule":
                    raise BloKGrammarError(
                        "INVALID_AGENT_RULE",
                        f"<{rule_container}> may only contain <Rule> elements, got <{rule.tag}>.",
                    )
                _assert_allowed_attrs(rule, NO_ATTRS)
                _assert_text_only(
                    rule,
                    empty_code="INVALID_AGENT_RULE",
                    tag_code="INJECTED_AGENT_CHILD_TAG",
                )


def validate_context_element(ctx_el: ET.Element) -> None:
    """
    Validates <TravelingContext> attributes, entry invariants, and RECOMPUTES
    actual token usage from entry XML so spoofed used_tokens cannot bypass max_tokens (closes G2).
    """
    if ctx_el.tag != "TravelingContext":
        raise BloKGrammarError(
            "INVALID_CONTEXT_TAG", f"Expected <TravelingContext>, got <{ctx_el.tag}>."
        )

    _assert_allowed_attrs(ctx_el, CONTEXT_ALLOWED_ATTRS)
    _assert_container_only(ctx_el)

    _parse_int_attr(ctx_el, "handoff_count", min_value=0, code="INVALID_CONTEXT_ATTR")
    max_tokens = _parse_int_attr(ctx_el, "max_tokens", min_value=1, code="INVALID_CONTEXT_ATTR")
    claimed_tokens = _parse_int_attr(ctx_el, "used_tokens", min_value=0, code="INVALID_CONTEXT_ATTR")

    if claimed_tokens > max_tokens:
        raise BloKGrammarError(
            "TOKEN_BUDGET_EXCEEDED",
            f"TravelingContext claimed used_tokens ({claimed_tokens}) > max_tokens ({max_tokens}).",
        )

    seen_keys: set[str] = set()
    measured_entry_tokens = 0

    for entry in ctx_el:
        if entry.tag != "ContextEntry":
            raise BloKGrammarError(
                "INVALID_CONTEXT_CHILD",
                f"<TravelingContext> may only contain <ContextEntry>, got <{entry.tag}>.",
            )

        _assert_allowed_attrs(entry, ENTRY_ALLOWED_ATTRS)
        _assert_container_only(entry)

        key = entry.attrib.get("artifact_key", "").strip()
        if not key:
            raise BloKGrammarError("MISSING_ARTIFACT_KEY", "<ContextEntry> missing 'artifact_key'.")
        if key in seen_keys:
            raise BloKGrammarError(
                "DUPLICATE_ARTIFACT_KEY",
                f"Duplicate artifact_key {key!r} inside <TravelingContext> (deduplication failed).",
            )
        seen_keys.add(key)

        source = entry.attrib.get("source", "")
        if not SYMBOL_RE.fullmatch(source):
            raise BloKGrammarError(
                "INVALID_ENTRY_SOURCE",
                f"<ContextEntry> source {source!r} must be a valid agent symbol.",
            )

        priority = entry.attrib.get("priority", "")
        if priority not in VALID_PRIORITIES:
            raise BloKGrammarError(
                "INVALID_ENTRY_PRIORITY",
                f"<ContextEntry> priority {priority!r} not in {sorted(VALID_PRIORITIES)}.",
            )

        collapsed = entry.attrib.get("collapsed", "")
        if collapsed not in VALID_BOOLS:
            raise BloKGrammarError(
                "INVALID_ENTRY_COLLAPSED",
                f"<ContextEntry> collapsed {collapsed!r} must be 'true' or 'false'.",
            )

        entry_children = list(entry)
        expected_body = "Summary" if collapsed == "true" else "Payload"
        if len(entry_children) != 1 or entry_children[0].tag != expected_body:
            raise BloKGrammarError(
                "INVALID_ENTRY_BODY",
                f"<ContextEntry artifact_key={key!r} collapsed={collapsed!r}> "
                f"must contain exactly one <{expected_body}> element.",
            )

        body_el = entry_children[0]
        _assert_allowed_attrs(body_el, NO_ATTRS)
        if expected_body == "Summary":
            _assert_text_only(
                body_el,
                empty_code="EMPTY_ENTRY_BODY",
                tag_code="INVALID_ENTRY_BODY",
            )
        else:
            # <Payload> must contain either non-empty text (no children) OR nested XML block(s) with no stray text
            payload_kids = list(body_el)
            if payload_kids:
                _assert_container_only(body_el)
            elif not (body_el.text or "").strip():
                raise BloKGrammarError(
                    "EMPTY_ENTRY_BODY",
                    f"<Payload> for artifact_key={key!r} must be non-empty.",
                )

        # Recompute actual token cost from serialized entry XML (never trust claimed_tokens blindly)
        entry_xml = ET.tostring(entry, encoding="unicode").strip()
        measured_entry_tokens += estimate_tokens(entry_xml)

    if measured_entry_tokens > max_tokens:
        raise BloKGrammarError(
            "TOKEN_BUDGET_EXCEEDED",
            f"Measured TravelingContext entries ({measured_entry_tokens} tokens) exceed "
            f"max_tokens ({max_tokens}).",
        )
    if claimed_tokens < measured_entry_tokens:
        raise BloKGrammarError(
            "TOKEN_COUNT_UNDERREPORTED",
            f"Claimed used_tokens ({claimed_tokens}) is less than measured entry tokens "
            f"({measured_entry_tokens}).",
        )


def validate_output_contract(contract_el: ET.Element) -> Dict[str, Any]:
    """Validates <OutputContract> attributes, text-only JSON, and basic JSON Schema structure."""
    if contract_el.tag != "OutputContract":
        raise BloKGrammarError(
            "INVALID_CONTRACT_TAG", f"Expected <OutputContract>, got <{contract_el.tag}>."
        )
    _assert_allowed_attrs(contract_el, CONTRACT_ALLOWED_ATTRS)
    if not contract_el.attrib.get("schema_name", "").strip():
        raise BloKGrammarError(
            "MISSING_SCHEMA_NAME", "<OutputContract> missing non-empty 'schema_name' attribute."
        )
    raw_json = _assert_text_only(
        contract_el,
        empty_code="INVALID_CONTRACT_JSON",
        tag_code="UNESCAPED_CONTRACT_XML",
    )
    try:
        parsed = json.loads(raw_json)
    except json.JSONDecodeError as exc:
        raise BloKGrammarError(
            "INVALID_CONTRACT_JSON", f"<OutputContract> contains invalid JSON: {exc}"
        ) from exc
    if not isinstance(parsed, dict) or not parsed:
        raise BloKGrammarError(
            "INVALID_CONTRACT_SCHEMA",
            "<OutputContract> JSON Schema must be a non-empty JSON object.",
        )

    # Validate core JSON Schema keywords
    has_root_keyword = any(k in parsed for k in ("type", "$ref", "anyOf", "oneOf", "allOf"))
    if not has_root_keyword:
        raise BloKGrammarError(
            "INVALID_CONTRACT_SCHEMA",
            "<OutputContract> JSON Schema must declare 'type', '$ref', 'anyOf', 'oneOf', or 'allOf'.",
        )
    if "type" in parsed and parsed["type"] not in VALID_JSON_SCHEMA_TYPES:
        raise BloKGrammarError(
            "INVALID_CONTRACT_SCHEMA",
            f"<OutputContract> invalid JSON Schema type {parsed['type']!r}.",
        )
    if "properties" in parsed and not isinstance(parsed["properties"], dict):
        raise BloKGrammarError(
            "INVALID_CONTRACT_SCHEMA",
            "<OutputContract> JSON Schema 'properties' must be an object.",
        )
    if "required" in parsed:
        req = parsed["required"]
        if not isinstance(req, list) or not all(isinstance(x, str) for x in req):
            raise BloKGrammarError(
                "INVALID_CONTRACT_SCHEMA",
                "<OutputContract> JSON Schema 'required' must be a list of strings.",
            )
    return parsed


def validate_blok_document(xml_doc: str) -> ET.Element:
    """
    Validates a full <bloK_Execution> document against the bloK v1.0 ISO-EBNF grammar.
    Returns the parsed root ET.Element if all structural & security invariants pass.
    """
    root = validate_xml_fragment(xml_doc)

    if root.tag != EXECUTION_ROOT_TAG:
        raise BloKGrammarError(
            "INVALID_ROOT_TAG",
            f"Expected root <{EXECUTION_ROOT_TAG}>, got <{root.tag}>.",
        )

    _assert_allowed_attrs(root, EXECUTION_ALLOWED_ATTRS)
    _assert_container_only(root)

    for attr in ("run_id", "sprint", "grammar_version"):
        if not root.attrib.get(attr, "").strip():
            raise BloKGrammarError(
                "MISSING_ROOT_ATTR", f"Root <{EXECUTION_ROOT_TAG}> missing attribute '{attr}'."
            )

    # G1: Strictly pin grammar_version to GRAMMAR_VERSION
    if root.attrib["grammar_version"] != GRAMMAR_VERSION:
        raise BloKGrammarError(
            "UNSUPPORTED_GRAMMAR_VERSION",
            f"Unsupported grammar_version {root.attrib['grammar_version']!r}; expected {GRAMMAR_VERSION!r}.",
        )

    _parse_int_attr(root, "sprint", min_value=1, code="INVALID_SPRINT_INT")

    actual_order = tuple(child.tag for child in root)
    if actual_order != EXECUTION_CHILD_ORDER:
        raise BloKGrammarError(
            "INVALID_CHILD_SEQUENCE",
            f"Expected child sequence {list(EXECUTION_CHILD_ORDER)}, got {list(actual_order)}.",
        )

    agent_el, ctx_el, payload_el, directive_el, contract_el = list(root)

    validate_agent_element(agent_el)
    validate_context_element(ctx_el)

    # Validate <InputPayload>: no attrs, empty or single nested typed block, no stray text
    _assert_allowed_attrs(payload_el, NO_ATTRS)
    payload_children = list(payload_el)
    if len(payload_children) > 1:
        raise BloKGrammarError(
            "INVALID_PAYLOAD_STRUCTURE",
            "<InputPayload> must be empty or wrap exactly one nested typed XML block.",
        )
    _assert_container_only(payload_el, code="INVALID_PAYLOAD_STRUCTURE")

    # Validate <Directive>: no attrs, non-empty text, zero child elements
    _assert_allowed_attrs(directive_el, NO_ATTRS)
    _assert_text_only(
        directive_el,
        empty_code="EMPTY_DIRECTIVE",
        tag_code="INJECTED_DIRECTIVE_TAG",
    )

    validate_output_contract(contract_el)
    return root
