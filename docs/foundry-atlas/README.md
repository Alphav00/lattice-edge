# Phase 0A — Foundry Atlas State Vector Schema (`PROPOSED`)

Status: **`PROPOSED`** (dictionary status **`UNRESOLVED_PENDING_CANONICAL_FOUNDRY_DICTIONARY`**).

## Scope Boundaries
- **Included (Phase 0A only):**
  - `foundry-atlas-state.schema.json`: strict JSON Schema Draft 2020-12 contract (`2026.12.0-v1.0.0`, `additionalProperties: false`, 6 divisions × 12 facets = 72 `UNRESOLVED` slots, explicit `NOT_RUN`/`MISSING`/`INVALID` vs `OBSERVED`, zero silent zero-substitution, deterministic provenance only).
  - `foundry_atlas_state.py`: matching Pydantic v2 (`extra="forbid"`, `strict=True`, `frozen=True`) implementation, `ImportValidator.kt` boundary helper (`MAX_BYTES = 262144`, forbidden cloud/permission keys), and `GATE_01`–`GATE_06` manifest evaluator.
  - `phase0a-projection-manifest.json`: 13-element disjoint partition (`3 + 3 + 7 = 13`) with 72/72 `NOT_RUN` nullity.
  - `validation-fixtures.json`: valid baseline all-`NOT_RUN` 72-facet state vector plus 8 schema negative controls and 7 projection negative controls (including `NEG_PROJ_03_IMPLICIT_ZERO_SUBSTITUTION`).
  - `verify_phase0a.py`: executable Python verification suite producing PASS/FAIL receipts and SHA-256 checksums.
  - `requirements.txt`: pinned Python runtime dependencies (`jsonschema==4.26.0`, `pydantic==2.14.0`) for clean-environment reproducibility.
- **Excluded (not built here):**
  - Phase 0B analyzer
  - Phase 0C falsification engine
  - Phase 1 interactive Atlas UI
  - 72 facet definitions (not invented; preserved as `UNRESOLVED`)
- **Strict Separation:**
  - Kept strictly separate from `lattice-edge-prompts-foundry-v1.2.1.json`.
  - Respects `core/src/main/kotlin/dev/lattice/edge/ime/ImportValidator.kt` (`package dev.lattice.edge.ime`, `object ImportValidator`, verified on `main` @ `0ab9678ba665713f97315eaa685c06fdb2545f99`): `MAX_BYTES = 262144`, strict UTF-8, forbidden legacy cloud keys `cloud_rules`, `never_ai_packages`, `allow_cloud_everywhere`, `allowCloudEverywhere`, `cloud_everywhere`.
- **Self-Test Hook Note:**
  - `app/src/debug/kotlin/dev/lattice/edge/selftest/DebugSelfTestBaseline.kt` is held untouched in this pass pending L1 (`#471`) sequencing per Daphne's ruling on `#462#issuecomment-8020149741`.

## Clean-Environment Verification
```bash
python3 -m pip install -r docs/foundry-atlas/requirements.txt
python3 docs/foundry-atlas/verify_phase0a.py
```
