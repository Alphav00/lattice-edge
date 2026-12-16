#!/usr/bin/env python3
"""Check the design tokens past the schema: every alias must resolve, type-match and not loop.

docs/design-tokens.schema.json (validated in CI) only checks the shape of each token.
It accepts any "{some.path}" alias, so a typo, a wrong target or an alias cycle passes
CI and only fails when the tokens are turned into CSS. This script checks the links.

  1. every alias points at a token that exists;
  2. the aliased token has the same $type as the token that declares the alias;
  3. no alias loops (a token that reaches itself through other aliases);
  4. semantic.light and semantic.dark declare the same token names, with the same types.

Usage:
  python tools/check_design_tokens.py          # print a report, exit 1 on any problem
"""
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOKENS = ROOT / "docs/design-tokens.json"


class Unresolved(Exception):
    """An alias points at a path that no token declares."""


class Loop(Exception):
    """An alias chain reaches itself."""


def index(tokens):
    """Every token in the file, keyed by its dotted path."""
    out = {}
    for group, body in tokens.get("primitives", {}).items():
        for name, token in body.items():
            out[f"primitives.{group}.{name}"] = token
    for mode, body in tokens.get("semantic", {}).items():
        for name, token in body.items():
            out[f"semantic.{mode}.{name}"] = token
    for component, body in tokens.get("components", {}).items():
        for name, token in body.items():
            out[f"components.{component}.{name}"] = token
    return out


def alias_of(token):
    """The path an alias points at, or None when the token is a literal value."""
    value = token.get("$value")
    if isinstance(value, str) and value.startswith("{") and value.endswith("}"):
        return value[1:-1].strip()
    return None


def resolve(path, table):
    """Follow the alias chain from path to the token that holds a literal value.

    Returns (terminal_path, terminal_token). Raises Unresolved or Loop.
    """
    seen = []
    current = path
    while True:
        if current in seen:
            raise Loop(" -> ".join(seen + [current]))
        seen.append(current)
        token = table.get(current)
        if token is None:
            raise Unresolved(current)
        target = alias_of(token)
        if target is None:
            return current, token
        current = target


def main():
    if not TOKENS.is_file():
        print(f"FAIL  tokens: {TOKENS} is missing")
        return 1
    tokens = json.loads(TOKENS.read_text(encoding="utf-8"))
    table = index(tokens)
    problems = []
    aliases = 0
    literals = 0
    dark_aliases = []

    for path, token in sorted(table.items()):
        target = alias_of(token)
        if target is None:
            literals += 1
            continue
        aliases += 1
        if path.startswith("components.") and target.startswith("semantic.dark."):
            dark_aliases.append((path, target))
        try:
            terminal_path, terminal = resolve(path, table)
        except Unresolved as e:
            problems.append(f"{path}: alias target does not exist: {e}")
            continue
        except Loop as e:
            problems.append(f"{path}: alias loop: {e}")
            continue
        want = token.get("$type")
        have = terminal.get("$type")
        if want and have and want != have:
            problems.append(f"{path}: type {want} but {terminal_path} is {have}")

    semantic = tokens.get("semantic", {})
    modes = sorted(semantic)
    for a, b in zip(modes, modes[1:]):
        left, right = semantic[a], semantic[b]
        only_a = sorted(set(left) - set(right))
        only_b = sorted(set(right) - set(left))
        if only_a:
            problems.append(f"semantic.{a} has tokens that semantic.{b} lacks: {', '.join(only_a)}")
        if only_b:
            problems.append(f"semantic.{b} has tokens that semantic.{a} lacks: {', '.join(only_b)}")
        for name in sorted(set(left) & set(right)):
            ta, tb = left[name].get("$type"), right[name].get("$type")
            if ta != tb:
                problems.append(f"semantic.{a}.{name} is {ta} but semantic.{b}.{name} is {tb}")

    print(f"tokens: {len(table)} ({aliases} aliases, {literals} literal values)")
    print(f"modes : {', '.join(modes)} with {len(semantic[modes[0]])} names each" if modes else "modes : none")

    if problems:
        print(f"FAIL  tokens: {len(problems)} problems")
        for problem in problems:
            print("  -", problem)
        return 1

    print("PASS  tokens: every alias resolves, matches its type and does not loop")
    if dark_aliases:
        print(f"note  tokens: {len(dark_aliases)} component aliases point at semantic.dark.*")
        for path, target in dark_aliases:
            print(f"        {path} -> {target}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
