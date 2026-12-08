#!/usr/bin/env python3
"""Fail if a Gradle dependency report resolves a known-vulnerable version.

Usage: check-vulnerable-deps.py REPORT [REPORT ...]

Each REPORT is the saved output of `gradle buildEnvironment` or
`gradle :mod:dependencies --configuration X`. Every line that mentions a
watched package is printed; for `a -> b` the resolved right-hand version is
checked. Lines marked (n) (not resolved) are ignored. Minimums match the pins
in the root build.gradle.kts (Dependabot alerts 1-11).
"""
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
WATCH = re.compile(r"bouncycastle|jose4j|jdom2|guava:guava|commons-lang3|httpclient")
COORD = re.compile(r"([\w.\-]+):([\w.\-]+):(\S+)")


def numeric(version):
    """'33.5.0-android' -> (33, 5, 0); '{strictly 1.85}' -> (1, 85)."""
    m = re.search(r"\d+(?:\.\d+)*", version)
    return tuple(int(p) for p in m.group(0).split(".")) if m else ()


def resolved(line):
    """Return (group:artifact, resolved version) or None."""
    m = COORD.search(line)
    if not m:
        return None
    module = f"{m.group(1)}:{m.group(2)}"
    rest = line[m.start(3):]
    if "->" in rest:
        version = rest.split("->", 1)[1].split()[0]
    elif rest.startswith("{"):
        version = rest[: rest.find("}") + 1] if "}" in rest else rest
    else:
        version = m.group(3)
    return module, version


def main(paths):
    bad = []
    for path in paths:
        print(f"== {path}")
        with open(path, encoding="utf-8", errors="replace") as fh:
            for raw in fh:
                line = raw.rstrip()
                if not WATCH.search(line):
                    continue
                print("  " + line)
                if line.endswith("(n)"):
                    continue
                hit = resolved(line)
                if not hit or hit[0] not in MINIMUMS:
                    continue
                module, version = hit
                floor = MINIMUMS[module]
                if numeric(version) < numeric(floor):
                    bad.append(f"{path}: {module}:{version} < {floor}")
    if bad:
        print("\nVulnerable versions resolved:")
        for b in sorted(set(bad)):
            print(f"::error::{b}")
        return 1
    print("\nOK: no watched package resolves below its patched version.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
