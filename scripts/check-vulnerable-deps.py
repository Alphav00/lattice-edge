#!/usr/bin/env python3
"""Fail if a Gradle dependency report resolves a known-vulnerable version.

Usage: check-vulnerable-deps.py REPORT [REPORT ...]

Each REPORT is the saved output of `gradle buildEnvironment` or
`gradle :mod:dependencies` (all configurations, or one with --configuration).
Every line with a watched group:artifact (exact match) is printed with the
configuration it sits under; for `a -> b` the resolved right-hand version is
checked, including version-less requests such as `g:a -> 1.2` (BOM/platform).
Lines marked (n) (not resolved) are ignored; lines marked FAILED (unresolved)
are failures. A pre-release qualifier (rc, alpha, beta, SNAPSHOT, ...) sorts
below the release, so 33.7.2-rc1-jre < 33.7.2.

The check also fails when no report is given, when a report is empty, and
when a report named *buildEnvironment* lacks any module in REQUIRED_IN_BUILD_ENV
(the root plugin classpath is known to carry all of them; if one disappears the
report is not what we expect). Other reports may legitimately have no matches.
Minimums are the fixed-in versions for Dependabot alerts 1-11. The floors and
constraints in the root build.gradle.kts may be higher than these.
"""
import os
import re
import sys

MINIMUMS = {
    "org.bouncycastle:bcprov-jdk18on": "1.85",
    "org.bouncycastle:bcpkix-jdk18on": "1.85",
    "org.bouncycastle:bcutil-jdk18on": "1.85",
    "com.google.guava:guava": "33.7.2",  # -jre and -android alike
    "org.bitbucket.b_c:jose4j": "0.9.6",
    "org.jdom:jdom2": "2.0.6.1",
    "org.apache.commons:commons-lang3": "3.18.0",
    "org.apache.httpcomponents:httpclient": "4.5.14",
}
REQUIRED_IN_BUILD_ENV = [
    "org.bouncycastle:bcprov-jdk18on",
    "org.bouncycastle:bcpkix-jdk18on",
    "org.bitbucket.b_c:jose4j",
    "org.jdom:jdom2",
    "org.apache.commons:commons-lang3",
    "org.apache.httpcomponents:httpclient",
    "com.google.guava:guava",
]
# Exact group:artifact only: bcprov-jdk15on, httpclient5, guava-testlib etc. are not watched.
WATCH = re.compile(
    r"(?<![\w.\-])(?:" + "|".join(re.escape(m) for m in MINIMUMS) + r")(?![\w.\-])"
)
# A configuration header in a `gradle dependencies` report, e.g. "releaseRuntimeClasspath - ...".
HEADER = re.compile(r"^([A-Za-z_][\w\-]*)(?: - .*)?$")
# group:artifact[:version]; the version is absent when a BOM/platform manages it.
COORD = re.compile(r"([\w.\-]+):([\w.\-]+)(?::(\S+))?")
PRERELEASE = re.compile(
    r"(?:^|[.\-_+])(?:alpha|beta|rc|cr|m|milestone|snapshot|preview|pre|ea|dev)\d*(?=$|[.\-_+])",
    re.IGNORECASE,
)


def version_key(version):
    """'33.5.0-android' -> ((33, 5, 0), 1); '33.7.2-rc1-jre' -> ((33, 7, 2), 0).

    '{strictly 1.85}' -> ((1, 85), 1). The second element is 0 for a
    pre-release qualifier so it sorts below the release it precedes.
    """
    m = re.search(r"\d+(?:\.\d+)*", version)
    if not m:
        return ((), 0)
    nums = tuple(int(p) for p in m.group(0).split("."))
    tail = version[m.end():].rstrip("}")
    return (nums, 0 if PRERELEASE.search(tail) else 1)


def resolved(line):
    """Return (group:artifact, resolved version or None) or None."""
    m = COORD.search(line)
    if not m:
        return None
    module = f"{m.group(1)}:{m.group(2)}"
    rest = line[m.end(2):]
    if "->" in rest:
        right = rest.split("->", 1)[1].split()
        version = right[0] if right else None
    elif m.group(3) is None:
        version = None
    else:
        rest = line[m.start(3):]
        if rest.startswith("{"):
            version = rest[: rest.find("}") + 1] if "}" in rest else rest
        else:
            version = m.group(3)
    return module, version


def main(paths):
    if not paths:
        print("::error::no dependency reports given")
        return 1
    bad = []
    for path in paths:
        print(f"== {path}")
        seen = set()
        with open(path, encoding="utf-8", errors="replace") as fh:
            text = fh.read()
        if not text.strip():
            bad.append(f"{path}: report is empty")
            continue
        config = None
        for raw in text.splitlines():
            line = raw.rstrip()
            header = HEADER.match(line)
            if header:
                config = header.group(1)
            watched = WATCH.search(line)
            if not watched:
                continue
            print(f"  [{config or '-'}] {line}")
            if line.endswith("(n)"):
                continue
            hit = resolved(line[watched.start():])
            if not hit or hit[0] not in MINIMUMS:
                continue
            module, version = hit
            seen.add(module)
            if re.search(r"\bFAILED\b", line):
                bad.append(f"{path}: {module} failed to resolve: {line.strip()}")
                continue
            if version is None:
                bad.append(f"{path}: {module} has no resolved version: {line.strip()}")
                continue
            floor = MINIMUMS[module]
            if version_key(version) < version_key(floor):
                bad.append(f"{path} [{config}]: {module}:{version} < {floor}")
        if "buildEnvironment" in os.path.basename(path):
            for module in REQUIRED_IN_BUILD_ENV:
                if module not in seen:
                    bad.append(f"{path}: expected {module} on the plugin classpath, found none")
    if bad:
        print("\nGuard failed:")
        for b in sorted(set(bad)):
            print(f"::error::{b}")
        return 1
    print("\nOK: no watched package resolves below its patched version.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
