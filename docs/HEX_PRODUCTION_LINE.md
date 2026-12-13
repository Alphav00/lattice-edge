# Hex production line and gate verification method

Status: draft for review, `2026-12-13`. Author: Buffy (Freebuff). Owner: Chi.

This file is the method for Hex (HexCore, the Lattice Edge app). It gives the
production line, the verification steps and the proof for each step. It
changes no code.

No patch or deploy follows until the owner approves the method in section 15.

## 1. Why this file exists

Hex already runs gates on `main`: a macro bundle schema, an Ed25519 signature
check, a zero-placeholder scan and a PR gatekeeper. The rules live in scripts,
Kotlin and CI. No single file states them, and two engines read the same rule
IDs with different meanings.

The method fixes that: freeze the inputs, extract the requirements, test each
one, prove each gate fails on bad input, and keep the evidence.

## 2. Scope

In scope:

- the 12-key macro bundle and its schema;
- the runtime gate in `core/src/main/kotlin/dev/lattice/edge/gate/MacroBundleGate.kt`;
- the reference verifier `scripts/verify_macro_gate.py`;
- the static scan `scripts/verify_zp_gate.py`;
- the PR gatekeeper `scripts/verify_pr_gatekeeper.py`;
- the four workflows under `.github/workflows/`;
- the shared zero-placeholder table in the Horus repo.

Out of scope:

- app features F1-F10 and their acceptance tests;
- the model engines and routing;
- the Android build and Play release;
- the Worker, the chart and Access.

## 3. Hex from top to bottom

| Layer | Where | Job | Gate |
|---|---|---|---|
| Input | keyboard, overlay, macro drawer | collect text and macro taps | none |
| Compose | `OverlayMacros`, `AvatarOverlay` | expand a macro, build the prompt | pre-dispatch |
| Gate | `MacroBundleGate.kt` | schema, graph, keys, signature, scan | hard stop |
| Tool and memory | `AndroidToolRunner`, `MemoryValidationGate` | write a note or call a tool | scan |
| Contract | `docs/macro-bundle.v1.schema.json` | the wire format | schema |
| Mirror | `scripts/verify_macro_gate.py` | reference check in CI | schema and signature |
| Static scan | `scripts/verify_zp_gate.py` | repo-wide zero-placeholder scan | static |
| PR gate | `scripts/verify_pr_gatekeeper.py` | receipts, encoding, markers | PR |
| CI | `macro-gate-ci.yml`, `pr-gatekeeper.yml`, `android.yml`, `cockpit-emulator.yml` | run the checks on every push and PR | required |
| Horus side | `contracts/zp-rules.json`, chart, approval handshake | shared rules and keys | signer |

## 4. Sources of truth

| File | Role | sha256 prefix (today) |
|---|---|---|
| `docs/macro-bundle.v1.schema.json` | bundle schema, draft 2020-12 | `04c015494752cb5e` |
| `scripts/verify_macro_gate.py` | reference verifier and 11 hard-stop tests | `a9fe9716ff1ef158` |
| `scripts/verify_zp_gate.py` | static zero-placeholder scan | `2457672081dc5579` |
| `core/src/main/kotlin/dev/lattice/edge/gate/MacroBundleGate.kt` | runtime gate | `9caf59a8ed1d26a0` |
| `docs/C03RC_ENG_SPEC.md` | gate map A-01 to A-08 | not hashed |

Rule: the schema and the scripts win over prose. When they disagree, this file
records the gap until a decision closes it.

## 5. The method

### V0 Freeze the inputs

Action: record the repo, the base commit and the sha256 of the four gate files.
Proof: a printed hash list.
Exit: the hashes match the branch under review.

### V1 Extract the requirements

Action: give each rule an ID: HEX-S (schema), HEX-SIG (signature), HEX-ZP
(placeholder), HEX-M (macro graph), HEX-PR (receipt).
Proof: the lists in sections 6 to 9.
Exit: every rule in the code has one ID, and every ID has one rule.

### V2 Build the traceability matrix

Action: one row per ID: rule, code, test, CI job, state.
Proof: no empty cell for a rule that is in force.
Exit: each ID has a test and a CI job, or is marked open with a decision.

### V3 Verify the schema

Action: check the meta-schema, then run positive and negative fixtures through
the Python validator and the Kotlin validator.
Proof: each fixture names the expected code and both engines return it.
Exit: every rule in section 6 has a failing fixture and a passing fixture.

### V4 Verify the signature

Action: build the canonical bytes with both implementations and compare them
byte for byte. Sign with a test key and verify with the pinned key path.
Proof: a byte-equality test and the eight cases in section 7.
Exit: both engines accept the same bundles and reject the same tampered ones.

### V5 Prove gate equivalence

Action: one fixture set, run through `verify_macro_gate.py` and the Kotlin
validator. Compare verdict and code.
Proof: a table of fixture, Python result, Kotlin result.
Exit: zero differences, or a recorded difference with an owner.

### V6 Reconcile the ZP table

Action: settle the ID meanings (section 8, decision D-01), then make every
engine apply the agreed set.
Proof: one table in one file, read by all engines.
Exit: no ID has two meanings.

### V7 Prove each gate fails

Action: craft one bad input per rule and run it. CI must go red.
Proof: the red run link and the failing code.
Exit: every rule has a proven failure, not only a passing test.

### V8 Check the enforcement

Action: list each call site that builds or loads a prompt. Confirm the gate
runs there. Confirm CI runs the checks on push and pull request.
Proof: the call-site table in section 9 and the workflow files.
Exit: no path reaches dispatch or a load without the gate.

### V9 Pack the evidence

Action: the PR carries a receipt table (`path`, bytes, `sha256_12`) and the
command output. The PR gatekeeper checks the receipts.
Proof: a green PR run.
Exit: the evidence is in the PR, not in chat.

## 6. Schema requirements (HEX-S)

| ID | Rule | Where |
|---|---|---|
| S-01 | Object is closed; no extra keys at the root or in a slot. | schema, Kotlin `ROOT_KEYS` and `SLOT_KEYS` |
| S-02 | `bundle_version` is the string `1.0.0`. | schema const, Kotlin check |
| S-03 | `key_id` is `k1` or `k2`. | schema enum, pinned key map |
| S-04 | Exactly 12 macros. | schema min and max items |
| S-05 | `slot_index` is an integer 0 to 11, used once. | schema, Kotlin set |
| S-06 | `macro_id` matches the id pattern and is unique. | schema, Kotlin set |
| S-07 | `label` is 1 to 32 code points. | schema maxLength, Kotlin `codePointCount` |
| S-08 | `module` matches the module pattern. | schema, Kotlin |
| S-09 | `layer` is `Context` or `Retrospective Coherence`. | schema enum, Kotlin enum |
| S-10 | `rank_anchor` matches the layer: `context_get` or `hypo_cognition`. | schema enum, Kotlin check |
| S-11 | `prompt_template` is not empty. | schema minLength, Kotlin check |
| S-12 | `expr_bytes` is a non-negative integer. | schema, Kotlin check |
| S-13 | `deps` is a list of valid ids, each used once. | schema, Kotlin set |

Rules JSON Schema cannot express, checked by both engines: unique slots, unique
ids, anchor per layer, no self dependency, no unresolved dependency, no Context
to Retrospective dependency, no cycle.

Label length counts code points, not UTF-16 units. A 33-code-point label must
fail on both engines.

## 7. Signature requirements (HEX-SIG)

- Algorithm: Ed25519, 64 raw signature bytes.
- Keys: `k1` and `k2`, pinned in `PinnedEd25519Keys` and in the Python verifier.
- Canonical bytes: a JSON object with `bundle_version`, `key_id` and `macros`,
  with macros sorted by `slot_index`, keys sorted, separators without spaces,
  encoded as UTF-8.
- The signature covers the unsigned payload only. The signature field is not
  part of the bytes.
- Production emits 86 characters of unpadded base64url. The schema also allows
  standard base64 with padding (86 to 88 characters), and both decoders accept
  both forms.

Cases that must pass or fail:

| Case | Input | Expected |
|---|---|---|
| T1 | valid bundle, k1 test key | pass |
| T2 | valid bundle, k2 test key | pass |
| T3 | one changed byte in a template | fail, `VR-10` |
| T4 | signature field removed | fail, `VR-01` |
| T5 | malformed signature text | fail, `VR-01` |
| T6 | unknown `key_id` | fail, `VR-01` |
| T7 | test signature against a pinned key | fail, `VR-10` |
| T8 | non-ASCII label, signed by Python, checked in Kotlin | open risk F-06 |

## 8. Zero-placeholder gate (HEX-ZP)

Three rule sets use the same IDs today:

| ID | Horus table, v1.2.0 | Hex static scan | Kotlin gate |
|---|---|---|---|
| ZP-01 | placeholder and template markers | placeholder words | placeholder words |
| ZP-02 | ellipsis stubs | ellipsis stubs | ellipsis stubs |
| ZP-03 | empty or no-op handlers | unresolved templates | unresolved templates |
| ZP-04 | hardcoded KPIs and static rows | not checked | blank dispatch prompt |
| ZP-05 | UTF-8 byte order mark | stub implementations | stub implementations |
| ZP-06 | HTML entities | bracket tokens | bracket tokens |

ZP-01 and ZP-02 agree in meaning. ZP-03 to ZP-06 collide.

Enforcement points:

| Point | Rules applied | File |
|---|---|---|
| Static scan in CI | Hex set (01, 02, 03, 05, 06) | `scripts/verify_zp_gate.py` |
| Bundle load | Hex set on template and label | `MacroBundleValidator` |
| Before dispatch | Hex set, plus ZP-04 for a blank prompt | `validatePreDispatch` |
| Tool and memory writes | Hex set | `AndroidToolRunner`, `MemoryValidationGate` |
| Worker upload and approval routes | Horus ZP-01 and ZP-05 only | `horus/contracts/zp-rules.json` |
| Signer and `contracts/check.py` | all six Horus rules | `horus/contracts/zp-rules.json` note |

Strict enforcement, after decision D-01, means:

1. one table, one meaning per ID;
2. each engine applies a declared subset, and the subset is written down;
3. each rule has a passing fixture and a failing fixture per engine;
4. a drift check compares the engines on the same fixtures;
5. CI is red on any mismatch or any new allowlist entry without a reason.

## 9. Macro layer (HEX-M)

Call sites that must gate before a prompt leaves the app:

| Site | Call | On failure |
|---|---|---|
| `OverlayMacros` free text | `validatePreDispatch` | stark stop, nothing sent |
| `OverlayMacros` macro expand | `validatePreDispatch` | stark stop, nothing sent |
| `AvatarOverlay` combined and system text | `validatePreDispatch` | stark stop |
| `MacroBundleValidator` template and label | `scanText` | hard stop, bundle not loaded |
| `AndroidToolRunner` memory note | `scanText` on trimmed text | hard stop |
| `MemoryValidationGate` | `scanText` | failure returned |

Bypass check: a search for `validatePreDispatch` and `scanText` finds these
sites and no other prompt path. Confirm this on each change; a new call site
without the gate is a release blocker.

## 10. Production line

| Stage | Input | Work | Exit evidence |
|---|---|---|---|
| S0 Intake | a request | write the scope and the owner | one paragraph, one owner |
| S1 Requirements | the scope | assign HEX IDs | a matrix with no empty cell |
| S2 Contract | the IDs | schema change, meta check, fixtures | schema and fixtures pass |
| S3 Signature | the contract | canonical byte test, key tests | byte equality, T1 to T8 |
| S4 Implementation | fixtures | Kotlin and Python mirror in one PR | both suites pass |
| S5 Equivalence | both engines | one fixture set, two runs | zero differences |
| S6 CI | the PR | required checks, receipt table | all checks green |
| S7 Release | a green PR | owner go, tag | signed release record |
| S8 Record | the release | tracker entry | date, hashes, result |

Stages S0 to S6 are the patch gate. S7 needs the owner. This document stops at
S1 for the gate work, so the method can be reviewed first.

## 11. Findings

| ID | Finding | Evidence | State |
|---|---|---|---|
| F-01 | No gate, schema or signature requirement in the app spec. | `docs/SPEC.md` is 37 lines and holds F1 to F10 and AT1 to AT8 only. | Open |
| F-02 | The same ZP IDs mean different things in three places. | Section 8; `zp-rules.json`, `verify_zp_gate.py`, `MacroBundleGate.kt`. | Open, D-01 |
| F-03 | The bundle path checks three rules in Python and five in Kotlin; neither checks the UTF-8 byte order mark or HTML entities. | `ZP_PATTERNS` in the Python verifier; `ZeroPlaceholderGate` in Kotlin. | Open, D-02 |
| F-04 | The static scanner skips any line that contains `Regex(` or `re.compile(`, for every rule. | `is_allowlisted` in `verify_zp_gate.py`. | Open, D-06 |
| F-05 | The Kotlin gate has no tests for cycles, boundary leaks, unresolved dependencies, an untrusted key or a tampered signature. | `MacroBundleGateTest.kt` covers the ZP rules, a blank prompt, schema types and label length. `C03RC_ENG_SPEC.md` notes the cycle and leak gap. | Open |
| F-06 | Canonical JSON may differ for non-ASCII labels: Python escapes them, Kotlin writes raw UTF-8. | `canonical_unsigned_bytes` uses `json.dumps` defaults; the Kotlin canonical encoder writes UTF-8. No differential test exists. | Open, test T8 |
| F-07 | The signature grammar is wider than the producer: 86 to 88 characters, standard base64 or base64url. | Schema `signature_ed25519` pattern; both decoders. | Note |
| F-08 | The static scanner has no self-test, unlike the PR gatekeeper and the macro suite. | `verify_zp_gate.py` has one entry point and no tests. | Open |
| F-09 | The upload path and the signer apply different ZP sets by design. | `upload_rules` note in `zp-rules.json`. | Note |

## 12. Decisions needed

| ID | Decision | Recommendation |
|---|---|---|
| D-01 | Which table owns the ZP numbers. | The Horus table owns ZP-01 to ZP-06. Hex-only checks get `HX` IDs. ZP-05 means the byte order mark and ZP-06 means HTML entities everywhere. |
| D-02 | Which ZP set Hex enforces at runtime. | All six, with ZP-03 and ZP-04 marked not applicable to Kotlin if they truly do not apply. Never redefine an ID. |
| D-03 | Signature text: keep both encodings or one. | Keep both decoders, tighten the schema to 86 unpadded base64url after a check of the producer. |
| D-04 | A gate section in `docs/SPEC.md`. | Add a G series that points to this file and the schema. |
| D-05 | Upload versus signer rule sets. | Keep the split, and write the reason next to `upload_rules`. |
| D-06 | Allowlist policy. | Every entry names an owner, a reason and an expiry. No pattern-wide bypass. |

## 13. Evidence from this review

Run on `2026-12-13` in a copy of the repo. No file was changed.

```sh
python3 scripts/verify_zp_gate.py
# STATIC_GATE_SCANNED_FILES=267
# STATIC_GATE_VIOLATIONS=0

python3 -m venv /tmp/hexvenv
/tmp/hexvenv/bin/pip install jsonschema==4.26.0 cryptography==51.0.1
/tmp/hexvenv/bin/python scripts/verify_macro_gate.py
# Ran 11 tests, OK

python3 scripts/verify_pr_gatekeeper.py --self-test
# Ran 11 tests, OK
```

The four gate file hashes are in section 4.

## 14. Limits of this review

- I did not run the Gradle or Android tests. There is no Android SDK here.
- I did not run the four workflows. I ran their scripts and suites by hand.
- I did not open a pull request before this one, so the PR gatekeeper ran only
  its self-tests.
- The findings come from reading and from the three runs above. Each is marked
  open until a fixture proves it.

## 15. Approval

Approve the method, then the decisions in section 12. After approval, the work
runs in stage order, one PR per stage:

- [ ] D-01 to D-06 decided.
- [ ] Section 5 approved.
- [ ] Section 11 accepted as the gap list.
- [ ] S2 starts: fixtures for every HEX ID.
- [ ] S3 next: the canonical byte test.

Until then, no patch, no gate change and no deploy.
