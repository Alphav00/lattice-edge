# Phi graph and terminal view

This note rebuilds the Phi graph and terminal (TUI) part of the stack on the current `main`. The
earlier branch and its files were lost with a cloud workspace, so the code here is written again
from the surviving contract.

## The contract

A node has seven input fields and nothing else:

| Field | Rule |
|---|---|
| `id` | `^[a-z0-9][a-z0-9._-]{0,63}$`, unique in the document |
| `name` | 1 to 128 characters, not blank |
| `module` | dot-separated lowercase words, for example `proofs` or `gate.core` |
| `layer` | `algebraic_seed` or `analytic_wave` |
| `heartbeats` | 0 to 1,000,000,000 |
| `expr_bytes` | 0 to 1,000,000,000 |
| `deps` | at most 512 unique ids of downstream nodes |

`deps` lists downstream dependents. The edge goes from the node to each id in its `deps`.

## Derived values

- `fan_out` is the size of `deps`. `fan_in` counts the nodes that name this node in `deps`.
- `proof_density` is `heartbeats / max(expr_bytes, 1)`. It is never infinite.
- `tier` uses half-open bands: `T0_DORMANT` under 0.01, `T1_SPARSE` under 0.10, `T2_NOMINAL` under
  1.00, `T3_DENSE` from 1.00.
- `boundary_leak` counts incident leak edges. A leak counts for both endpoints.
- A leak is a wave-to-seed edge only. A seed-to-wave edge is normal.
- `rank` keeps the layers apart. Seeds rank by their longest path from a seed source, `R_seed` is
  the longest seed path, and waves rank at `R_seed + 1` plus their longest wave-local path. Leak
  edges never change a rank.
- `cone(n)` holds the ancestors, the descendants and `n`.

## Errors

`E_SCHEMA_INVALID`, `E_DUPLICATE_ID`, `E_UNKNOWN_DEP`, `E_SELF_DEP`, `E_CYCLE_DETECTED`. A failed
parse holds every error it found and builds no graph.

## Code

- `core/src/main/kotlin/dev/lattice/edge/graph/PhiGraphContract.kt` holds the input, the layers,
  the tiers, the errors and the parser.
- `core/src/main/kotlin/dev/lattice/edge/graph/PhiGraph.kt` holds the derived graph: edges, leaks,
  fan-in, ranks, cones and lanes.
- `tui/src/main/kotlin/dev/lattice/edge/tui/PhiTui.kt` draws the lanes as text.

## Run it

```sh
./gradlew :core:test :tui:test
./gradlew :tui:run
```

The terminal view shows one line per node with the tier badge, the in and out counts and the proof
density. A leak is marked on both endpoints and listed again under the lanes. No colour is needed to
read a tier or a leak.
