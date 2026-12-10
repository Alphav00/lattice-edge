# C03Rc.Eng: system-instruction DAG view (corrected spec, v1.1 draft)

- **Status:** Draft. Not built. Nothing in this file has been checked against a running build.
- **Target:** Lattice Edge, the Kotlin Android app in this repo (Pixel 10, Jetpack Compose). There is no macOS client.
- **Supersedes:** the pasted "C03Rc.Eng Complete Technical Specification" (v1.0). Section 7 lists every change.
- **Reference:** cite this file by its commit SHA. The v1.0 "Doc Hash" was a name, not a hash, and is dropped.

## Summary

This spec describes a read-only view that draws the 12-key macro bundle as a layered dependency graph, with per-node metrics, a leak overlay for gate failures, and an accessible palette. It reuses the gates that already exist on `main` (`MacroBundleGate.kt`, `scripts/verify_zp_gate.py`, `scripts/verify_macro_gate.py`) instead of defining new ones. Parts that `main` does not have yet are marked **Proposed**.

---

## 1. Input and derived metrics

### 1.1 Layers: spec names and repo names

The spec's two layers are the two layers the macro gate already enforces. The view uses the repo's wire names; the spec names are display aliases only.

| Spec alias | Wire name (`layer`) | `rank_anchor` | Role |
| :--- | :--- | :--- | :--- |
| `algebraic_seed` | `Context` | `context_get` | Foundation. Rank 0. Provides to waves. |
| `analytic_wave` | `Retrospective Coherence` | `hypo_cognition` | Consumer. Rank 1 and up. |

### 1.2 Input schema

The view reads a bundle that has already passed `MacroBundleValidator` (schema: [`macro-bundle.v1.schema.json`](macro-bundle.v1.schema.json)). The v1.0 standalone graph schema is dropped because it duplicated that schema with a different id pattern and layer enum. One field the bundle lacks is added as an optional sidecar:

**Proposed:** `heartbeats` (integer, minimum 0) per `macro_id`, supplied by the app's run log, not by the signed bundle. A node with no recorded heartbeats uses `heartbeats = 0`.

Field mapping: `id` → `macro_id`, `name` → `label`, `module`, `layer`, `expr_bytes`, `deps` are unchanged.

### 1.3 Edges and drawing direction

- **Dependency edge:** `E = {(u, v) | v ∈ deps(u)}`. The pair is written consumer first: `u` depends on `v`; `v` provides to `u`.
- **Drawing direction:** every edge is drawn **provider → consumer**, so the arrowhead sits on the node that depends. v1.0 never stated this, which is why its diagram read both ways.
- Under this rule a normal edge points **down** (lower-rank provider to higher-rank consumer), a seed-to-seed edge runs **sideways** inside rank 0, and a leak edge points **up** (wave provider to seed consumer).

### 1.4 Rank

- Seeds (`Context`) are fixed at rank 0. Seed-to-seed edges stay inside rank 0.
- Waves (`Retrospective Coherence`): `rank(n) = 1 + max(rank(v) for v in deps(n))`, and `rank(n) = 1` when `deps(n)` is empty (v1.0 left the empty case undefined).
- A leak edge (seed depends on wave) is ignored for ranking, so the seed stays at rank 0.

### 1.5 Metrics (per node n)

| Metric | Formula | Notes |
| :--- | :--- | :--- |
| `fan_out(n)` | `|deps(n)|` | Providers n depends on. |
| `fan_in(n)` | `|{u : n ∈ deps(u)}|` | Consumers that depend on n. |
| `proof_density(n)` | `heartbeats(n) / max(expr_bytes(n), 1)` | Unchanged. |
| `tune_in(n)` | `Σ proof_density(v)` for v in deps(n) | 0 when deps is empty. |
| `drop_out(n)` | `expr_bytes(n) / (heartbeats(n) + fan_out(n) + 1)` | Denominator is always ≥ 1. |
| `boundary_leak(n)` | count of v in deps(n) where layer(n) = `Context` and layer(v) = `Retrospective Coherence` | **Integer**, not "boolean or integer". A node leaks when the count is ≥ 1. |
| `latent_skid(n)` | `Σ max(0, |rank(n) − rank(v)| − 1)` for v in deps(n) | **Fixed.** v1.0 put the −1 outside the sum, so a node with no deps scored −1 and a node with k adjacent deps scored k − 1. Now each edge adds only the ranks it skips, and the minimum is 0. |
| `threshold_tier(n)` | Tier 1 if pd ≥ 0.80; Tier 2 if 0.30 ≤ pd < 0.80; Tier 3 if pd < 0.30 | Unchanged. |

### 1.6 Worked example (script-computed)

Graph: n1 seed (no deps); n2 seed, deps n1 and n4 (a leak); n3 wave, deps n1; n4 wave, deps n3.

This example tests the metric formulas only. It cannot pass `MacroBundleValidator` (4 slots, not 12, and the n2 leak is a `VR-05` hard stop), so it is used as a pure unit-test fixture, never as a bundle.

| Node | layer | heartbeats | expr_bytes | rank | fan_in | fan_out | proof_density | tune_in | drop_out | boundary_leak | latent_skid (v1.0 → v1.1) | tier |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: | :--- |
| n1 | Context | 40 | 50 | 0 | 2 | 0 | 0.800 | 0 | 1.220 | 0 | −1 → 0 | Tier 1 |
| n2 | Context | 12 | 30 | 0 | 0 | 2 | 0.400 | 0.850 | 2.000 | 1 | 1 → 1 | Tier 2 |
| n3 | Retrospective Coherence | 20 | 80 | 1 | 1 | 1 | 0.250 | 0.800 | 3.636 | 0 | 0 → 0 | Tier 3 |
| n4 | Retrospective Coherence | 5 | 100 | 2 | 1 | 1 | 0.050 | 0.250 | 14.286 | 0 | 0 → 0 | Tier 3 |

n1 shows the bug: a source node no longer scores −1. n2's leak edge to n4 skips one rank (0 to 2), so its skid is 1.

---

## 2. Layout

### 2.1 Bands and clustering

- Rank 0 is the seed band; each rank ≥ 1 is a wave band.
- Within a band, nodes are grouped by `module` prefix (dot-separated), then ordered by a 4-pass median-barycenter sweep. Ties break on `macro_id` ascending.
- **Proposed:** none of this layout exists on `main` yet.

### 2.2 Leak edges

A leak cannot reach a normal view on `main`: `MacroBundleValidator` returns `HardStop` with `VR-05 / ERR_BOUNDARY_LEAK` and the bundle is not loaded. So leak rendering belongs to the **gate hard-stop overlay** (see [`ui/overlay_c_gate_hard_stop_olympus.html`](ui/overlay_c_gate_hard_stop_olympus.html)). That file is a static mockup with a gate matrix and no graph; drawing the rejected draft there is **Proposed**.

In that overlay:

- **No re-ranking.** A leak does not move the seed down or the wave up.
- **Path.** A leak edge (u = seed that depends, v = wave that provides) is drawn as an upward cubic Bezier **from the right port of the wave v up to the right port of the seed u**, arrowhead on u. (v1.0 said "from the dependent node u up to the target seed v", which named the wave as the seed and ran the arc downward.)
- **Look.** Dashed stroke (6 on, 4 off), 2dp wide, in the fault token (section 3.3), with a `[LEAK]` text badge at the midpoint. v1.0 gave two different dash patterns (`5,5` in prose, `6,4` in CSS); 6/4 is kept.
- **Count.** `main` stops at the first leak it finds and names one node in `failingIds`. **Proposed:** collect every leaking edge before stopping, so the overlay can show `boundary_leak(n) > 1`.

### 2.3 Selection (touch)

The target is a phone, so there is no hover. Tapping a node selects it: nodes and edges outside its ancestor and descendant cones drop to 15% alpha; the cones stay at 100%. Tapping empty space clears the selection.

---

## 3. Type and color

### 3.1 Type

Use the repo's type scale in [`design-tokens.json`](design-tokens.json) (`InstrumentTypography`, `CodeStyle`). The v1.0 font stacks were CSS for desktop browsers and do not apply to an Android build. Metric columns use tabular figures.

### 3.2 Contrast, recomputed

Every ratio below was computed with the WCAG 2.x relative-luminance formula (appendix A), against the stated background. Text needs **4.5:1** (SC 1.4.3). UI parts and graphics that are needed to identify something need **3:1** (SC 1.4.11). Per the [W3C Understanding page for 1.4.11](https://www.w3.org/WAI/WCAG22/Understanding/non-text-contrast.html), a border that is not needed to identify a component is not required to meet 3:1, and ratios are not rounded up.

**Light theme, background `#F9FAFB`**

| Token | v1.0 hex | v1.0 claimed | Actual | Need | Result | v1.1 hex | v1.1 ratio |
| :--- | :--- | ---: | ---: | ---: | :--- | :--- | ---: |
| text-primary | `#111827` | 17.5 | 16.98 | 4.5 | pass, claim wrong | `#111827` | 16.98 |
| text-secondary | `#4B5563` | 9.2 | 7.23 | 4.5 | pass, claim wrong | `#4B5563` | 7.23 |
| accent-primary | `#1E40AF` | 6.8 | 8.35 | 3.0 | pass, claim wrong | `#1E40AF` | 8.35 |
| accent-secondary | `#6D28D9` | 6.5 | 6.80 | 3.0 | pass, claim wrong | `#6D28D9` | 6.80 |
| border-subtle | `#D1D5DB` | 3.2 | **1.41** | decorative | claim wrong | `#D1D5DB` | 1.41 (decorative only) |
| border-normal | `#9CA3AF` | 4.5 | **2.43** | 3.0 | **FAIL** | `#6B7280` | 4.63 |
| alert-leak | `#D21C38` | 5.1 | 5.07 | 4.5 (badge text) | pass | `#D21C38` | 5.07 |
| tier-1-color | `#15803D` | 5.3 | 4.80 | 4.5 (glyph text) | pass, claim wrong | `#15803D` | 4.80 |

**Dark theme, background `#111827`**

| Token | v1.0 hex | v1.0 claimed | Actual | Need | Result | v1.1 hex | v1.1 ratio |
| :--- | :--- | ---: | ---: | ---: | :--- | :--- | ---: |
| text-primary | `#F9FAFB` | 17.5 | 16.98 | 4.5 | pass, claim wrong | `#F9FAFB` | 16.98 |
| text-secondary | `#9CA3AF` | 4.8 | 6.99 | 4.5 | pass, claim wrong | `#9CA3AF` | 6.99 |
| accent-primary | `#3B82F6` | 4.6 | 4.82 | 3.0 | pass, claim wrong | `#3B82F6` | 4.82 |
| accent-secondary | `#A78BFA` | 5.1 | 6.52 | 3.0 | pass, claim wrong | `#A78BFA` | 6.52 |
| border-subtle | `#374151` | 3.1 | **1.72** | decorative | claim wrong | `#374151` | 1.72 (decorative only) |
| border-normal | `#6B7280` | 4.1 | 3.67 | 3.0 | pass, claim wrong | `#6B7280` | 3.67 |
| alert-leak | `#EF4444` | 4.5 | 4.71 | 4.5 (badge text) | pass, claim wrong | `#EF4444` | 4.71 |
| tier-1-color | `#22C55E` | 4.7 | 7.79 | 4.5 (glyph text) | pass, claim wrong | `#22C55E` | 7.79 |

Rules that come with the fix:

- `border-subtle` is a decorative divider only. It may never be the only cue that marks a node card, a tier or a leak; those use `border-normal` or stronger plus the shape and glyph cues in 3.4.
- `border-normal` light changes to `#6B7280`, the same gray the dark theme already uses.
- 15 of the 16 v1.0 ratio claims were off by more than 0.05; only light `alert-leak` (5.1 claimed, 5.07 actual) was right.
- The Pantone names in v1.0 are nearest-match labels with no source given. They are kept off this table until someone checks them against a Pantone reference.

### 3.3 Build from the repo tokens

`main` already ships a token file with the same roles. Build the view from it rather than adding a second palette. Ratios below are against each theme's base canvas (`paper-50 #F7F8FA`, `slate-950 #0F1115`).

| Role | Light token | Light ratio | Dark token | Dark ratio |
| :--- | :--- | ---: | :--- | ---: |
| text-primary | `ink-950 #11141A` | 17.35 | `slate-50 #EEF1F6` | 16.69 |
| text-secondary | `ink-700 #4A5363` | 7.30 | `slate-300 #A7B0C0` | 8.65 |
| accent-primary | `cobalt-700 #0B57D0` | 6.01 | `cobalt-400 #5EA2FF` | 7.28 |
| border-normal (3:1) | `ink-500 #737D8F` | 3.91 | `slate-500 #626F86` | 3.72 |
| border-subtle (decorative) | `paper-350 #C5CCD8` | 1.52 | `slate-700 #2B313D` | 1.45 |
| alert-leak (fault) | `rose-700 #BE123C` | 5.91 | `rose-400 #FB7185` | 7.02 |
| tier-1 (local signal) | `emerald-800 #065F46` | 7.23 | `emerald-400 #34D399` | 9.83 |

### 3.4 Not by color alone

- Seed card: square corners, solid border, `◆` glyph. Wave card: rounded corners, double border, `∿` glyph.
- Tier 1: solid border and `✓✓`. Tier 3: dotted border and `⚠`. Tier 2: plain border, no glyph.
- Leak: dashed stroke plus the `[LEAK]` text badge.

---

## 4. Gates: what `main` already has

v1.0 restated placeholder regexes and invented a cycle code. The source of truth is the code; this table maps each v1.0 gate onto it.

| v1.0 gate | On `main` | Where | Gap |
| :--- | :--- | :--- | :--- |
| A-01 schema | Yes | `MacroBundleValidator` (`VR-01` codes), `scripts/verify_macro_gate.py` with `jsonschema` | Sidecar `heartbeats` file has no schema yet (Proposed). |
| A-02 cycle | Yes | `VR-02`: `ERR_CYCLE_DETECTED`, `ERR_SELF_LOOP`, `ERR_UNRESOLVED_DEP`, `ERR_DEP_INVALID` | v1.0's `ERR_CYCLE` renamed to `ERR_CYCLE_DETECTED`. Only the Python mirror (`verify_macro_gate.py`) has a cycle test; the Kotlin validator has none for these codes. |
| A-03 rank lock | Partly | `VR-02 / ERR_RANK_ANCHOR_MISMATCH` ties layer to anchor | Layout rank lock is part of the unbuilt view. |
| A-04 leak | Gate yes, drawing no | `VR-05 / ERR_BOUNDARY_LEAK` | Overlay arc and all-leaks collection (2.2) are Proposed. Only the Python mirror has a leak test; the Kotlin validator has none. |
| A-05 contrast | No | none | **Proposed:** a test that recomputes section 3.3 from `design-tokens.json` with the appendix A formula. |
| A-06 placeholders | Yes | Static: `scripts/verify_zp_gate.py` (ZP-01, 02, 03, 05, 06; runs in `macro-gate-ci.yml`). Runtime: `ZeroPlaceholderGate.scanText` on each `prompt_template` and `label`; ZP-04 blank dispatch | v1.0's template rule allowed no dot inside braces; `main` allows dots. `main` wins. |
| A-07 AST | No | none | Proposed. v1.0's React `useMemo` example becomes Compose `remember(macros) { macros.sumOf { it.exprBytes } }`. |
| A-08 export | No | none | Proposed: SVG, CSV and TeX export of the view. |

`verify_zp_gate.py` scans `core/src/main`, `app/src/main`, `scripts/` and `docs/*.schema.json`. It does not scan Markdown, so this file is outside it; it is still written to pass its patterns (no marker words, no three-dot stubs, no double-brace templates).

v1.0's DOM smoke steps (CSS classes, click on a DOM node) do not apply to Compose. **Proposed** equivalents: a pure Kotlin unit test of the 1.6 metrics, and a Compose UI test on a valid 12-slot, leak-free bundle that asserts 12 nodes, taps one and asserts it is selected and nodes outside its cones are dimmed.

---

## 5. Acceptance checklist

| ID | Check | Pass when | Exists on `main`? |
| :--- | :--- | :--- | :--- |
| A-01 | Bundle schema | `verify_macro_gate.py` passes | Yes |
| A-02 | Cycle, self-loop, unresolved dep | `verify_macro_gate.py` `test_08_cyclic_deps_hard_stop` passes | Yes (cycle); self-loop and unresolved-dep have no test yet |
| A-03 | Seeds at rank 0 | Layout test: every `Context` node has rank 0 | No |
| A-04 | Leak | `verify_macro_gate.py` `test_09_boundary_leak_hard_stop` passes for any node with `boundary_leak ≥ 1`; overlay draws the arc wave → seed, upward, dashed, badged | Gate yes (Python test only), overlay no |
| A-05 | Contrast | Every 3:1 and 4.5:1 row in 3.3 recomputes to at least its threshold | No |
| A-06 | Placeholders | `verify_zp_gate.py` prints `STATIC_GATE_VIOLATIONS=0` | Yes |
| A-07 | No hardcoded totals | Totals come from the loaded macros | No |
| A-08 | Export | SVG, CSV, TeX open without errors | No |
| A-09 | latent_skid floor | Pure metrics unit test: no node has `latent_skid < 0` and the 1.6 table recomputes exactly | No |

Reviewer checks (by an agent or person who did not write the change): layout does not move when a leak is introduced; the view stays readable under protanopia, deuteranopia and tritanopia simulation; both themes meet 3.3.

---

## 6. Open items

1. `heartbeats` source: the sidecar run-log field is a proposal; Chi decides where it comes from.
2. The tier thresholds (0.30, 0.80 heartbeats per byte) have no stated basis. Kept as written.
3. Pantone names need a check against a Pantone reference before they appear again. That includes the `com.pantone` names already in `design-tokens.json`.

## 7. Changes from v1.0

- Target platform: Android (Kotlin, Compose), not a macOS desktop client. Hover became tap.
- Status: "Verified & Released" became Draft. Nothing in the repo backed the old status.
- Layers mapped to the repo's `Context` and `Retrospective Coherence`; standalone schema replaced by the existing bundle schema plus a proposed `heartbeats` sidecar.
- Drawing direction stated (provider → consumer). Leak arc now runs from the wave up to the seed; dash pattern unified to 6/4.
- `boundary_leak` is an integer; A-04 checks `≥ 1`, not `== true`.
- `latent_skid` clamps each edge at 0; empty wave rank defined as 1.
- All 16 contrast ratios recomputed; light `border-normal` changed to `#6B7280`; `border-subtle` marked decorative; repo token mapping added.
- Gates mapped to `main`; restated regexes removed; `ERR_CYCLE` renamed to `ERR_CYCLE_DETECTED`.

---

## Appendix A: contrast formula

```python
def lin(c):
    c /= 255
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4

def luminance(hex_color):
    h = hex_color.lstrip("#")
    r, g, b = (int(h[i:i + 2], 16) for i in (0, 2, 4))
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)

def contrast(a, b):
    hi, lo = sorted((luminance(a), luminance(b)), reverse=True)
    return (hi + 0.05) / (lo + 0.05)

assert round(contrast("#9CA3AF", "#F9FAFB"), 2) == 2.43
assert round(contrast("#6B7280", "#F9FAFB"), 2) == 4.63
```
