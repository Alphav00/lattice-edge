# Board Artifact Contracts (v0.1.0)

Seat: `Gemini-L8`  
Lane: `L8 · #470`  
Schema: `schemas/board-graph/lattice-edge.board-graph.v0.1.0.schema.json` (JSON Schema Draft 2020-12)

## Scope

This contract defines the closed schema and pure-Kotlin validator (`BoardGraphValidator`) for Lattice Edge board-shaped execution graphs where every node consumes and produces a typed artifact, executes under a registered enabled seat, emits a unique verifiable receipt, and respects a bounded graph budget with hard ceilings.

## Closed Enums

- **`ArtifactType`**: `NONE`, `WORK_ORDER`, `DECISION`, `CHOICE`, `WEBPAGE`, `APP`, `GAME`
- **`NodeType`**: `START`, `WORK_ORDER_GEN`, `DECIDE`, `CHOICE_GATE`, `BUILD_WEBPAGE`, `BUILD_APP`, `BUILD_GAME`, `TERMINAL`

## Hard Limits & Parity (JSON Schema ↔ Kotlin)

| Constraint | Value |
|---|---|
| Pre-parse raw UTF-8 payload cap | `262,144` bytes (`PAYLOAD_TOO_LARGE`) |
| `nodes` / `budget.max_nodes` | `1..64` |
| `edges` / `budget.max_edges` | `0..128` |
| `budget.max_total_iterations` / `loop.max_iterations` | `1..32` |
| `budget.max_wall_time_ms` | `1,000..600,000` ms |
| `seats.*.role`, `seats.*.label`, `loop.label` | `1..64` chars |
| `loop.termination_condition` | `1..256` chars |
| `receipts.*.recorded_at_iso` | ISO-8601 `YYYY-MM-DDTHH:MM:SS(.frac)?(Z|±HH:MM)`, `20..64` chars |

## Daphne's 3 Required Additions

1. **`receipt_id` wired into node contracts**: Every node requires a unique `receipt_id` (`^rcpt_[a-z0-9_-]{6,64}$`), resolved against `receipts` with `receipt.producer_seat == node.seat`. Receipt reuse across nodes fails with `DUPLICATE_RECEIPT_USAGE`. Unreferenced receipts fail with `ORPHAN_RECEIPT`. Every producing node (`artifact_out != NONE`) must have **exactly 1** entry in `artifacts` (`MISSING_ARTIFACT` / `DUPLICATE_ARTIFACT_FOR_PRODUCER`).
2. **Seat registry defined (`seats`)**: Root-level map keyed by seat ID (`^[a-z][a-z0-9_-]{1,31}$`) containing `{ role, label, enabled }`. Nodes must reference a registered and enabled seat; receipt `producer_seat` must exist in `seats`.
3. **Budget fields on the graph shape (`budget`)**: Root-level `{ max_nodes, max_edges, max_total_iterations, max_wall_time_ms }` with the hard ceilings above. Node count, edge count, and `Long`-summed declared loop `max_iterations` are always enforced. **`max_wall_time_ms` semantics:** enforced at runtime when `elapsedWallTimeMs` is passed to `validateJson(..., elapsedWallTimeMs = ...)`; when omitted (static pre-run validation), the field is bounds-checked and declarative only in v0.1.0.

## Graph Shape & Duplicate-Key Rules

- **Duplicate JSON keys:** A pre-parse lexer scans every object nesting depth and rejects any repeated key with `DUPLICATE_JSON_KEY` before `kotlinx.serialization` parses the payload.
- **Standalone subgraphs vs full journeys:** Multiple `START` nodes are always rejected (`MULTIPLE_START_NODES`). By default (`requireFullJourney = false`), standalone subgraph fragments (without `START`/`TERMINAL`) are intentionally allowed in v0.1.0 so contract and cycle rules can be validated on isolated fragments. Passing `requireFullJourney = true` enforces exactly 1 `START`, >= 1 `TERMINAL`, and full reachability from `START`.

## Loop-Edge Shape

Cycles are forbidden in the base graph. A cycle is permitted **only** when broken by an explicit `loop` declaration on an edge:

```json
"loop": {
  "label": "revise_work_order",
  "max_iterations": 2,
  "termination_condition": "decision.approved == true"
}
```

The validator strips edges carrying a valid `loop` declaration and runs topological sorting on the remaining edges; any remaining cycle fails with `UNDECLARED_CYCLE`.

## Pixel 10 Gates (Not Verified Here)

- **Pixel 10 rendering**: On-device board-game surface rendering is a Pixel 10 gate. No emulator claims are made.
- **End-to-end device artifact chain**: Running `work order -> decision -> webpage` end-to-end on Pixel 10 hardware is a Pixel 10 gate.
