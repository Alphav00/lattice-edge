"""Layer 0: Zero-dependency XML escaping, token budgeting, and Handlebars compiler."""

from __future__ import annotations

import re
from enum import Enum
from typing import Any, Callable, Optional, Protocol, Tuple, runtime_checkable
from xml.sax.saxutils import escape


@runtime_checkable
class Renderable(Protocol):
    """Protocol for any typed bloK node capable of compiling itself to XML."""

    def render(self) -> str: ...


PartialResolver = Callable[[str], str]


def xml_escape(value: Any) -> str:
    """Strictly escapes XML delimiters (&, <, >, ", ') to prevent tag spoofing."""
    if isinstance(value, Enum):
        value = value.value
    elif isinstance(value, bool):
        value = "true" if value else "false"
    return escape(str(value), {'"': "&quot;", "'": "&apos;"})


def estimate_tokens(text: str) -> int:
    """Deterministic ~4 chars/token estimator (pluggable for tiktoken later)."""
    if not text:
        return 0
    return (len(text) + 3) // 4


def _resolve_path(ctx: Any, path: str) -> Any:
    """Resolves dot-delimited paths ('this', 'this.foo', 'user.role') on dicts/objects."""
    if path == "this":
        return ctx
    if path.startswith("this."):
        path = path[5:]
    cur = ctx
    for part in path.split("."):
        if cur is None:
            return None
        if isinstance(cur, dict):
            cur = cur.get(part)
        else:
            cur = getattr(cur, part, None)
    return cur


def _find_first_outer_block(
    template: str,
) -> Optional[Tuple[str, int, int, str, str]]:
    """
    Finds the earliest outermost block ({{#if ...}} or {{#each ...}}) in template.
    Returns (block_type, start_idx, end_idx, arg, inner_body) or None.
    """
    open_re = re.compile(r"\{\{#(if|each)\s+([A-Za-z0-9_.]+)\s*\}\}")
    first_open = open_re.search(template)
    if not first_open:
        return None

    block_type = first_open.group(1)
    arg = first_open.group(2)
    token_re = re.compile(
        rf"\{{\{{#{block_type}\s+[A-Za-z0-9_.]+\s*\}}\}}|\{{\{{/{block_type}\s*\}}\}}"
    )

    depth = 0
    for match in token_re.finditer(template, first_open.start()):
        if match.group(0).startswith(f"{{{{#{block_type}"):
            depth += 1
        else:
            depth -= 1
            if depth == 0:
                inner_body = template[first_open.end() : match.start()]
                return (block_type, first_open.start(), match.end(), arg, inner_body)

    raise ValueError(f"Unclosed '{{{{#{block_type} {arg}}}}}' block in template.")


def render_hbs(
    template: str,
    ctx: Any,
    partial_resolver: Optional[PartialResolver] = None,
) -> str:
    """Compiles the bloK constrained Handlebars subset."""
    while True:
        found = _find_first_outer_block(template)
        if not found:
            break
        block_type, start, end, path, body = found
        if block_type == "if":
            cond = _resolve_path(ctx, path)
            replacement = render_hbs(body, ctx, partial_resolver) if cond else ""
        else:
            items = _resolve_path(ctx, path) or []
            replacement = "".join(
                render_hbs(body, item, partial_resolver) for item in items
            )
        template = template[:start] + replacement + template[end:]

    def _sub_partial(match: re.Match[str]) -> str:
        symbol = match.group(1)
        if partial_resolver is None:
            raise ValueError(
                f"Template references partial '{symbol}' but no partial_resolver was supplied."
            )
        return partial_resolver(symbol)

    template = re.sub(r"\{\{>\s*(@[A-Z0-9_]+)\s*\}\}", _sub_partial, template)

    def _sub_raw(match: re.Match[str]) -> str:
        val = _resolve_path(ctx, match.group(1))
        if val is None:
            return ""
        if isinstance(val, Renderable):
            return val.render()
        return str(val)

    template = re.sub(r"\{\{\{\s*([A-Za-z0-9_.]+)\s*\}\}\}", _sub_raw, template)

    def _sub_safe(match: re.Match[str]) -> str:
        val = _resolve_path(ctx, match.group(1))
        if val is None:
            return ""
        if isinstance(val, Renderable):
            return val.render()
        if isinstance(val, list):
            return "\n".join(
                item.render() if isinstance(item, Renderable) else xml_escape(item)
                for item in val
            )
        return xml_escape(val)

    template = re.sub(r"\{\{\s*([A-Za-z0-9_.]+)\s*\}\}", _sub_safe, template)
    return template
