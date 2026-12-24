# Board Artifact Contracts (v0.1.0)

Seat: `Gemini-L8`  
Lane: `L8 · #470`  
Schema: `schemas/board-graph/lattice-edge.board-graph.v0.1.0.schema.json` (JSON Schema Draft 2020-12)

## Scope

This contract defines the closed schema and pure-Kotlin validator (`BoardGraphValidator`) for Lattice Edge board-shaped execution graphs where every node consumes and produces a typed artifact, executes under a registered enabled seat, emits a verifiable receipt, and respects a bounded graph budget.

## Closed Enums

- **`ArtifactType`**: `NONE`, `WORK_ORDER`, `DECISION`, `CHOICE`, `WEBPAGE`, `APP`, `GAME`
- **`NodeType`**: `START`, `WORK_ORDER_GEN`, `DECIDE`, `CHOICE_GATE`, `BUILD_WEBPAGE`, `BUILD_APP`, `BUILD_GAME`, `TERMINAL`

## Daphne's Required Additions

1. **`receipt_id` wired into node contracts**: Every node requires `receipt_id` (`^rcpt_[a-z0-9_-]{6,64}$`), which must resolve to an entry in `receipts` whose `producer_seat` matches the node's `seat`. Artifacts link both `producer_node_id` and `receipt_id` back to their producing node.
2. **Seat registry defined (`seats`)**: Root-level map keyed by seat ID (`^[a-z][a-z0-9_-]{1,31}$`) containing `{ role, label, enabled }`. Nodes must reference a registered and enabled seat; receipt `producer_seat` must exist in `seats`.
3. **Budget fields on the graph shape (`budget`)**: Root-level `{ max_nodes >= 1, max_edges >= 0, max_total_iterations >= 1, max_wall_time_ms >= 1000 }`. The validator enforces node count, edge count, and total declared loop `max_iterations` against these bounds.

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
