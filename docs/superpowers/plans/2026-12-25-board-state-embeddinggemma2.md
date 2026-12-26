# Phi Board Tile-State Plan (baseline first)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Suggest one of the five Phi board tile states (`DONE`, `GATE`, `WAIT`, `TRAP`, `FOG`) from a tile's text at the lowest cost that meets a stated accuracy bar. Try rules first, then the stock decision model. Keep a fine-tune only if both baselines fail. Wire the suggestion into the board in every branch.

**Spec:** `docs/superpowers/specs/2026-12-25-board-state-embeddinggemma2.md`

**Order:**

1. Phase A (Tasks 1-4): build a small sample, the rule baseline, and the stock-model baseline. Apply the bar.
2. Phase B (Tasks 5-8): run only if both baselines fail the bar. Fine-tune the text tower and ship the 165 MB text bundle.
3. Phase C (Tasks 9-10): always. Add the suggestion interface in `:core` and wire it into the board. The user taps to accept; nothing changes a tile by itself.

**Decision bar:** On the sample set (at least 30 rows per label), a method passes when overall accuracy is at least 90% and every label is at least 80%.

**Stop points:**

- If rules pass in Task 4, use rules and skip Tasks 5-8.
- If rules fail and the stock model passes in Task 4, use the stock model and skip Tasks 5-8.
- If the tuned model fails Task 7, ship the better baseline and skip Task 8.
- Never ship a tuned model that does not beat the bar and the stock baseline.

**Why baseline first:** the labels mostly follow a few words in the tile text (`locked`, `wait`, `open`, `fail`, `ok`). The app already has a stock 740M decision model pinned in `models/decision/`. Measure both before paying for a fine-tune, a conversion, and a new bundle.

## Global Constraints

- Branch and ship rules: start one `batch/*` branch from `origin/main`, commit every task, run the gates, open one draft PR, never merge it (AGENTS.md). Repo rules allow one open `batch/*` or `claude/*` PR at a time; PR #428 was open when this plan was reviewed.
- `scripts/batch.ps1` runs on Windows only. On Linux run the gates directly: `python scripts/verify_zp_gate.py`, `python scripts/verify_macro_gate.py`, `python scripts/verify_pr_gatekeeper.py --self-test`, `python scripts/build_ontology.py --check`, the design-tokens/keyboard schema check, then `./gradlew :core:test testDebugUnitTest assembleDebug -PwithX86=true`. Open a draft with `gh pr create --draft --base main --head <branch> --fill`.
- No Room `@Entity` or `@Database` edits; `scripts/check-room-schemas.py` must pass.
- Do not edit the keyboard IME path, `RunnerDesk.kt`, `.github/workflows/pr-gatekeeper.yml`, `CODEOWNERS`, or `scripts/verify_pr_gatekeeper.py`.
- No new Android dependency, no cloud dependency, no network at runtime.
- Stock decision model stays pinned and unchanged: `models/decision/embeddinggemma-2-740m.litertlm`, `484_622_336` bytes, SHA-256 `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`.
- Bundle binary is a build artifact. It is never committed. The custom bundle slot is `models/board/` with file name `phi-state-embeddinggemma-2-270m.litertlm` (the 740M fallback name is in Task 10).
- Model licence is Apache-2.0 and not gated. Do not use gated weights.
- Row prompt is at most `400` UTF-16 code units. The tuned path also fits litetune's 128-token decider window.
- Option ids are exactly `DONE`, `GATE`, `WAIT`, `TRAP`, `FOG`; `YOU` is never a suggestion.
- All text is English. A Pixel 10 result is a device gate and is never claimed from the host.
- Do not edit `PhiShadowScore.kt` or the shadow lane. `BoardStateText` supersedes `PhiShadowMath.tileText`; a later plan makes the shadow lane call it.
- A suggestion is advisory. Only the user's tap changes a tile's state or note.

## Review Focus

- A tile with blank title, subtitle and note: `BoardStateText.text` returns `""`; the rule baseline returns null; the model suggester is not called with an empty input. Tested in Task 2 and Task 9.
- A surrogate pair (emoji) on the 400-unit cut: the cut drops the pair whole and never leaves half a pair. Tested in Task 2 (Kotlin and Python use UTF-16 code units).
- An ambiguous sub word (`check` appears in both `No Rcpt / check` TRAP and `Quota / check` WAIT): rules return null. No guess. Tested in Task 2 (`rules_cases.json`).
- A built-in tile that contradicts the guide (`Offer/locked`, `Hold/wait`, `3 Inputs/open`): the guide decides the suggested label, and the tile on the board keeps its current state until a tap. Tested in Task 2.
- A missing or unreadable model: the model suggester returns null and the board shows the rule suggestion or nothing. It never blocks the board. Tested in Task 9.
- No suggestion is ever applied on its own: the UI calls `setState` only inside the tap handler. Checked in Task 10 code review and on the device.

---

### Task 1: Labels, sample rows and Python row checks

**Files:**
- Create: `tools/board-state/boardstate.py`
- Create: `tools/board-state/test_boardstate.py`
- Create: `tools/board-state/.gitignore` (contents: `build/`, `.venv*/`, `__pycache__/`)
- Create: `tools/board-state/questions.json`
- Create: `tools/board-state/LABELS.md`
- Create: `tools/board-state/data/sample.jsonl`

**Interfaces:**
- `boardstate.py`:
  - `LABELS = ("DONE", "GATE", "WAIT", "TRAP", "FOG")`
  - `MAX_CHARS = 400`, `MIN_SAMPLE_ROWS_PER_LABEL = 30`, `MIN_SEED_ROWS_PER_LABEL = 60`
  - `cut_text(text: str) -> str`, `tile_text(title: str, sub: str, note: str) -> str` (must match `BoardStateText` in Task 2)
  - `read_rows(path: Path) -> list[dict]`, `validate_rows(rows: list[dict], min_per_label: int) -> list[str]`
- `questions.json` is exactly:

```json
{
  "type": "choice",
  "question": "Which Phi board state does this tile have?",
  "options": [
    {"id": "DONE", "description": "Done: the work is finished and checked."},
    {"id": "GATE", "description": "Gate: blocked on a locked approval or a dependency."},
    {"id": "WAIT", "description": "Waiting: done or in progress, but waiting on a person or a review."},
    {"id": "TRAP", "description": "Trap: a failure, a broken check or a known risk."},
    {"id": "FOG", "description": "Fog: open, unclear or not started."}
  ]
}
```

- `LABELS.md`: one short paragraph and three examples per state, using the rules in `questions.json`. Add one sentence: the tile text decides the label; when a built-in tile's current state disagrees with the guide, the guide is the suggestion, and the board keeps its current state until the user taps.
- `data/sample.jsonl`: at least 30 rows per label (150 rows or more). Keys: `prompt`, `label`, `group`.
  - `prompt` uses the one-line `BoardStateText` shape: `"<title> — <sub> note: <note>"` or shorter, at most 400 UTF-16 code units, no leading or trailing space.
  - Include the 27 built-in tiles from `PhiLanes` in `PhiBoardScreen.kt`, labeled by the guide. Known conflicts: `Offer / locked` is `GATE` (board shows `FOG`), `Hold / wait` is `WAIT` (board shows `FOG`), `3 Inputs / open` is `FOG` (board shows `TRAP`).
  - Fill the rest from the Phi board vocabulary: titles `Spec, Patch, Fix, Audit, Studio, Offer, Import, Theme, Chute, Build, No Rcpt, Down, Quota, Ack, Core, Ops, Sell, Alpha, Hold, Promo, Mon 9A`; subs such as `ok, locked, wait, check, tests ok, open, 3 fail, v2, cee214b, 03:00Z`; notes such as `Waiting on the reviewer`, `tests pass after fix`, `pick a palette`.
  - Leave `check` rows without a deciding word to exercise the null rule; the rule baseline can return null for them, and the label still follows the guide (for example `Quota / check` is `WAIT`, `No Rcpt / check` is `TRAP` only when the title makes it clear).
- `validate_rows` checks: only keys `prompt`, `label`, optional `group`; prompt is a non-blank string, at most 400 UTF-16 code units, no outer whitespace; label is in `LABELS`; group, when present, is a non-blank string; each label has at least `min_per_label` rows; no prompt is repeated. It returns one readable error per failure, in row order; counts use `LABELS` order.

- [ ] **Step 1: Write the failing tests.** In `test_boardstate.py` (standard `unittest`):
  - `test_labels_are_the_five_board_states`
  - `test_cut_uses_utf16_code_units`: `tile_text("a" * 399 + "😀", "", "") == "a" * 399` and `tile_text("a" * 398 + "😀", "", "") == "a" * 398 + "😀"`
  - `test_golden_text_matches_kotlin_fixture`: read `core/src/test/resources/boardstate/golden_text.json` (repo root is `Path(__file__).resolve().parents[2]`) and assert each case (fixture is written in Task 2; until then this test fails).
  - `test_validate_rows_accepts_a_complete_dataset`: 30 rows per label; errors are empty.
  - `test_validate_rows_refuses_bad_rows`: label `"YOU"`, one label with 29 rows, blank prompt, 401-unit prompt, duplicate prompt, outer whitespace; each returns a non-empty error list.
- [ ] **Step 2: Run the tests and confirm they fail.** `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v` -> FAIL; `boardstate` cannot be imported.
- [ ] **Step 3: Implement `boardstate.py`, `questions.json`, `LABELS.md` and `data/sample.jsonl`** as listed above.
- [ ] **Step 4: Write the golden text fixture in `:core`** (Task 2 adds the Kotlin side) at `core/src/test/resources/boardstate/golden_text.json`:

```json
{
  "cases": [
    {"title": "Spec", "sub": "ok", "note": "", "expected": "Spec — ok"},
    {"title": "Audit", "sub": "wait", "note": "Waiting on the reviewer", "expected": "Audit — wait note: Waiting on the reviewer"},
    {"title": "Patch", "sub": " ", "note": "cee214b", "expected": "Patch note: cee214b"},
    {"title": "  Theme  ", "sub": "", "note": "  pick a palette\nthis week  ", "expected": "Theme note: pick a palette this week"},
    {"title": "", "sub": "", "note": "", "expected": ""}
  ]
}
```

- [ ] **Step 5: Run the tests.** Expected: OK.
- [ ] **Step 6: Commit.**

```bash
git add tools/board-state core/src/test/resources/boardstate/golden_text.json
git commit -m "feat(board-state): add labels, sample rows and row checks"
```

---

### Task 2: Tile text and rule baseline in `:core`

**Files:**
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/BoardStateText.kt`
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/BoardStateRules.kt`
- Create: `core/src/test/kotlin/dev/lattice/edge/decision/BoardStateTextTest.kt`
- Create: `core/src/test/kotlin/dev/lattice/edge/decision/BoardStateRulesTest.kt`
- Create: `core/src/test/resources/boardstate/rules_cases.json`

**Interfaces:**
- `object BoardStateText` in package `dev.lattice.edge.decision`:
  - `const val MAX_CHARS = 400`
  - `fun text(title: String, sub: String, note: String): String`
  - `fun cut(text: String): String`
  - `text` builds `title.trim()`, then `" — " + sub.trim()` when `sub` is not blank, then `"\nnote: " + note.trim()` when `note` is not blank, and returns `cut` of that string. `cut` replaces `\n` and `\r` with one space, trims, returns the string when it has at most 400 UTF-16 code units, otherwise keeps the first 400 units and backs off one when the last kept unit is a high surrogate, then trims the end.
- `object BoardStateRules`:
  - `fun suggest(title: String, sub: String, note: String): String?` returns one of the five ids or null.
  - It reads the text built by `BoardStateText.text` (lower case, word boundaries) and applies an ordered word table. First match wins. It returns null when no rule matches, and null when rules with different labels match the same text (for example `check` alone).
  - Starting table (adjust only with cases that prove the change): `GATE` on `locked`, `approval`, `blocked`; `TRAP` on `fail`, `failed`, `broken`, `risk`, `trap`, `no rcpt`, `down`; `WAIT` on `wait`, `waiting`, `review`; `DONE` on `ok`, `done`, `tests ok`, `verified`, `shipped`, and a version token like `v2` or `v1.3.1` or a 7-hex commit; `FOG` on `open`, `not started`, and a tile with no sub and no note. Ambiguous words such as `check` and `03:00Z` do not match alone.
- `rules_cases.json` holds cases `{title, sub, note, expected}` and is read by both the Kotlin test and the Python baseline in Task 3. Include every rule, the null cases (`Quota / check`, `No Rcpt / check`, an empty tile), and the three conflict tiles with the guide's label.

- [ ] **Step 1: Write the failing tests.** `BoardStateTextTest` reads `/boardstate/golden_text.json` and checks every case, plus:

```kotlin
@Test fun cut_never_splits_a_surrogate_pair() {
    assertEquals("a".repeat(399), BoardStateText.text("a".repeat(399) + "😀", "", ""))
    assertEquals("a".repeat(398) + "😀", BoardStateText.text("a".repeat(398) + "😀", "", ""))
}
```

`BoardStateRulesTest` reads `/boardstate/rules_cases.json` and asserts `suggest(title, sub, note) == expected` for every case. Add one test that `suggest("", "", "") == null`.
- [ ] **Step 2: Run the tests and confirm they fail.** `./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateTextTest' --tests 'dev.lattice.edge.decision.BoardStateRulesTest' --console=plain` -> FAIL; classes are unresolved.
- [ ] **Step 3: Implement `BoardStateText.kt` and `BoardStateRules.kt`.**
- [ ] **Step 4: Run the tests.** Expected: `BUILD SUCCESSFUL`.
- [ ] **Step 5: Commit.**

```bash
git add core/src/main/kotlin/dev/lattice/edge/decision/BoardStateText.kt core/src/main/kotlin/dev/lattice/edge/decision/BoardStateRules.kt core/src/test/kotlin/dev/lattice/edge/decision/BoardStateTextTest.kt core/src/test/kotlin/dev/lattice/edge/decision/BoardStateRulesTest.kt core/src/test/resources/boardstate/rules_cases.json
git commit -m "feat(board-state): add tile text builder and rule baseline"
```

---

### Task 3: Baseline evaluation scripts

**Files:**
- Create: `tools/board-state/requirements-eval.txt` (contents: `sentence-transformers==6.1.0`)
- Create: `tools/board-state/eval_baseline.py`
- Modify: `tools/board-state/test_boardstate.py`

**Interfaces:**
- Constant `PREFIX = "task: sentence similarity | query: "` and `with_prefix(text) -> str` returning `PREFIX + text`.
- `summarize(scores: list[list[float]], labels: list[str], option_ids: list[str]) -> dict`:
  - `scores[i][j]` is the cosine between row `i` and option `j`;
  - prediction is `option_ids[argmax(scores[i])]`;
  - returns `{"accuracy": float, "per_label": {id: {"n": int, "correct": int}}, "mean_margin": float}` where margin is the top score minus the second score.
- `meets_bar(result: dict) -> bool`: returns true when `accuracy >= 0.90` and every label with rows has `correct / n >= 0.80` (and `n > 0` for each of the five ids).
- `ratings_rules(rows)` (rule baseline): applies the same ordered word table as `BoardStateRules`, self-checked against `rules_cases.json`. A null answer counts as wrong and is reported in a `null` count.
- `ratings_model(model, rows, questions, device)`: loads `SentenceTransformer(model, device=device)`, encodes `with_prefix(...)` of the five option `description` strings and of every row `prompt` with `normalize_embeddings=True`, computes `Q @ D.T`, and returns the result from `summarize`.
- CLI:
  - `python3 tools/board-state/eval_baseline.py --rules --rows tools/board-state/data/sample.jsonl --out tools/board-state/build/baseline-rules.json`
  - `python3 tools/board-state/eval_baseline.py --model google/embeddinggemma-2 --rows tools/board-state/data/sample.jsonl --questions tools/board-state/questions.json --out tools/board-state/build/baseline-stock.json [--device cpu]`
  - Both write `{"method": "...", "rows": N, "per_label_n": {...}, "accuracy": x, "per_label": {...}, "mean_margin": y, "null": z, "meets_bar": bool}` (model output also records `"prefix": PREFIX`), print a one-line summary, and return 0. They do not fail on a low score; Task 4 makes the decision.
- Gate note: this model evaluation is a host proxy for the phone's MediaPipe Decision Maker choice path, using the text tower of the stock model. Task 10 checks the phone path.

- [ ] **Step 1: Add failing tests to `test_boardstate.py`:** `test_summarize_counts_hits_and_margin` (ids `["DONE","GATE","WAIT"]`, labels `["DONE","GATE"]`, scores `[[0.9,0.2,0.1],[0.1,0.3,0.8]]` -> accuracy `0.5`, `DONE` `1/1`, `GATE` `0/1`, mean margin `0.6`); `test_with_prefix_uses_the_decider_prefix`; `test_meets_bar_requires_every_label` (overall 0.95 with one label at 0.7 -> false; all labels 0.8+ and overall 0.9 -> true); `test_rules_match_rules_cases`: `ratings_rules` on `rules_cases.json` gives every expected label.
- [ ] **Step 2: Run the tests and confirm they fail.** `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v` -> FAIL; `eval_baseline` cannot be imported.
- [ ] **Step 3: Implement `eval_baseline.py`** with the model import inside the `--model` path only, so `--rules` and the unit tests need no `sentence-transformers` install.
- [ ] **Step 4: Run the tests.** Expected: OK.
- [ ] **Step 5: Commit.**

```bash
git add tools/board-state/eval_baseline.py tools/board-state/requirements-eval.txt tools/board-state/test_boardstate.py
git commit -m "feat(board-state): add baseline evaluation scripts"
```

---

### Task 4: Baseline gate and decision record

**Files:**
- Create: `tools/board-state/README.md` (commands and the results table)

- [ ] **Step 1: Run the rule baseline.**

```bash
mkdir -p tools/board-state/build
python3 tools/board-state/eval_baseline.py --rules --rows tools/board-state/data/sample.jsonl --out tools/board-state/build/baseline-rules.json
```

Record `accuracy`, `per_label`, `null` and `meets_bar`.
- [ ] **Step 2: Run the stock-model baseline.** On a host with network and about 1 GB of free disk (CPU is enough):

```bash
python3.12 -m venv tools/board-state/.venv-eval
tools/board-state/.venv-eval/bin/pip install -q -r tools/board-state/requirements-eval.txt
tools/board-state/.venv-eval/bin/python tools/board-state/eval_baseline.py \
  --model google/embeddinggemma-2 --rows tools/board-state/data/sample.jsonl \
  --questions tools/board-state/questions.json --device cpu \
  --out tools/board-state/build/baseline-stock.json
```

Record `accuracy`, `per_label`, `mean_margin`, `meets_bar`.
- [ ] **Step 3: Apply the decision bar.** Overall accuracy >= 0.90 and every label >= 0.80.
  - If rules pass: choose **rules**. Skip Tasks 5-8. Go to Task 9 with the rule suggester only.
  - Else if the stock model passes: choose **stock**. Skip Tasks 5-8. Go to Task 9 with the stock-model suggester (`models/decision/`).
  - Else: choose **tune**. Continue at Task 5.
  - If a method passes with a thin margin (for example overall 0.90-0.92), also record the worst label and the null count, and say so in the report. Do not raise the bar after seeing the numbers.
- [ ] **Step 4: Write `tools/board-state/README.md`** with the run commands and this table filled in:

```markdown
## Baseline results (date, host)
- Sample: N rows (DONE=a GATE=b WAIT=c TRAP=d FOG=e)
- Rule baseline: overall x.xxx, worst label y.yyy, nulls z, pass yes/no
- Stock model baseline (`google/embeddinggemma-2`, prefix `task: sentence similarity | query: `): overall x.xxx, worst label y.yyy, mean margin m.mmm, pass yes/no
- Decision: rules / stock / tune
- Note: the stock baseline is a host proxy; the phone path is checked in Task 10.
```

- [ ] **Step 5: Commit.**

```bash
git add tools/board-state/README.md
git commit -m "docs(board-state): record baseline results and decision"
```

---

## Phase B: tune only if the baselines fail the bar

Do not start Phase B unless Task 4 chose **tune**.

### Task 5: Seed rows and dataset builder

**Files:**
- Create: `tools/board-state/data/seed.jsonl` (at least 60 rows per label, 300 or more)
- Create: `tools/board-state/build_dataset.py`
- Modify: `tools/board-state/test_boardstate.py`
- Modify: `tools/board-state/LABELS.md` (more examples if needed)

**Interfaces:**
- `build_dataset.py` CLI: `python3 tools/board-state/build_dataset.py --seed PATH [--extra PATH ...] --questions PATH --out PATH`. It checks `questions.json` (type `choice`, option ids in `LABELS` order), checks rows with `validate_rows(min_per_label=60)`, writes JSONL with keys `prompt`, `label`, optional `group`, prints `wrote N rows: DONE=a GATE=b WAIT=c TRAP=d FOG=e`, and returns 0. On any error it prints each error and returns 1 without writing `--out`.
- `seed.jsonl`: at least 60 rows per label, same row rules as the sample, no prompt repeated from `sample.jsonl` or within `seed.jsonl`. Keep the guide's labels even where a built-in tile disagrees.
- The 128-token window is checked by `litetune prepare` in Task 6; `build_dataset.py` has no tokenizer.

- [ ] **Step 1: Write the seed file and builder tests:** `test_seed_has_sixty_rows_per_label`; `test_build_dataset_writes_rows_and_refuses_bad_input` (valid seed writes the rows and returns 0; a seed with label `YOU` returns 1 and writes no file).
- [ ] **Step 2: Run the tests and confirm they fail.**
- [ ] **Step 3: Implement `build_dataset.py` and write `seed.jsonl`.** Write rows from the board vocabulary in Task 1; use only combinations that fit one rule; use a unique `group` per row such as `"seed-done-1"`.
- [ ] **Step 4: Run the tests and the builder.**

```bash
python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v
python3 tools/board-state/build_dataset.py --seed tools/board-state/data/seed.jsonl --questions tools/board-state/questions.json --out tools/board-state/build/rows.jsonl
```

Expected: OK, and `wrote N rows: ...` with every label at least 60.
- [ ] **Step 5: Commit.**

```bash
git add tools/board-state/data/seed.jsonl tools/board-state/build_dataset.py tools/board-state/test_boardstate.py tools/board-state/LABELS.md
git commit -m "feat(board-state): add seed rows and dataset builder"
```

---

### Task 6: Tune, convert and verify the text tower

**Files:**
- Modify: `tools/board-state/README.md` (build steps)
- Build output only: `tools/board-state/build/data/`, `build/tuned/`, `build/artifacts/`, `build/manifest-270m.json` (gitignored)

**Interfaces:**
- `tools/board-state/build/artifacts/int4/model.litertlm`: the fine-tuned text tower in Google's 270M text bundle, about 165 MB (`164,626,432` bytes), written by litetune.
- `tools/board-state/build/manifest-270m.json`: litetune verify manifest for that file.
- Input: `build/rows.jsonl` from Task 5.

This task needs a GPU or a long CPU run. Use free compute (Kaggle is the first choice: no card, free P100, 30 h/week). The commands below run the same on that host in `tools/board-state/`.

- [ ] **Step 1: Install the pinned toolchain.**

```bash
python3.12 -m venv tools/board-state/.venv
tools/board-state/.venv/bin/pip install -q litetune==0.13.1
tools/board-state/.venv/bin/litetune --version
```

Expected: `0.13.1`.
- [ ] **Step 2: Prepare the split.**

```bash
tools/board-state/.venv/bin/litetune prepare --data tools/board-state/build/rows.jsonl \
  --questions tools/board-state/questions.json --output-dir tools/board-state/build/data \
  --context-length 128 --base-model google/embeddinggemma-2 \
  --tokenizer google/embeddinggemma-2 \
  --tokenizer-revision 914f7f89142e33e77833254d9c9b90c3cef7303b
```

Expected: exit 0; `train.jsonl`, `heldout.jsonl`, `calibration.jsonl`, `decision.json`, `prepare.json` exist. Check rows per label in `train.jsonl` and `heldout.jsonl`. If a row is too long, shorten it, rerun Task 5's builder and this step. If any label has fewer than 3 held-out rows, add 20 rows for that label, rerun the builder and this step. Record the counts in `README.md`.
- [ ] **Step 3: Tune.**

```bash
tools/board-state/.venv/bin/litetune tune --model google/embeddinggemma-2 \
  --data tools/board-state/build/data/train.jsonl \
  --decision tools/board-state/build/data/decision.json \
  --output-dir tools/board-state/build/tuned
```

Expected: exit 0; `build/tuned/model` exists.
- [ ] **Step 4: Convert.**

```bash
tools/board-state/.venv/bin/litetune convert litertlm --model tools/board-state/build/tuned/model --output-dir tools/board-state/build/artifacts
```

Expected: exit 0; `build/artifacts/int4/model.litertlm` exists and is `164,626,432` bytes; `convert.json` sits beside it.
- [ ] **Step 5: Verify.**

```bash
tools/board-state/.venv/bin/litetune verify --model tools/board-state/build/artifacts/int4/model.litertlm \
  --reference tools/board-state/build/tuned/model \
  --data tools/board-state/build/data/heldout.jsonl \
  --with-base --json > tools/board-state/build/manifest-270m.json
```

Expected: exit 0 and `"status": "passed"`. If it exits 2 (`inconclusive`) or 1 (`failed_gate`), add 20 rows for the weak label, rerun Task 5 and Steps 2-5 once, and stop and report the manifest if it still fails.
- [ ] **Step 6: Put the commands and expected outputs in `README.md` under "Build the bundle", then commit.**

```bash
git add tools/board-state/README.md
git commit -m "docs(board-state): add text-tower build steps"
```

---

### Task 7: Choice gate and pin generation

**Files:**
- Create: `tools/board-state/check_manifest.py`
- Create: `tools/board-state/model-pin.json` (written from the passing bundle)
- Modify: `tools/board-state/test_boardstate.py`
- Modify: `tools/board-state/README.md`

**Interfaces:**
- `check_manifest.py` CLI: `python3 tools/board-state/check_manifest.py --manifest PATH --bundle PATH --pin PATH`. It checks, in order:
  1. manifest `status` is `"passed"`;
  2. `quality.gain_over_base.centroid_k10.mean` is a number greater than 0;
  3. `quality.conversion_cost.centroid_k10.mean` is a number at most `0.01`;
  4. the bundle basename is `phi-state-embeddinggemma-2-270m.litertlm` and its first 8 bytes are `LITERTLM`. (Task 10's 740M fallback passes the 740M name with `--file-name`.)
  On success it writes the pin JSON and returns 0. The pin has keys `file_name`, `bytes`, `sha256`, `gain_over_base_k10`, `conversion_cost_k10`; `bytes` and `sha256` are the bundle's, the two metrics come from the manifest. It prints `pin written: <bytes> bytes sha256 <hex>`. On failure it prints every problem, writes nothing, and returns 1.

- [ ] **Step 1: Add failing tests:** a fake bundle named `phi-state-embeddinggemma-2-270m.litertlm` with bytes `b"LITERTLM" + b"\0" * 16` and a manifest helper: valid manifest (`status: "passed"`, gain `0.02`, cost `0.001`) returns 0 and writes the pin; `failed_gate` returns 1 and writes no pin; gain `0.0` returns 1; cost `0.0101` returns 1; missing gain returns 1; a `GGUF` header returns 1.
- [ ] **Step 2: Run the tests and confirm they fail.**
- [ ] **Step 3: Implement `check_manifest.py`.**
- [ ] **Step 4: Run the choice evaluation on the float tuned checkpoint** and compare with the stock baseline from Task 4:

```bash
tools/board-state/.venv-eval/bin/python tools/board-state/eval_baseline.py \
  --model tools/board-state/build/tuned/model --rows tools/board-state/build/data/heldout.jsonl \
  --questions tools/board-state/questions.json --out tools/board-state/build/eval-choice.json
```

Stop and ship the better baseline (skip Task 8) when either is true:
  - `meets_bar` is false (overall < 0.90 or any label < 0.80), or
  - tuned accuracy is not greater than the stock accuracy in `baseline-stock.json`.
  If it passes, record the numbers in `README.md` under "Held-out choice evaluation" (models, prefix, held-out rows per label, base and tuned accuracy, mean margin, `meets_bar`, exit decision).
- [ ] **Step 5: Run the manifest gate on the 270M bundle.**

```bash
python3 tools/board-state/check_manifest.py \
  --manifest tools/board-state/build/manifest-270m.json \
  --bundle tools/board-state/build/artifacts/int4/model.litertlm \
  --pin tools/board-state/model-pin.json
```

Expected: exit 0 and `model-pin.json` written. (If Task 10 later finds the phone refuses the 270M bundle and runs the 740M fallback, rerun this command with the 740 file, its manifest and `--file-name phi-state-embeddinggemma-2-740m.litertlm`.)
- [ ] **Step 6: Run the tests and commit.**

```bash
python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v
git add tools/board-state/check_manifest.py tools/board-state/model-pin.json tools/board-state/test_boardstate.py tools/board-state/README.md
git commit -m "feat(board-state): gate the tuned bundle and record its pin"
```

---

### Task 8: Pin the tuned bundle in `:core`

**Files:**
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/BoardStateModels.kt`
- Create: `core/src/test/kotlin/dev/lattice/edge/decision/BoardStateModelsTest.kt`

**Interfaces:**
- `object BoardStateModels` in package `dev.lattice.edge.decision`:
  - `const val DIR = "board"` (plus the same `LiteRtlmBundle` checks as stock: create `LiteRtlmBundle.kt` by moving the shared helpers out of `DecisionModels.kt` and keeping every existing member and message; see Task 9 for the shared helper list)
  - `const val FILE_NAME`, `BYTES`, `SHA256` from `model-pin.json`
  - `const val MIN_BYTES = 100_000_000L`
  - `fun dir(modelsDir: File): File`, `fun installed(modelsDir: File): File?`, `fun validate(file: File): String?`, `fun sha256(file: File): String`, `fun checksumProblem(file: File): String?` — same behavior as `DecisionModels`, pointed at `models/board/` and the pinned name.
- `model-pin.json` is the pin source of truth; no Python test parses Kotlin source.

- [ ] **Step 1: Write the failing Kotlin test** (`BoardStateModelsTest`, JUnit 4, `TemporaryFolder`):
  - `installed_reads_only_the_board_folder`: a file of `MIN_BYTES + 1` bytes in `models/decision/` is not found by `BoardStateModels.installed`; the pinned name in `models/board/` is found; `DecisionModels.installed` still finds only its own file.
  - `installed_ignores_a_renamed_bundle`: `models/board/renamed.litertlm` is not found.
  - `validate_accepts_the_pinned_size_and_refuses_other_files`: a sparse `LITERTLM` file of `BYTES` returns null; a `GGUF` header returns a reason; `BYTES - 1` returns a reason that contains the byte count.
  - `checksum_refuses_the_wrong_size_without_hashing`.
  - `constants_match_model_pin`: read `tools/board-state/model-pin.json` (try `File("tools/board-state/model-pin.json")` and `File("../tools/board-state/model-pin.json")`) and compare `file_name`, `bytes`, `sha256`.
  - `the_stock_decision_model_is_unchanged`: `DecisionModels.FILE_NAME`, `BYTES`, `SHA256` keep the published values and `DecisionModels.installed` returns null when only the board file exists.
- [ ] **Step 2: Run the test and confirm it fails** (`BoardStateModels` is unresolved).
- [ ] **Step 3: Extract `LiteRtlmBundle.kt` from `DecisionModels.kt`** (package `dev.lattice.edge.decision`; `MAGIC = "LITERTLM"`, `MIN_BYTES = 100_000_000L`, `dir`, `installed`, `invalidReason(length, first, minBytes, what)`, `headerReason`, `validate(file, fileName, bytes, what)`, `sha256`, `checksumProblem(file, bytes, sha256)`, `notPublished(length, fileName, bytes, what)`). `DecisionModels` delegates with `what = "decision model"` and keeps every existing member and message so `DecisionModelsTest` stays green without edits.
- [ ] **Step 4: Implement `BoardStateModels.kt`** with the values from `model-pin.json`.
- [ ] **Step 5: Run the tests.**

```bash
./gradlew :core:test --tests 'dev.lattice.edge.decision.DecisionModelsTest' --tests 'dev.lattice.edge.decision.BoardStateModelsTest' --console=plain
```

Expected: `BUILD SUCCESSFUL`.
- [ ] **Step 6: Commit.**

```bash
git add core/src/main/kotlin/dev/lattice/edge/decision/LiteRtlmBundle.kt core/src/main/kotlin/dev/lattice/edge/decision/DecisionModels.kt core/src/main/kotlin/dev/lattice/edge/decision/BoardStateModels.kt core/src/test/kotlin/dev/lattice/edge/decision/BoardStateModelsTest.kt
git commit -m "feat(board-state): pin the tuned text-tower bundle"
```

---

## Phase C: suggestion and UI wiring (always run)

### Task 9: Suggestion interface in `:core`

**Files:**
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/BoardStateSuggest.kt`
- Create: `core/src/test/kotlin/dev/lattice/edge/decision/BoardStateSuggestTest.kt`

**Interfaces:**
- `object BoardStateOptions`: the five ids in `LABELS` order and the same description strings as `tools/board-state/questions.json`. `fun asMap(): LinkedHashMap<String, String>` in id order.
- `interface BoardStateSuggester`:
  - `val source: String` (one of `"rules"`, `"stock"`, `"tuned"`; shown in the UI so the user knows what made the suggestion)
  - `suspend fun suggest(title: String, sub: String, note: String): String?`
- `class RuleStateSuggester : BoardStateSuggester`: `source = "rules"`, returns `BoardStateRules.suggest(title, sub, note)`.
- `class ModelStateSuggester(host: DecisionHost, source: String) : BoardStateSuggester`:
  - returns null when `BoardStateText.text(title, sub, note)` is blank (never asks the model with an empty input);
  - builds `DecisionRequest.Choice(situation = text, options = BoardStateOptions.asMap())`;
  - calls `host.decide(request)` and returns the chosen key when the result is `DecisionHost.ScreenRun.Done` with `DecisionAnswer.Pick` and the key is one of the five ids; otherwise returns null;
  - catches `CancellationException` and rethrows it; catches any other `Throwable` and returns null. A failed or slow model never blocks the board and never changes a tile.
- `object BoardStateSuggesters`: `fun forModels(modelsDir: File, stockChosen: Boolean): BoardStateSuggester` — if `BoardStateModels.installed(modelsDir) != null` return the tuned suggester (`source = "tuned"`); else if `stockChosen && DecisionModels.installed(modelsDir) != null` return the stock suggester (`source = "stock"`); else `RuleStateSuggester()`. (The app builds the `DecisionHost` with the matching installed file and `MediaPipeDecisionEngine.open`; this object picks the source and the file location. Keep model files in `modelsDir`: stock `models/decision/`, tuned `models/board/`.)
- No Kotlin test opens MediaPipe. Tests use a fake `DecisionEngine` inside a `DecisionHost` built with a temporary fake file and the fake `open`.

- [ ] **Step 1: Write the failing tests** (`BoardStateSuggestTest`):
  - `options_match_questions_json`: `BoardStateOptions` ids and descriptions equal `tools/board-state/questions.json` (read the JSON like Task 8's pin test). This is the one shared contract between the five descriptions and the core.
  - `rule_suggester_returns_the_rule_answer`: `Spec / ok` -> `DONE`; `Quota / check` -> null.
  - `model_suggester_returns_the_picked_key`: fake engine returns `DecisionAnswer.Pick("GATE", 0.9f, mapOf("GATE" to 0.9f), listOf("GATE"))`; `suggest("Offer", "locked", "")` -> `GATE`; the request sent to the fake has situation `Offer — locked` and five options.
  - `model_suggester_returns_null_on_blank_input_and_never_calls_the_engine`.
  - `model_suggester_returns_null_when_the_engine_fails`: fake engine throws; result is null.
  - `factory_prefers_the_tuned_bundle_over_stock_over_rules`: with temporary model dirs, `models/board/` pinned file -> `"tuned"`; else stock file with `stockChosen = true` -> `"stock"`; else `"rules"`.
- [ ] **Step 2: Run the tests and confirm they fail.**
- [ ] **Step 3: Implement `BoardStateSuggest.kt`.**
- [ ] **Step 4: Run the tests.**

```bash
./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateSuggestTest' --tests 'dev.lattice.edge.decision.BoardStateRulesTest' --tests 'dev.lattice.edge.decision.BoardStateTextTest' --console=plain
```

Expected: `BUILD SUCCESSFUL`.
- [ ] **Step 5: Commit.**

```bash
git add core/src/main/kotlin/dev/lattice/edge/decision/BoardStateSuggest.kt core/src/test/kotlin/dev/lattice/edge/decision/BoardStateSuggestTest.kt
git commit -m "feat(board-state): add rule and model state suggesters"
```

---

### Task 10: Wire the suggestion into the board, check on device, document

**Files:**
- Modify: `app/src/main/kotlin/dev/lattice/edge/ui/PhiBoardScreen.kt`
- Modify: `app/src/main/kotlin/dev/lattice/edge/AppGraph.kt`
- Modify: `docs/DECISION.md`
- Modify: `tools/board-state/README.md` (device check and the tunable source choice)

**Wiring:**
- `PhiBoard` takes one new optional parameter: `suggester: BoardStateSuggester? = null`. Existing callers keep working.
- Where the selected tile is shown, when `suggester != null`, compute one suggestion for the selected tile's `title`, `sub` and current `note` in a `LaunchedEffect(sel, note, curState)` (not on every recomposition). Show nothing while it is null. When it is non-null, show a small chip `Suggested: <ID> (<source>)` and one button `Accept + set <ID>`. The button is the only place that calls `store.setState(sel, id)` and updates `states[sel]`; it also calls `controller?.clearShadow(sel)` like the existing manual state taps. Ignore a late answer after the selected tile or the note changed.
- `AppGraph`: build the `DecisionHost` for the board once (its own idle release, same as `DecisionService`): `modelFile` returns the board bundle from `BoardStateModels.installed(modelsDir)` when present, else the stock file from `DecisionModels.installed(modelsDir)` when the baseline chose the stock model, else null. `open = { file -> MediaPipeDecisionEngine.open(app, file) }`. Use `BoardStateSuggesters.forModels(modelsDir, stockChosen)` to pick the suggester and pass it to `PhiBoard` at its call site. The stock model path and the decide tool are unchanged.
- The suggestion never writes a note, a state or a log record until the user taps the button.

- [ ] **Step 1: Wire the app** as above. Run the normal checks:

```bash
./gradlew :core:test testDebugUnitTest assembleDebug -PwithX86=true --console=plain
python3 scripts/check-room-schemas.py
```

Expected: `BUILD SUCCESSFUL` and exit 0.
- [ ] **Step 2: Device check (Pixel 10, debug build).** Push the built body of the chosen path:
  - rules or stock: no new file. With the stock model in `models/decision/`, the suggestion source is `stock`; without it, `rules`.
  - tuned: `adb push tools/board-state/build/artifacts/int4/model.litertlm /sdcard/Android/data/<pkg>/files/models/board/phi-state-embeddinggemma-2-270m.litertlm` (use the app's real models path; if the app has no `models/board/` folder yet, create it).
  Check on the phone:
  1. Select `Spec / ok`: the chip shows `DONE`; tap `Accept + set DONE`; the tile changes. Select a tile and do not tap: the tile does not change.
  2. Select `Quota / check` with rules: no chip.
  3. If the tuned path was taken, the 165 MB bundle loads and answers the five-way choice. If MediaPipe Decision Maker refuses the file, run the fallback below and re-test.
  Record what was seen in `README.md` and the PR. Do not claim the device result from the host.
- [ ] **Step 3: 740M fallback (only if Step 2 shows the phone refuses the text-only bundle).** This is the only case that needs the 485 MB bundle. It adds about 320 MB to the app.
  - Preflight the private splice API in the Task 6 venv before the download: `from litetune import embedding_vision, envs`; assert `embedding_vision._splice`, `TEXT_PARTS`, `TEXT_KINDS`, `SPLICE_TIMEOUT_S`, `envs.EMBED_EXPORT` exist and `inspect.signature(_splice)` has `sha256, parts, kinds, names, events, auto_provision, timeout`.
  - Download Google's 740M file with the venv's `hf` (`pip install -q "huggingface_hub[cli]"`): `litert-community/embeddinggemma-2-740m-litert-lm`, `embeddinggemma-2-740m.litertlm`, `484,622,336` bytes, SHA-256 `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`.
  - `tools/board-state/splice740.py --grafted build/artifacts/int4/model.litertlm --base-740m <downloaded> --out build/phi-state-embeddinggemma-2-740m.litertlm` calls `litetune.embedding_vision._splice(envs.EMBED_EXPORT, grafted, base_740m, out, sha256=BOARD_SHA256, parts=TEXT_PARTS, kinds=TEXT_KINDS, names={"vision": "Google's 740M file", "graft": "the graft", "spliced": "the spliced file", "source": "graft"}, events=None, auto_provision=True, timeout=SPLICE_TIMEOUT_S)`. Refuse (exit 1, write nothing) when the graft is missing, the base fails the size/SHA-256 check, `--out` exists, or the basename is not `phi-state-embeddinggemma-2-740m.litertlm`. Print the result JSON with `bytes`, `sha256`, `replaced`, `sections`, `unchanged` and `kept` section hashes; fail when any section with `source != "graft"` has `changed == True` (the API also reads the packed file back). Unit tests cover the refusal paths and use a mocked `base_problem`; no test needs the 485 MB base.
  - Run `litetune verify` on the spliced file (same flags as Task 6 Step 5) to `build/manifest.json`, then rerun Task 7 Step 5 with the 740M file, the new manifest and `--file-name phi-state-embeddinggemma-2-740m.litertlm`. Update `BoardStateModels` constants from `model-pin.json` and rerun the Task 8 test. Re-test Step 2 on the phone.
  - If the splice refuses a section layout, stop: ship the best baseline path instead and report the error.
- [ ] **Step 4: Document.** In `docs/DECISION.md` add a short section "Board state suggestion": the chosen source (rules, stock, or tuned), the file slot `models/board/` when tuned, that the stock decision model is unchanged, that a suggestion applies only on a tap, and that the Pixel 10 check is the device gate. Finish `tools/board-state/README.md` with the test commands:

```bash
python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v
./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardState*' --console=plain
```

- [ ] **Step 5: Run the checks and commit.**

```bash
python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v
./gradlew :core:test testDebugUnitTest assembleDebug -PwithX86=true --console=plain
python3 scripts/check-room-schemas.py
```

Expected: OK, `BUILD SUCCESSFUL`, exit 0.

```bash
git add app/src/main/kotlin/dev/lattice/edge/ui/PhiBoardScreen.kt app/src/main/kotlin/dev/lattice/edge/AppGraph.kt docs/DECISION.md tools/board-state/README.md
git commit -m "feat(board-state): show a suggested tile state with one-tap accept"
```

---

## Open items to keep visible

- The sample and seed rows are written by us, not taken from live board data. Exporting live data from the phone is out of scope. If real notes become available, add them as rows and rerun the baselines (Task 4) before trusting a tuned model.
- PR #428 is an unrelated open `batch/*` PR. Wait for it to close or fold this work into it before shipping, per AGENTS.md.
- PR #490 carries the docs. Start the implementation branch from `origin/main` after this plan is approved.
