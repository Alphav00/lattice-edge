#!/usr/bin/env python3
"""Check that the lab testbed page runs and matches the Kotlin fixture.

1. The constants block in the page must match fixtures/tesseract/TesseractConstants.kt.
2. The physics block must run in Node with no error.
3. The page physics must agree with a direct reading of the fixture constants:
   the static corners, the edge list, and a 2 s trace.

Usage:
  python tools/tesseract_lab_check.py
"""
import json
import pathlib
import subprocess
import sys
import tempfile

import tesseract_sync as sync_tool

ROOT = pathlib.Path(__file__).resolve().parents[1]
HTML = ROOT / "docs/lab/hexcore-tesseract-testbed.html"
PHYSICS_BEGIN = "// BEGIN TESSERACT PHYSICS"
PHYSICS_END = "// END TESSERACT PHYSICS"

NODE = r"""
const fs = require('fs');
const physics = fs.readFileSync(process.argv[2], 'utf8');
const fixture = JSON.parse(fs.readFileSync(process.argv[3], 'utf8'));
const { TESSERACT, TesseractAttractor } = new Function(physics + '\nreturn { TESSERACT, TesseractAttractor };')();

const problems = [];
for (const [name, value] of Object.entries(fixture)) {
  if (!(name in TESSERACT)) { problems.push('missing constant ' + name); continue; }
  const want = new Function('return (' + value + ');')();
  if (TESSERACT[name] !== want) problems.push(name + ' page=' + TESSERACT[name] + ' fixture=' + want);
}
for (const name of Object.keys(TESSERACT)) {
  if (!(name in fixture)) problems.push('extra constant ' + name);
}

const corners = TesseractAttractor.staticCorners();
if (corners.length !== TESSERACT.BODY_COUNT * 3) problems.push('corners length ' + corners.length);
for (const v of corners) if (!Number.isFinite(v)) problems.push('corner not finite');

const edges = TesseractAttractor.EDGES;
if (edges.length !== TESSERACT.EDGE_COUNT * 2) problems.push('edge count ' + edges.length / 2);

// 2 s of simulated time at 60 fps, then a bounded, finite frame.
const a = new TesseractAttractor();
const pos = new Float64Array(TESSERACT.BODY_COUNT * 3);
for (let i = 0; i < 120; i++) a.advance(1.0 / 60.0);
a.copyPositions(pos);
let maxR = 0;
for (let i = 0; i < TESSERACT.BODY_COUNT; i++) {
  const x = pos[i * 3], y = pos[i * 3 + 1], z = pos[i * 3 + 2];
  if (!Number.isFinite(x) || !Number.isFinite(y) || !Number.isFinite(z)) problems.push('body ' + i + ' not finite');
  maxR = Math.max(maxR, Math.sqrt(x * x + y * y + z * z));
}
if (maxR > 3.0) problems.push('body escaped the wall: r=' + maxR.toFixed(3));

// The drive must move the bodies: the trace is not the static corners.
let moved = 0;
for (let i = 0; i < pos.length; i++) moved = Math.max(moved, Math.abs(pos[i] - corners[i]));
if (moved < 1e-3) problems.push('bodies did not move');

// A bad time must leave the frame unchanged.
const before = Float64Array.from(pos);
a.advance(0.0);
a.advance(-1.0);
a.advance(NaN);
a.copyPositions(pos);
for (let i = 0; i < pos.length; i++) if (pos[i] !== before[i]) { problems.push('no-op input moved the frame'); break; }

console.log(JSON.stringify({
  problems,
  constants: Object.keys(fixture).length,
  edges: edges.length / 2,
  maxR,
  moved,
}));
"""


def page_block(html, begin, end):
    a = html.find(begin)
    b = html.find(end)
    if a < 0 or b < 0 or b < a:
        raise SystemExit(f"Markers not found: {begin}")
    return html[a:b + len(end)]


def main():
    # 1. The generated block must match the fixture.
    proc = subprocess.run(
        [sys.executable, str(ROOT / "tools/tesseract_sync.py"), "--check"],
        capture_output=True,
        text=True,
    )
    if proc.returncode != 0:
        print(proc.stdout.strip() or proc.stderr.strip())
        return 1

    # 2. Run the physics block in Node.
    fixture = dict(sync_tool.kotlin_constants(sync_tool.KOTLIN.read_text(encoding="utf-8")))
    physics = page_block(HTML.read_text(encoding="utf-8"), PHYSICS_BEGIN, PHYSICS_END)
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        (tmp / "physics.js").write_text(physics, encoding="utf-8")
        (tmp / "fixture.json").write_text(json.dumps(fixture), encoding="utf-8")
        (tmp / "run.js").write_text(NODE, encoding="utf-8")
        proc = subprocess.run(
            ["node", str(tmp / "run.js"), str(tmp / "physics.js"), str(tmp / "fixture.json")],
            capture_output=True,
            text=True,
        )
    if proc.returncode != 0:
        print("FAIL  run: the page physics block did not run")
        print(proc.stderr.strip()[:2000])
        return 1
    result = json.loads(proc.stdout.strip().splitlines()[-1])
    if result["problems"]:
        print("FAIL  physics: the page does not match the fixture")
        for p in result["problems"]:
            print("  -", p)
        return 1

    print(
        f"PASS  lab physics: {result['constants']} constants, {result['edges']} edges, "
        f"2 s trace max r={result['maxR']:.3f}, moved={result['moved']:.3f}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
