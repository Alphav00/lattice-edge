#!/usr/bin/env python3
"""Fail if a Room database is not exported, not migratable, or may wipe data (issue #131).

Usage: check-room-schemas.py [REPO_ROOT]

Scans app/src/main/kotlin for `@Database(` annotations and fails when, for any database:
  - exportSchema is not `true`;
  - app/schemas/<package>.<Class>/<version>.json is missing, or its database.version differs
    from the annotation;
  - a version step k -> k+1 has no `Migration(k, k + 1)` object (or `AutoMigration(from = k,
    to = k + 1)` in the annotation) registered on that database's Room.databaseBuilder through
    addMigrations. Steps are checked from one below the oldest exported schema (or from 1) up to
    the current version; older steps predate schema export and cannot be validated anyway;
  - any `fallbackToDestructiveMigration` (including the OnDowngrade variants) appears in main
    sources: a missing migration must crash, never silently wipe the user's data.

A migration list passed as `addMigrations(*NAME)` is resolved from `val NAME = arrayOf(A, B)`
(or `emptyArray()`) anywhere in main sources. Standard library only, like check-vulnerable-deps.py.
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else ".")
SRC = ROOT / "app/src/main/kotlin"
SCHEMAS = ROOT / "app/schemas"

DATABASE_RE = re.compile(r"@Database\s*\(")
CLASS_RE = re.compile(r"\babstract\s+class\s+(\w+)")
PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)", re.MULTILINE)
MIGRATION_OBJ_RE = re.compile(
    r"\bval\s+(\w+)\s*(?::\s*Migration\s*)?=\s*object\s*:\s*Migration\s*\(\s*(\d+)\s*,\s*(\d+)\s*\)"
)
AUTO_MIGRATION_RE = re.compile(r"AutoMigration\s*\(\s*from\s*=\s*(\d+)\s*,\s*to\s*=\s*(\d+)")
ARRAY_RE = re.compile(r"\bval\s+(\w+)\s*(?::\s*Array<\s*Migration\s*>\s*)?=\s*(arrayOf|emptyArray)\s*(?:<[^>]*>)?\s*\(")
DESTRUCTIVE_RE = re.compile(r"fallbackToDestructiveMigration")


def balanced(text, open_idx):
    """Text from the '(' at open_idx up to and including its matching ')'."""
    depth = 0
    for i in range(open_idx, len(text)):
        if text[i] == "(":
            depth += 1
        elif text[i] == ")":
            depth -= 1
            if depth == 0:
                return text[open_idx:i + 1]
    return text[open_idx:]


def main():
    errors = []
    files = sorted(SRC.rglob("*.kt"))
    if not files:
        print(f"::error::no Kotlin sources under {SRC}")
        return 1
    texts = {f: f.read_text(encoding="utf-8") for f in files}

    migrations = {}  # val name -> (from, to)
    arrays = {}  # val name -> [element names]
    for f, text in texts.items():
        for m in MIGRATION_OBJ_RE.finditer(text):
            migrations[m.group(1)] = (int(m.group(2)), int(m.group(3)))
        for m in ARRAY_RE.finditer(text):
            body = balanced(text, m.end() - 1)[1:-1]
            arrays[m.group(1)] = re.findall(r"\w+", body) if m.group(2) == "arrayOf" else []
        for m in DESTRUCTIVE_RE.finditer(text):
            line = text.count("\n", 0, m.start()) + 1
            errors.append(f"{f.relative_to(ROOT)}:{line}: fallbackToDestructiveMigration is not allowed")

    databases = 0
    for f, text in texts.items():
        for m in DATABASE_RE.finditer(text):
            databases += 1
            annotation = balanced(text, m.end() - 1)
            cls = CLASS_RE.search(text, m.end() - 1 + len(annotation))
            pkg = PACKAGE_RE.search(text)
            if not cls or not pkg:
                errors.append(f"{f.relative_to(ROOT)}: cannot find the class or package of a @Database")
                continue
            name = cls.group(1)
            fqcn = f"{pkg.group(1)}.{name}"
            version_m = re.search(r"\bversion\s*=\s*(\d+)", annotation)
            if not version_m:
                errors.append(f"{fqcn}: @Database has no literal version")
                continue
            version = int(version_m.group(1))
            if not re.search(r"\bexportSchema\s*=\s*true\b", annotation):
                errors.append(f"{fqcn}: exportSchema must be true")

            schema_dir = SCHEMAS / fqcn
            schema = schema_dir / f"{version}.json"
            if not schema.is_file():
                errors.append(f"{fqcn}: {schema.relative_to(ROOT)} is missing (download the room-schemas CI artifact and commit it)")
            else:
                found = json.loads(schema.read_text(encoding="utf-8")).get("database", {}).get("version")
                if found != version:
                    errors.append(f"{fqcn}: {schema.relative_to(ROOT)} has database.version {found}, annotation says {version}")

            exported = sorted(int(p.stem) for p in schema_dir.glob("*.json") if p.stem.isdigit()) if schema_dir.is_dir() else []
            first = max(1, (exported[0] if exported else version) - 1)

            # Migrations registered on this database's builder.
            registered = set()
            builder_re = re.compile(r"databaseBuilder\s*\([^)]*\b" + re.escape(name) + r"::class")
            builders = 0
            for btext in texts.values():
                for b in builder_re.finditer(btext):
                    builders += 1
                    end = btext.find(".build()", b.end())
                    chain = btext[b.start():end if end != -1 else len(btext)]
                    for a in re.finditer(r"addMigrations\s*\(", chain):
                        for arg in balanced(chain, a.end() - 1)[1:-1].split(","):
                            arg = arg.strip()
                            if arg.startswith("*"):
                                registered.update(arrays.get(arg[1:].strip(), []))
                            elif arg:
                                registered.add(arg)
            if builders == 0:
                errors.append(f"{fqcn}: no Room.databaseBuilder call for {name}::class.java found in main sources")

            steps = {migrations[r] for r in registered if r in migrations}
            steps.update((int(a), int(b)) for a, b in AUTO_MIGRATION_RE.findall(annotation))
            for k in range(first, version):
                if (k, k + 1) not in steps:
                    errors.append(f"{fqcn}: no Migration({k}, {k + 1}) registered via addMigrations")

            print(f"{fqcn}: version {version}, exported {exported}, steps {sorted(steps)}")

    if databases == 0:
        errors.append(f"no @Database found under {SRC.relative_to(ROOT)}")
    for e in errors:
        print(f"::error::{e}")
    if not errors:
        print("Room schema check OK")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
