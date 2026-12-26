# Evaluation: Phi Board Tile-State EmbeddingGemma 2 Plan

Date: 2026-12-25
Plan: `docs/superpowers/plans/2026-12-25-board-state-embeddinggemma2.md`
Spec: `docs/superpowers/specs/2026-12-25-board-state-embeddinggemma2.md`

## Verdict

The direction is sound: one fine-tuned text tower, one spliced 740M bundle, one pinned
slot in `models/board/`, and clear stop gates. The plan is **not ready to execute** as
written. It has three blocking flaws (a compile gap in Task 1, contradictory seed labels
in Task 4, and a held-out split too small to support the accuracy gate) and several
verification gaps between the spec promises and what the tasks actually check.

Scores from an independent review pass:

| Area | Score | Main reason |
|---|---|---|
| Spec | 6/10 | All five gates are named, but the byte-identical section promise has no check step, and the choice evaluation does not run on the shipped int4 bundle. |
| Design | 6/10 | Task split and shared bundle checks are sound; the plan duplicates an existing tile text builder and uses source-text regex parsing as a contract. |
| Correctness | 5/10 | Task 1 does not compile as specified; seed labels contradict the label guide; venvs are not ignored; several commands are tool/vendor dependent. |
| Quality | 6/10 | Good task order, but the Review Focus claims tests that the tasks do not contain and some steps are vague. |

## Revision status (2026-12-25, after plan revision)

Closed by the plan revision:

- **Blocking 1, Task 1 compile gap** — closed. `LiteRtlmBundle` now lists `MAGIC`,
  `MIN_BYTES` and `invalidReason(length, first, minBytes, what)`; `validate` and
  `notPublished` call with `what`; `DecisionModels` keeps every member and message.
- **Blocking 2, contradictory seed labels** — closed. Task 4 now says every seed row follows
  `questions.json` and `LABELS.md`, lists the contradicting built-in tiles (`Offer/locked`,
  `Hold/wait`, `3 Inputs/open`), and requires them to be relabeled or left out.
- **Blocking 3, small held-out split** — closed. `MIN_ROWS_PER_LABEL` is 60, the seed needs
  at least 300 rows, Task 5 checks rows per label in `train.jsonl` and `heldout.jsonl`, and
  any label with fewer than 3 held-out rows needs more seed rows before tuning.

## Second revision status (2026-12-26, after the remaining items were closed)

Closed in the plan, spec and this evaluation:

- **Significant 4** — Task 6 records `kept` section hashes and an `unchanged` count and
  fails if any non-replaced section has `changed == True`; litetune 0.13.1's `_splice`
  also reads the packed file back against the base and the graft and refuses otherwise.
- **Significant 5** — Gate 3 is stated as running on the float tuned checkpoint; Task 6
  Step 5 is named as the int4 smoke check on the shipped bundle. Task 7 prefixes texts
  explicitly with `task: sentence similarity | query: ` and records the prefix; it does
  not use `prompt_name="STS"`. The README must state which prefix is used for option
  descriptions and that the int4 file is checked by `litetune verify`.
- **Significant 6** — the spec states that `BoardStateText` supersedes
  `PhiShadowMath.tileText`; the shadow lane stays unchanged in this plan and a later
  wiring plan delegates it to `BoardStateText`.
- **Significant 7** — `litetune prepare` is named as the 128-token gate; Task 4 and the
  spec say `build_dataset.py` checks only the 400 UTF-16 units.
- **Significant 8** — both venvs live under `tools/board-state/` (`.venv`, `.venv-eval`)
  and are covered by Task 3's `.gitignore`.
- **Significant 9** — every command uses the explicit venv binary; Task 6 installs
  `huggingface_hub[cli]` and calls the venv's `hf`.
- **Significant 10** — Task 6 has an API/signature preflight before the 485 MB download;
  a 740M layout that `_splice` cannot read back is refused by its own read-back.
- **Significant 11** — Global Constraints give Linux gate commands, the `--draft` PR
  command and the one-open-agent-PR rule. The conflict with open PR #428 cannot be fixed
  in a docs PR; wait for it to close or fold into it before shipping.
- **Significant 12** — tests no longer parse Kotlin source: `questions.json` is the label
  source, `model-pin.json` is the pin source, and a Kotlin test reads the pin file.
- **Review Focus** — the claim is narrowed to tests that exist; import-card wiring for the
  board bundle is a later plan.
- **Task 6 refusal paths** — tests cover missing inputs, an existing `--out`, a wrong
  basename and a bad base.
- **Vague steps** — Task 4's validator scope is rewritten, Task 5 says exactly how many
  rows to add and when to stop, Task 7 has a README results template.
- **Recommended-change rows** — Tasks 2, 6, 7, 8-9, Global and the Task 3-4 and 5 partial
  rows are addressed above.

No command was run for this revision. The splice API facts (`_splice` arguments,
`SpliceResult`, read-back of kept sections) were checked against litetune 0.13.1 source on
GitHub. The 740M section layout is still only checked when Task 6 runs.

## Third revision: baseline-first rewrite (2026-12-26)

The plan, spec and this evaluation were reviewed as a whole. The full fine-tune and 740M
splice were judged too heavy for the measured need:

- The old plan made no user-visible change: UI wiring was out of scope.
- The phone already has a pinned stock decision model (`models/decision/`), untested on
  this task.
- The labels mostly follow a few words in the tile text (`locked`, `wait`, `open`, `fail`,
  `ok`). A small rule table may pass.
- The old gain gate (`tuned > base`) rested on seed rows written by the same team as the
  label guide, with no live board data.
- A 485 MB spliced bundle carries a 165 MB text model through a private litetune API for
  low payoff.

The rewritten plan is baseline-first:

1. **Tasks 1-4:** build a 30-rows-per-label sample, a rule baseline (`BoardStateRules` in
   `:core`), and a stock-model baseline (`eval_baseline.py` with the description anchors).
   Apply a fixed bar: overall >= 0.90 and every label >= 0.80. Stop at the first method
   that passes. If rules pass, no model work at all; if the stock model passes, no tune.
2. **Tasks 5-8 (only if both baselines fail):** expand to 60 rows per label, tune and
   convert the text tower, gate the held-out choice with the same bar plus `tuned > stock`,
   and pin the about 165 MB text-tower bundle (`phi-state-embeddinggemma-2-270m.litertlm`).
   The 740M splice becomes a fallback, used only if the phone's decision path refuses the
   text-only bundle.
3. **Tasks 9-10 (always):** add `BoardStateSuggester` (rules, stock or tuned) and wire it
   into `PhiBoardScreen.kt` and `AppGraph.kt`. The suggestion shows as a chip; only a tap
   sets the state. The Pixel 10 check is the device gate.

The earlier blocking and significant items still apply to the tune path (Task 8 repeats
the `LiteRtlmBundle` extraction, Task 6 keeps the read-back verify, Task 7 keeps explicit
prefixes and the manifest gate, Task 10 keeps the splice preflight and refusal tests).
Items about the old plan layout are superseded by the new task order; the old text stays
above as the record of the earlier review.

No new command was run for this rewrite: it is documents only. The baseline numbers do not
exist yet; Task 4 produces them.

## Method and limits

Reviewed the plan and spec against the repository files they name (`DecisionModels.kt`,
`PhiLanes` in `PhiBoardScreen.kt`, `PhiBoardDraft.kt`, `PhiShadowScore.kt`, `.gitignore`,
`scripts/batch.ps1`, `AGENTS.md`) and against the litetune 0.13.1 facts recorded during
planning. No training or conversion command was run: this sandbox has no `litetune`
install, no Hugging Face model cache, no GPU, and no Android SDK. Command correctness is
based on file and tool inspection, not on execution.

## Blocking issues

### 1. Task 1 does not compile as written

The task says to move the bodies of `DecisionModels.kt` helpers into `LiteRtlmBundle.kt`
"unchanged". The current bodies use:

- `MIN_BYTES` (defined only in `DecisionModels`) — missing from the `LiteRtlmBundle`
  interface list;
- `private val LITERTLM_MAGIC` — also missing from the interface list;
- `notPublished(file.length())` with one argument, while the new signature is
  `notPublished(length, fileName, bytes, what)`;
- the literal text `"decision model"` in `invalidReason` and `notPublished`, while the new
  parameter is `what`;
- `headerReason` uses `LITERTLM_MAGIC.size`, so the magic bytes must live in
  `LiteRtlmBundle`.

Fix: define `MAGIC` (or keep `LITERTLM_MAGIC`) and `MIN_BYTES` in `LiteRtlmBundle`, add
`what` to every message, and have `DecisionModels` delegate with `what = "decision model"`.
Keep the exact old messages so `DecisionModelsTest` stays green.

### 2. Task 4 seed labels contradict the label guide

The plan tells the implementer to copy the 27 built-in `PhiLanes` tiles as training rows
with their current states, and also defines a label guide. Several built-in tiles
contradict that guide:

| Tile | Current state | Guide reading |
|---|---|---|
| `Fix #1 / locked` (D1) | `GATE` | Gate (locked), OK |
| `Offer / locked` (C3) | `FOG` | Gate (locked), contradiction |
| `Audit / wait` (C2) | `WAIT` | Waiting, OK |
| `Hold / wait` (C5) | `FOG` | Waiting, contradiction |
| `Studio / open` (D2) | `FOG` | Fog, OK |
| `3 Inputs / open` (B3) | `TRAP` | Fog (open), contradiction |

Copying these as ground truth teaches the model conflicting rules. Fix: either relabel
those rows to match `LABELS.md` and `questions.json`, or drop the built-in tiles and write
fresh seed rows that follow one rule set.

### 3. Twenty rows per label cannot support the acceptance gate

`prepare` splits rows into train, calibration and held-out sets. With 20 rows per label,
a label can end up with about 10-14 training rows and about 2 held-out rows. The choice
gate (`gain > 0`) then rests on roughly 10 held-out rows, where one row changes accuracy
by about 10 points. Raise the seed target (for example 40-60 per label) or state a
minimum held-out count per label before training starts.

## Significant issues

4. **Byte-identical sections are unchecked.** The spec says all sections except
   `embedder` and `text_encoder` stay byte-identical to Google's 740M file. Task 6 prints
   only `bytes`, `sha256`, `replaced` and `sections`. Add a check that compares every
   other section against the base bundle, or records per-section hashes.
5. **Gate 3 runs on the reference model, not the shipped bundle.** Task 7 encodes
   `tools/board-state/build/tuned/model` (pre-conversion), while the phone runs the int4
   text tower inside the spliced `.litertlm`. This matches the spec's wording, but the
   README must say so, and an int4 smoke check on the spliced bundle would close the gap.
   Also verify that `prompt_name="STS"` exists in both models (or pass the prefix
   explicitly) and document which prefix Decision Maker uses for option descriptions.
6. **Duplicate tile text builder.** `PhiShadowMath.tileText(title, sub, note)` in
   `PhiShadowScore.kt` already builds `title — sub\nnote: note`. `BoardStateText` adds a
   second builder in `:core` that flattens newlines to spaces, and the plan forbids
   editing `PhiShadowScore.kt`. Decide whether `BoardStateText` supersedes the shadow
   builder or align the two, and state that decision in the spec.
7. **The 128-token window has no owner.** The 400 UTF-16-unit limit lives in Kotlin and
   Python, but the decider's 128-token window lives only in litetune. `build_dataset.py`
   does not check token length; only `prepare` will fail. Add a tokenizer check or state
   that `prepare` failure is the gate.
8. **Venvs are not ignored.** `.venv-board-state` and `.venv-board-eval` are created at
   the repo root, but the root `.gitignore` ignores neither `.venv*` nor `venv/`. Task 3's
   `.gitignore` covers only `tools/board-state/`. Move both venvs under
   `tools/board-state/` or add `.venv*/` to the root `.gitignore`.
9. **Tool invocation gaps.** Task 5 calls bare `litetune`, and Task 6 calls `hf download`
   without a step that installs the `hf` CLI. Use the explicit venv binary
   (`.venv-board-state/bin/litetune`) and install `huggingface_hub[cli]` or download the
   base file with a Python snippet.
10. **Private splice API is assumed.** Task 6 depends on `litetune.embedding_vision._splice`,
    `TEXT_PARTS`, `TEXT_KINDS`, `envs.EMBED_EXPORT` and `SPLICE_TIMEOUT_S`, plus the 740M
    section layout. Add an import/signature preflight before downloading 485 MB.
11. **Process rules do not run on Linux.** `AGENTS.md` requires
    `scripts/batch.ps1 dryrun -Full` and Chi's approval before push. The script is
    Windows-only (`gradlew.bat`, `adb.exe`) and its `ship` command uses
    `gh pr create --fill` without `--draft`. State the Linux fallback commands and note
    that a draft PR must be opened explicitly with `--draft`. Also note that an unrelated
    `batch/*` PR (#428) was open when this review was written, and repo rules allow only
    one open agent PR at a time.
12. **Regex parsing of Kotlin source is brittle.** Tests in Tasks 3, 6 and 9 read
    `PhiDraftStates`, `DecisionModels` constants and `BoardStateModels` constants from
    Kotlin source. It catches drift, but formatting changes break it. Prefer one JSON
    source of truth for labels and pins if the tests are to be kept.

## Test coverage and quality gaps

- **Review Focus overclaims.** It says a custom bundle placed in `models/decision/` or
  picked on the chat/decision import card is "Tested in Task 9". Task 9 tests only
  `installed`, `validate` and `checksumProblem`. No test calls `DecisionModels.route` or
  `routeForDecisionCard` with the board file name, and no test covers a renamed bundle in
  `models/board/`. Add those tests or remove the claim.
- **Task 6 CLI rules are untested.** Only `base_problem` and the constants have tests.
  Existing `--out`, wrong basename, and "exit 1 and write nothing" have no tests.
- **Vague or garbled steps.** Task 4 has the broken sentence "prompt must equal
  `tile_text` output is not knowable from a row; the validator checks the row rules".
  Task 5 says to add rows and repeat without a target count. Task 7 says to add "the
  measured numbers to README" without a template. Rewrite these so a worker can act
  without guessing.

## Recommended changes by task

| Task | Change |
|---|---|
| 1 | Add `MAGIC` and `MIN_BYTES` to `LiteRtlmBundle`; parameterize all messages with `what`; keep `notPublished(length, fileName, bytes, what)`. |
| 2 | Align `BoardStateText` with `PhiShadowMath.tileText` or state that it supersedes it; keep the one-line cut rule explicit in the spec. |
| 3-4 | Fix contradictory seed labels; raise rows per label to at least 40-60 or set a held-out minimum; add a tokenizer-length check; rewrite vague steps. |
| 5 | Put the venv under `tools/board-state/`; install the `hf` CLI; give an explicit row target before retraining. |
| 6 | Add a litetune splice preflight before the 485 MB download; verify non-text sections against the base; test the refusal paths. |
| 7 | Check the `STS` prompt or pass the prefix explicitly; state that the gate runs on the reference model; add the README results template. |
| 8-9 | Add tests for import routing and a renamed bundle; make the pin-sync contract explicit. |
| Global | Add Linux check commands and the `--draft` requirement; note the one-open-agent-PR rule. |

## Skills installed

Command run on 2026-12-25 from the repository root:

```bash
npx -y skills add huggingface/skills -g -y \
  -s hf-cli -s huggingface-datasets -s huggingface-papers -s train-sentence-transformers
```

Result: 4 skills installed globally under `~/.agents/skills` (user scope, not tracked in
this repository), from `https://github.com/huggingface/skills.git`:

| Skill | Use for this plan |
|---|---|
| `hf-cli` | Download the 740M base bundle and manage Hub files. |
| `huggingface-datasets` | Inspect or build the seed and held-out row files. |
| `huggingface-papers` | Read EmbeddingGemma 2 and evaluation paper pages. |
| `train-sentence-transformers` | Sentence-transformers evaluation and training guidance. |

The source repository lists 18 skills; the other 14 cover cloud/SageMaker, Spaces,
Gradio, vision and other topics not needed here, so they were not installed. The skills
CLI security scan reported `hf-cli` at High risk (4 issues) and the other three at Medium
(1-2 issues each); review each `SKILL.md` before use. The install is local to the sandbox
machine; repeat the command on another machine, or remove with
`npx -y skills remove <name> -g`.

## PR scope

This change records the plan, the spec and this evaluation as documentation only. It
does not modify app or core code, does not run training, and does not include any model
binary. Earlier uncommitted changes in the workspace (`ContextBudget.kt`,
`ChatRepository.kt`, `ScreenContext.kt`) belong to a separate task and were not committed
here.
