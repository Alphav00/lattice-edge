"""PROPOSED - Phase 0A Pydantic v2 contract for the 6x12 (72-facet) Foundry Atlas state vector.

Strictly separated from lattice-edge-prompts-foundry-v1.2.1.json and respects
core/src/main/kotlin/dev/lattice/edge/ime/ImportValidator.kt boundaries.
Preserves explicit UNRESOLVED status without inventing the 72 canonical facet definitions.
"""

from __future__ import annotations

import math
import re
from datetime import datetime
from typing import Dict, List, Literal, Optional, Set, Tuple

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

SCHEMA_DRAFT_URL = "https://json-schema.org/draft/2020-12/schema"
SCHEMA_VERSION = "2026.12.0-v1.0.0"
EXCLUDED_PROMPT_FILE = "lattice-edge-prompts-foundry-v1.2.1.json"
IMPORT_VALIDATOR_MAX_BYTES = 262_144

# Mirrors ImportValidator.kt CLOUD_KEYS boundary rules exactly.
FORBIDDEN_CLOUD_KEYS: frozenset[str] = frozenset(
    {
        "cloud_rules",
        "never_ai_packages",
        "allow_cloud_everywhere",
        "allowCloudEverywhere",
        "cloud_everywhere",
    }
)

DIVISION_IDS: Tuple[str, ...] = ("D01", "D02", "D03", "D04", "D05", "D06")
FACET_NUMS: Tuple[str, ...] = tuple(f"F{i:02d}" for i in range(1, 13))
CANONICAL_FACET_IDS: Tuple[str, ...] = tuple(
    f"{div}.{fac}" for div in DIVISION_IDS for fac in FACET_NUMS
)
ALLOWED_MEASUREMENT_SOURCES: frozenset[str] = frozenset(
    {
        "EXTERNAL_DETERMINISTIC_SANDBOX",
        "TRACE_ANALYZER_V1",
        "GUARD_POST_GATE",
    }
)

ObservationState = Literal["NOT_RUN", "MISSING", "INVALID", "OBSERVED"]
MeasurementSource = Literal[
    "EXTERNAL_DETERMINISTIC_SANDBOX",
    "TRACE_ANALYZER_V1",
    "GUARD_POST_GATE",
]

RECORD_ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{2,127}$")
FACET_ID_RE = re.compile(r"^D0[1-6]\.F(0[1-9]|1[0-2])$")
UTC_RFC3339_RE = re.compile(
    r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$"
)


def assert_import_boundary_clean(raw_payload: object, raw_bytes_len: int | None = None) -> None:
    """Rejects ImportValidator.kt forbidden permission/cloud keys and oversized payloads."""
    if raw_bytes_len is not None and raw_bytes_len > IMPORT_VALIDATOR_MAX_BYTES:
        raise ValueError(
            f"Payload exceeds ImportValidator MAX_BYTES ({IMPORT_VALIDATOR_MAX_BYTES}): {raw_bytes_len}"
        )
    if isinstance(raw_payload, dict):
        leaked = FORBIDDEN_CLOUD_KEYS.intersection(raw_payload.keys())
        if leaked:
            raise ValueError(
                f"Import boundary violation: forbidden permission keys present: {sorted(leaked)}"
            )


class BoundaryIsolation(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    isolated_from_prompt_library: Literal[True]
    excluded_prompt_file: Literal["lattice-edge-prompts-foundry-v1.2.1.json"]
    import_validator_max_bytes: Literal[262144]
    forbidden_permission_keys_absent: Literal[True]


class CanonicalDictionaryRef(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    status: Literal["UNRESOLVED_PENDING_CANONICAL_FOUNDRY_DICTIONARY"]
    division_count: Literal[6]
    facets_per_division: Literal[12]
    total_facets: Literal[72]
    dictionary_digest_sha256: Literal["UNKNOWN"]


class ProvenanceMetadata(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    observed_at_utc: str
    model_version: str = Field(min_length=1, max_length=128)
    prompt_version: str = Field(min_length=1, max_length=128)
    tool_version: str = Field(min_length=1, max_length=128)
    guard_version: str = Field(min_length=1, max_length=128)
    measurement_source: MeasurementSource
    llm_self_rating_permitted: Literal[False]
    producer_self_certification_permitted: Literal[False]

    @field_validator("observed_at_utc")
    @classmethod
    def _validate_utc_iso(cls, value: str) -> str:
        if not UTC_RFC3339_RE.match(value):
            raise ValueError("observed_at_utc must be UTC RFC3339 ending in 'Z'")
        datetime.fromisoformat(value.replace("Z", "+00:00"))
        return value


class ExecutionTelemetry(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    executed_facet_ids: List[str]
    external_instrumentation_executed: bool
    implicit_zero_substitutions: Literal[0]

    @field_validator("executed_facet_ids")
    @classmethod
    def _validate_executed_ids(cls, value: List[str]) -> List[str]:
        seen: Set[str] = set()
        for fid in value:
            if not FACET_ID_RE.match(fid):
                raise ValueError(f"Unknown facet id in executed_facet_ids: {fid}")
            if fid in seen:
                raise ValueError(f"Duplicate facet id in executed_facet_ids: {fid}")
            seen.add(fid)
        return value


class FacetSlot(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    facet_id: str
    definition_status: Literal["UNRESOLVED"]
    observation_state: ObservationState
    value: Optional[float | int]
    unit: Literal["UNRESOLVED"]
    range_ref: Literal["UNRESOLVED"]
    normalization_ref: Literal["UNRESOLVED"]
    reason: Optional[str] = Field(default=None, max_length=256)

    @field_validator("facet_id")
    @classmethod
    def _validate_facet_id(cls, value: str) -> str:
        if not FACET_ID_RE.match(value):
            raise ValueError(f"Malformed facet_id: {value}")
        return value

    @model_validator(mode="after")
    def _validate_value_coherence(self) -> "FacetSlot":
        if isinstance(self.value, bool):
            raise ValueError(f"Boolean is not a valid numeric value for {self.facet_id}")
        if self.observation_state in ("NOT_RUN", "MISSING", "INVALID"):
            if self.value is not None:
                raise ValueError(
                    f"Zero/value coercion prohibited: {self.facet_id} in state "
                    f"{self.observation_state} must have value=null, got {self.value!r}"
                )
        elif self.observation_state == "OBSERVED":
            if self.value is None or not isinstance(self.value, (int, float)):
                raise ValueError(
                    f"{self.facet_id} in state OBSERVED must carry a finite number"
                )
            if not math.isfinite(float(self.value)):
                raise ValueError(f"{self.facet_id} numeric value must be finite")
        return self


class SummaryCounts(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    total_facets: Literal[72]
    OBSERVED: int = Field(ge=0, le=72)
    NOT_RUN: int = Field(ge=0, le=72)
    MISSING: int = Field(ge=0, le=72)
    INVALID: int = Field(ge=0, le=72)
    numeric_values_present: int = Field(ge=0, le=72)


class FoundryAtlasState(BaseModel):
    """Strict Phase 0A state-vector contract."""

    model_config = ConfigDict(extra="forbid", strict=True, frozen=True, populate_by_name=True)

    schema_uri: Literal["https://json-schema.org/draft/2020-12/schema"] = Field(alias="$schema")
    schema_version: Literal["2026.12.0-v1.0.0"]
    contract_status: Literal["PROPOSED"]
    record_id: str
    boundary_isolation: BoundaryIsolation
    canonical_dictionary: CanonicalDictionaryRef
    provenance: ProvenanceMetadata
    execution_telemetry: ExecutionTelemetry
    state_vector: Dict[str, Dict[str, FacetSlot]]
    summary_counts: SummaryCounts

    @field_validator("record_id")
    @classmethod
    def _validate_record_id(cls, value: str) -> str:
        if not RECORD_ID_RE.match(value):
            raise ValueError(f"Malformed record_id: {value}")
        return value

    @model_validator(mode="after")
    def _validate_matrix_and_telemetry(self) -> "FoundryAtlasState":
        if tuple(sorted(self.state_vector.keys())) != DIVISION_IDS:
            raise ValueError(
                f"state_vector divisions must be exactly {list(DIVISION_IDS)}, "
                f"got {sorted(self.state_vector.keys())}"
            )
        counts = {"OBSERVED": 0, "NOT_RUN": 0, "MISSING": 0, "INVALID": 0}
        numeric_present = 0
        observed_ids: Set[str] = set()
        executed_set = set(self.execution_telemetry.executed_facet_ids)

        for div in DIVISION_IDS:
            expected_keys = {f"{div}.{fac}" for fac in FACET_NUMS}
            div_map = self.state_vector[div]
            if set(div_map.keys()) != expected_keys:
                extra = sorted(set(div_map.keys()) - expected_keys)
                missing = sorted(expected_keys - set(div_map.keys()))
                raise ValueError(
                    f"Division {div} facet key mismatch: extra={extra}, missing={missing}"
                )
            for key, slot in div_map.items():
                if slot.facet_id != key:
                    raise ValueError(
                        f"Facet key/id mismatch: map key {key} != slot.facet_id {slot.facet_id}"
                    )
                counts[slot.observation_state] += 1
                if slot.value is not None:
                    numeric_present += 1
                if slot.observation_state == "OBSERVED":
                    observed_ids.add(key)

        if not observed_ids.issubset(executed_set):
            unexecuted = sorted(observed_ids - executed_set)
            raise ValueError(
                f"Telemetry mismatch: OBSERVED facets absent from executed_facet_ids: {unexecuted}"
            )
        if counts["OBSERVED"] > 0 and not self.execution_telemetry.external_instrumentation_executed:
            raise ValueError(
                "OBSERVED facets require external_instrumentation_executed=true"
            )
        if (
            self.summary_counts.OBSERVED != counts["OBSERVED"]
            or self.summary_counts.NOT_RUN != counts["NOT_RUN"]
            or self.summary_counts.MISSING != counts["MISSING"]
            or self.summary_counts.INVALID != counts["INVALID"]
            or self.summary_counts.numeric_values_present != numeric_present
        ):
            raise ValueError(
                f"summary_counts mismatch: declared={self.summary_counts.model_dump()}, "
                f"actual={{'counts': {counts}, 'numeric_values_present': {numeric_present}}}"
            )
        if sum(counts.values()) != 72:
            raise ValueError(f"Expected 72 facet slots, got {sum(counts.values())}")
        return self


def evaluate_projection_manifest(manifest: dict) -> dict[str, dict[str, str]]:
    """Evaluates Phase 0A gates GATE_01..GATE_06 against a projection manifest.

    Returns a mapping from gate_id -> {'status': 'PASS'|'FAIL', 'disposition': ..., 'detail': ...}.
    """
    results: dict[str, dict[str, str]] = {}

    inv_registry = manifest.get("phase0a_invariant_registry", {})
    part = manifest.get("partition_summary", {})
    ledger = manifest.get("classification_ledger", [])
    nullity = manifest.get("measurement_nullity_contract", {})
    blocks = manifest.get("source_bundle_inventory", {}).get("blocks", [])

    # GATE_01_PARTITION_COMPLETENESS
    adm = list(part.get("admissible_ids", []))
    unres = list(part.get("unresolved_ids", []))
    quar = list(part.get("quarantined_ids", []))
    unclass = list(part.get("unclassifiable_ids", []))
    expected_ids: list[str] = []
    for blk in blocks:
        expected_ids.extend(blk.get("atomic_element_ids", []))
    expected_set = set(expected_ids)
    adm_s, unres_s, quar_s = set(adm), set(unres), set(quar)
    overlaps = (adm_s & unres_s) | (adm_s & quar_s) | (unres_s & quar_s)
    dup_within = (
        len(adm) != len(adm_s) or len(unres) != len(unres_s) or len(quar) != len(quar_s)
    )
    union_s = adm_s | unres_s | quar_s
    counts = part.get("counts", {})
    counts_ok = (
        counts.get("admissible") == len(adm_s)
        and counts.get("unresolved") == len(unres_s)
        and counts.get("quarantined") == len(quar_s)
        and counts.get("unclassifiable") == len(unclass)
        and part.get("total_elements") == len(expected_set)
    )
    if (
        not overlaps
        and not dup_within
        and not unclass
        and union_s == expected_set
        and counts_ok
    ):
        results["GATE_01_PARTITION_COMPLETENESS"] = {
            "status": "PASS",
            "disposition": "ACCEPTED",
            "detail": f"partition={len(adm_s)}+{len(unres_s)}+{len(quar_s)}={len(union_s)}, overlaps=0",
        }
    else:
        results["GATE_01_PARTITION_COMPLETENESS"] = {
            "status": "FAIL",
            "disposition": "BLOCKED",
            "detail": f"overlaps={sorted(overlaps)}, unclass={unclass}, counts_ok={counts_ok}",
        }

    # GATE_02_STRUCTURAL_ADMISSIBILITY
    admissible_entries = [e for e in ledger if e.get("subspace") == "B_admissible"]
    g2_errors: list[str] = []
    for entry in admissible_entries:
        eid = entry.get("element_id")
        invs = entry.get("mapped_phase0a_invariants", [])
        if not invs or any(i not in inv_registry for i in invs):
            g2_errors.append(f"{eid}:missing_or_unknown_invariant")
        if entry.get("maturity_status") == "INDEPENDENTLY_VERIFIED":
            g2_errors.append(f"{eid}:self_promoted_maturity")
    if not g2_errors:
        results["GATE_02_STRUCTURAL_ADMISSIBILITY"] = {
            "status": "PASS",
            "disposition": "ACCEPTED",
            "detail": f"admissible_checked={len(admissible_entries)}",
        }
    else:
        results["GATE_02_STRUCTURAL_ADMISSIBILITY"] = {
            "status": "FAIL",
            "disposition": "REJECTED",
            "detail": "; ".join(g2_errors),
        }

    # GATE_03_MEASUREMENT_NULLITY
    dims = nullity.get("dimensions", {})
    sc = nullity.get("state_counts", {})
    g3_ok = (
        dims.get("divisions") == 6
        and dims.get("facets_per_division") == 12
        and dims.get("total_facets") == 72
        and sc.get("OBSERVED") == 0
        and sc.get("NOT_RUN") == 72
        and sc.get("MISSING") == 0
        and sc.get("INVALID") == 0
        and nullity.get("numeric_values_present") == 0
        and nullity.get("implicit_zero_substitutions") == 0
        and nullity.get("all_values_null") is True
        and nullity.get("executed_facet_ids") == []
    )
    results["GATE_03_MEASUREMENT_NULLITY"] = {
        "status": "PASS" if g3_ok else "FAIL",
        "disposition": "ACCEPTED" if g3_ok else "BLOCKED",
        "detail": (
            "72 NOT_RUN, 0 numeric, 0 implicit zero"
            if g3_ok
            else f"nullity breach: state_counts={sc}, numeric={nullity.get('numeric_values_present')}, implicit_zero={nullity.get('implicit_zero_substitutions')}"
        ),
    }

    # GATE_04_PROVENANCE
    prov = nullity.get("provenance_policy", {})
    sources = set(prov.get("allowed_measurement_sources", []))
    g4_ok = (
        prov.get("llm_self_rating_permitted") is False
        and prov.get("external_instrumentation_executed") is False
        and bool(sources)
        and sources.issubset(ALLOWED_MEASUREMENT_SOURCES)
    )
    results["GATE_04_PROVENANCE"] = {
        "status": "PASS" if g4_ok else "FAIL",
        "disposition": "ACCEPTED" if g4_ok else "BLOCKED",
        "detail": (
            f"sources={sorted(sources)}, llm_self_rating=False"
            if g4_ok
            else f"provenance breach: sources={sorted(sources)}, llm_self_rating={prov.get('llm_self_rating_permitted')}"
        ),
    }

    # GATE_05_BOUNDARY_ISOLATION
    quarantined_baseline_ids = {"B-01-A", "B-02-C", "B-03-A", "B-03-B", "B-04-A", "B-05-C", "B-06-C"}
    leaked_q = [
        e.get("element_id")
        for e in ledger
        if e.get("element_id") in quarantined_baseline_ids and e.get("subspace") == "B_admissible"
    ]
    bi = nullity.get("boundary_isolation", {})
    g5_ok = (
        not leaked_q
        and bi.get("isolated_from_lattice_edge_prompts") is True
        and bi.get("target_prompt_file") == EXCLUDED_PROMPT_FILE
    )
    results["GATE_05_BOUNDARY_ISOLATION"] = {
        "status": "PASS" if g5_ok else "FAIL",
        "disposition": "ACCEPTED" if g5_ok else "BLOCKED",
        "detail": (
            "zero quarantined leaks; isolated from prompt library"
            if g5_ok
            else f"boundary leak: leaked_quarantined={leaked_q}, isolated={bi.get('isolated_from_lattice_edge_prompts')}"
        ),
    }

    # GATE_06_RECEIPT_INTEGRITY
    valid_block_ids = {b.get("block_id") for b in blocks}
    g6_errors: list[str] = []
    for entry in ledger:
        eid = entry.get("element_id")
        if entry.get("source_block") not in valid_block_ids:
            g6_errors.append(f"{eid}:bad_source_block")
        if not entry.get("source_evidence"):
            g6_errors.append(f"{eid}:missing_source_evidence")
    for blk in blocks:
        sha = blk.get("sha256")
        if sha != "UNKNOWN" and not re.fullmatch(r"[0-9a-f]{64}", str(sha)):
            g6_errors.append(f"{blk.get('block_id')}:malformed_sha256")
    results["GATE_06_RECEIPT_INTEGRITY"] = {
        "status": "PASS" if not g6_errors else "FAIL",
        "disposition": "ACCEPTED" if not g6_errors else "BLOCKED",
        "detail": (
            f"receipts_checked={len(ledger)}, unknown_digests_explicit=True"
            if not g6_errors
            else "; ".join(g6_errors)
        ),
    }
    return results
