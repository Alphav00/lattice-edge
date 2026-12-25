# Phi Board Tile-State EmbeddingGemma 2 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fine-tune the EmbeddingGemma 2 text tower to pick one of the five Phi board tile states from a tile's text, and ship it as a pinned 740M `.litertlm` bundle in `:core`.

**Architecture:** Seed rows and questions under `tools/board-state/` go through `litetune` (prepare, tune, convert, verify) against `google/embeddinggemma-2`. The verified text-tower file is spliced into Google's 740M `.litertlm` (vision and audio sections untouched), gated by an independent one-shot choice evaluation, and pinned in `core/.../decision/BoardStateModels.kt` using bundle checks shared with `DecisionModels`.

**Tech Stack:** Python 3.12 (`litetune==0.13.1`, `sentence-transformers==6.1.0`, `unittest`), Kotlin/JVM `:core` tests, Gradle 9.9.4, JDK 21.

**Spec:** `docs/superpowers/specs/2026-12-25-board-state-embeddinggemma2.md`

## Global Constraints

- Branch and ship rules: start one `batch/*` branch from `origin/main` with `scripts/batch.ps1 start`, commit every task, run `scripts/batch.ps1 dryrun -Full` before asking to ship, open one PR, never merge it (AGENTS.md).
- No Room `@Entity` or `@Database` edits; `scripts/check-room-schemas.py` must pass.
- Do not edit the keyboard IME path, `RunnerDesk.kt`, `.github/workflows/pr-gatekeeper.yml`, `CODEOWNERS`, or `scripts/verify_pr_gatekeeper.py`.
- No new Android dependency, no cloud dependency, no network at runtime.
- Model licence is Apache-2.0 and not gated. Do not use gated weights.
- Stock decision model stays pinned: `models/decision/embeddinggemma-2-740m.litertlm`, `484_622_336` bytes, SHA-256 `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`.
- Custom bundle: `phi-state-embeddinggemma-2-740m.litertlm` in `models/board/`. Its binary lives in `tools/board-state/build/` (gitignored) and is never committed.
- Python 3.12 or newer. Pin `litetune==0.13.1` and `sentence-transformers==6.1.0`.
- Row prompt is at most `400` UTF-16 code units (`BoardStateText.MAX_CHARS`) and must fit the litetune decider's 128-token window.
- Option ids are exactly `DONE`, `GATE`, `WAIT`, `TRAP`, `FOG`; `YOU` is never a target.
- Do not edit `PhiBoardScreen.kt`, `PhiBoardDraft.kt` or `PhiShadowScore.kt` in this plan; wiring is out of scope.
- All text is English. A Pixel 10 result is a device gate and is never claimed from the host.
- Gradle commands need JDK 21 (`JAVA_HOME` on JDK 21). On a host without the Android SDK, add `--configure-on-demand` (or `-PcoreOnly=true`).

## Review Focus

- A tile with blank title, subtitle and note: `BoardStateText.text` returns `""` and throws nothing; the row validator refuses blank prompts, and callers must not ask the model with an empty input. Tested in Task 2 (golden empty case) and Task 3 (validator).
- A surrogate pair (emoji) on the 400-unit cut: the cut drops the pair whole and never leaves half a pair. Tested in Task 2 and Task 3 (Kotlin and Python use UTF-16 code units).
- A renamed, truncated or tampered custom bundle in `models/board/`: `installed`, `validate` and `checksumProblem` refuse it. Tested in Task 9.
- The custom bundle placed in `models/decision/` or picked on the chat/decision import card: `DecisionModels` still pins the stock 740M file and `BoardStateModels` reads only `models/board/`. Tested in Task 9.
- A label outside the five states, a label with fewer than 60 rows, or one prompt carrying two labels: the dataset builder fails before any training runs. Tested in Task 3 and Task 4.

---

### Task 1: Shared LiteRT-LM bundle checks

**Files:**
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/LiteRtlmBundle.kt`
- Modify: `core/src/main/kotlin/dev/lattice/edge/decision/DecisionModels.kt`
- Test: `core/src/test/kotlin/dev/lattice/edge/decision/DecisionModelsTest.kt` (existing; no change)

**Interfaces:**
- Produces `internal object LiteRtlmBundle` in package `dev.lattice.edge.decision`:
  - `const val MAGIC = "LITERTLM"` (the 8 ASCII header bytes)
  - `const val MIN_BYTES = 100_000_000L`
  - `fun dir(root: File, sub: String): File`
  - `fun installed(root: File, sub: String, fileName: String, minBytes: Long): File?`
  - `fun invalidReason(length: Long, first: Int, minBytes: Long, what: String): String?`
  - `fun headerReason(header: ByteArray): String?`
  - `fun validate(file: File, fileName: String, bytes: Long, what: String): String?`
  - `fun sha256(file: File): String`
  - `fun checksumProblem(file: File, bytes: Long, sha256: String): String?`
  - `fun notPublished(length: Long, fileName: String, bytes: Long, what: String): String`
- Every message uses `what` for the model name: `"File is not a $what (looks like HTML or JSON)"` and `"Not the published $what ($length bytes; $fileName is $bytes bytes)"`. The size and checksum messages keep their generic wording and do not name the model.
- `DecisionModels` keeps every existing member and message; each delegates to `LiteRtlmBundle` with `what = "decision model"`. `DecisionModels.MIN_BYTES` stays and equals `LiteRtlmBundle.MIN_BYTES`.

- [ ] **Step 1: Record the green baseline**

Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.DecisionModelsTest' --console=plain`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 2: Extract `LiteRtlmBundle` and delegate `DecisionModels`**

Create `LiteRtlmBundle.kt` with the two constants and all eight helpers from the interface list. The moved code must be self-contained; it may not reference members of `DecisionModels`:

- `MAGIC` is the String `"LITERTLM"`. In `headerReason` compare the first `MAGIC.length` bytes against `MAGIC.toByteArray(Charsets.US_ASCII)`; in `validate` read exactly `MAGIC.length` bytes.
- `MIN_BYTES` is `100_000_000L`. `installed` keeps its `minBytes` parameter and callers pass `MIN_BYTES` or a smaller value.
- `invalidReason(length, first, minBytes, what)` keeps the two messages, with `$what` in the HTML/JSON message. `validate` calls it with `file.length()`, `first`, `MIN_BYTES` and `what`.
- `validate` ends with `invalidReason(...) ?: headerReason(header) ?: notPublished(file.length(), fileName, bytes, what).takeIf { file.length() != bytes }`.
- `notPublished(length, fileName, bytes, what)` returns `"Not the published $what ($length bytes; $fileName is $bytes bytes)"`.
- `checksumProblem(file, bytes, sha256)` uses the passed `bytes` and `sha256` in the existing two messages, with no model name.

In `DecisionModels.kt` each function becomes a one-line call with `what = "decision model"`, e.g. `fun validate(file: File): String? = LiteRtlmBundle.validate(file, FILE_NAME, BYTES, "decision model")` and `fun notPublished(length: Long): String = LiteRtlmBundle.notPublished(length, FILE_NAME, BYTES, "decision model")`. Keep `const val MIN_BYTES = LiteRtlmBundle.MIN_BYTES`, keep the public signatures and keep the exact old messages so `DecisionModelsTest` stays green.

- [ ] **Step 3: Run the check**

Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.DecisionModelsTest' --console=plain`
Expected: `BUILD SUCCESSFUL`; no test edits.

- [ ] **Step 4: Commit**

```bash
git add core/src/main/kotlin/dev/lattice/edge/decision/LiteRtlmBundle.kt core/src/main/kotlin/dev/lattice/edge/decision/DecisionModels.kt
git commit -m "refactor(decision): share LiteRT-LM bundle checks"
```

---

### Task 2: Tile text format in core

**Files:**
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/BoardStateText.kt`
- Create: `core/src/test/resources/boardstate/golden_text.json`
- Create: `core/src/test/kotlin/dev/lattice/edge/decision/BoardStateTextTest.kt`

**Interfaces:**
- Produces `object BoardStateText` in package `dev.lattice.edge.decision`:
  - `const val MAX_CHARS = 400`
  - `fun text(title: String, sub: String, note: String): String`
  - `fun cut(text: String): String`
- `text` builds `title.trim()`, then `" — " + sub.trim()` when `sub` is not blank, then `"\nnote: " + note.trim()` when `note` is not blank, and returns `cut` of that string.
- `cut` replaces `\n` and `\r` with one space, trims, returns the string when it has at most `400` UTF-16 code units, otherwise takes the first `400` code units and backs off one when the last kept unit is a high surrogate, then trims the end.

- [ ] **Step 1: Write the golden fixture**

`core/src/test/resources/boardstate/golden_text.json`:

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

- [ ] **Step 2: Write the failing test**

`BoardStateTextTest.kt` reads the resource `/boardstate/golden_text.json`, parses it with `kotlinx.serialization.json.Json`, and asserts `BoardStateText.text(title, sub, note) == expected` for every case. Add:

```kotlin
@Test fun cut_never_splits_a_surrogate_pair() {
    assertEquals("a".repeat(399), BoardStateText.text("a".repeat(399) + "😀", "", ""))
    assertEquals("a".repeat(398) + "😀", BoardStateText.text("a".repeat(398) + "😀", "", ""))
}
```

- [ ] **Step 3: Run the test and confirm it fails**

Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateTextTest' --console=plain`
Expected: FAIL; `BoardStateText` is unresolved.

- [ ] **Step 4: Implement `BoardStateText.kt`** with the signatures above.

- [ ] **Step 5: Run the test**

Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateTextTest' --console=plain`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 6: Commit**

```bash
git add core/src/main/kotlin/dev/lattice/edge/decision/BoardStateText.kt core/src/test/resources/boardstate/golden_text.json core/src/test/kotlin/dev/lattice/edge/decision/BoardStateTextTest.kt
git commit -m "feat(board-state): add tile text format"
```

---

### Task 3: Python tooling for labels, text and row checks

**Files:**
- Create: `tools/board-state/boardstate.py`
- Create: `tools/board-state/test_boardstate.py`
- Create: `tools/board-state/.gitignore` (contents: `build/`, `.venv*/`, `__pycache__/`)

**Interfaces:**
- Produces in `tools/board-state/boardstate.py`:
  - `LABELS = ("DONE", "GATE", "WAIT", "TRAP", "FOG")`
  - `MAX_CHARS = 400`, `MIN_ROWS_PER_LABEL = 60`
  - `cut_text(text: str) -> str`, `tile_text(title: str, sub: str, note: str) -> str` (must match `BoardStateText`)
  - `read_rows(path: Path) -> list[dict]`
  - `validate_rows(rows: list[dict]) -> list[str]` (empty list means valid)
- Valid rows: only keys `prompt`, `label`, optional `group`; prompt is a non-blank string, at most 400 UTF-16 code units, no leading or trailing whitespace; label is in `LABELS`; group, when present, is a non-blank string; each label has at least 60 rows; no prompt is repeated.

- [ ] **Step 1: Write the failing tests**

`tools/board-state/test_boardstate.py` (standard `unittest`):
- `test_golden_text_matches_kotlin_fixture`: read `core/src/test/resources/boardstate/golden_text.json` (repo root is `Path(__file__).resolve().parents[2]`) and assert `tile_text(title, sub, note) == expected` for each case.
- `test_cut_uses_utf16_code_units`: `tile_text("a" * 399 + "😀", "", "") == "a" * 399` and `tile_text("a" * 398 + "😀", "", "") == "a" * 398 + "😀"`.
- `test_labels_match_board_draft_states`: read `app/src/main/kotlin/dev/lattice/edge/ui/PhiBoardDraft.kt` (same repo root), extract the `setOf(...)` in `PhiDraftStates`, and assert the set equals `set(LABELS)`.
- `test_validate_rows_accepts_a_complete_dataset`: build 60 rows per label with `tile_text(...)` prompts; errors are empty.
- `test_validate_rows_refuses_bad_rows`: cases for a label `"YOU"`, fewer than 60 rows for one label, blank prompt, 401-unit prompt, duplicate prompt, and same prompt with two labels; each returns a non-empty error list naming the problem.

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: FAIL; `boardstate` cannot be imported.

- [ ] **Step 3: Implement `boardstate.py`**

`cut_text` counts UTF-16 code units: a code point above `0xFFFF` counts as 2. `tile_text` builds the same parts as `BoardStateText.text` and calls `cut_text`. `validate_rows` returns one readable error string per failure, in row order; counts use `LABELS` order.

- [ ] **Step 4: Run the tests**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: OK.

- [ ] **Step 5: Commit**

```bash
git add tools/board-state/boardstate.py tools/board-state/test_boardstate.py tools/board-state/.gitignore
git commit -m "feat(board-state): add label and row checks"
```

---

### Task 4: Questions, labeling guide, seed rows and dataset builder

**Files:**
- Create: `tools/board-state/questions.json`
- Create: `tools/board-state/LABELS.md`
- Create: `tools/board-state/data/seed.jsonl`
- Create: `tools/board-state/build_dataset.py`
- Modify: `tools/board-state/test_boardstate.py`

**Interfaces:**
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

- `build_dataset.py` CLI: `python3 tools/board-state/build_dataset.py --seed PATH [--extra PATH ...] --questions PATH --out PATH`.
  It reads `questions.json` (type `choice`, option ids in `LABELS` order), reads every input file, checks the rows with `validate_rows` (prompt must equal `tile_text` output is not knowable from a row; the validator checks the row rules), writes JSONL with keys `prompt`, `label`, optional `group` to `--out`, prints one summary line `wrote N rows: DONE=a GATE=b WAIT=c TRAP=d FOG=e`, and returns 0. On any error it prints each error and returns 1 without writing `--out`.
- `data/seed.jsonl`: at least 60 rows per label (300 rows or more). Every row must follow the rule in `LABELS.md` and the descriptions in `questions.json`; the tile's current state on the board is not ground truth when it contradicts the guide.
  - Built-in tiles from `PhiLanes` in `PhiBoardScreen.kt` may be used only when their current state matches the guide (for example `Spec / ok` DONE, `Fix #1 / locked` GATE, `Audit / wait` WAIT, `Chute / 3 fail` TRAP, `Studio / open` FOG).
  - A built-in tile whose board state contradicts the guide must be relabeled to the guide's answer or left out. Known cases: `Offer / locked` is FOG on the board but means GATE; `Hold / wait` is FOG on the board but means WAIT; `3 Inputs / open` is TRAP on the board but means FOG.
  - Each row has `prompt` in `BoardStateText` shape (`"<title> — <sub> note: <note>"` or shorter), `label`, and a unique `group` such as `"seed-done-1"`. Fill the rest of the 300 rows from the Phi board vocabulary: lanes Phone, Runner, Revenue, Candy, Hex s3, /memory, Relay; tile words such as Spec, Patch, Fix, Audit, Studio, Offer, Import, Theme, Chute, Build, No Rcpt, Down, Quota, Ack; and notes such as locked, wait, check, tests ok, open, 3 fail, 03:00Z. Use only combinations that fit one rule, and add at least 60 rows for each label.
- `LABELS.md`: one short paragraph and three examples per state, using the rules in `questions.json` (Done = finished and checked; Gate = locked on approval or dependency; Waiting = waiting on a person or review; Trap = failure, broken check or risk; Fog = open, unclear or not started).

- [ ] **Step 1: Write the seed file, guide and questions**

Add `seed.jsonl` with at least 300 valid rows (at least 60 per label) and the two JSON/Markdown files above.

- [ ] **Step 2: Add failing tests to `test_boardstate.py`**

- `test_questions_are_a_choice_with_the_five_labels`: load `questions.json`; `type == "choice"`, option ids equal `LABELS`, every option has a non-blank description.
- `test_seed_has_sixty_rows_per_label`: read `data/seed.jsonl`; `validate_rows` returns no errors; print the count per label.
- `test_build_dataset_writes_rows_and_refuses_bad_input`: call `build_dataset.main([...])` with temporary files; a valid seed writes `rows.jsonl` with the same row count and returns 0; a seed with label `YOU` returns 1 and writes no output file.

- [ ] **Step 3: Run the tests and confirm they fail**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: FAIL; `questions.json`, `data/seed.jsonl` or `build_dataset` missing.

- [ ] **Step 4: Implement `build_dataset.py`** with `main(argv: list[str] | None = None) -> int`.

- [ ] **Step 5: Run the tests and the builder**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: OK.
Run: `python3 tools/board-state/build_dataset.py --seed tools/board-state/data/seed.jsonl --questions tools/board-state/questions.json --out tools/board-state/build/rows.jsonl`
Expected: prints `wrote N rows: ...` with every label at least 60 and N at least 300, exit 0.

- [ ] **Step 6: Commit**

```bash
git add tools/board-state/questions.json tools/board-state/LABELS.md tools/board-state/data/seed.jsonl tools/board-state/build_dataset.py tools/board-state/test_boardstate.py
git commit -m "feat(board-state): add tile state dataset and questions"
```

---

### Task 5: Train, convert and verify the text-tower graft

**Files:**
- Create: `tools/board-state/README.md` (commands section; later tasks add to it)
- Build output only: `tools/board-state/build/data/`, `build/tuned/`, `build/artifacts/` (gitignored)

**Interfaces:**
- `tools/board-state/build/artifacts/int4/model.litertlm`: the fine-tuned text tower in Google's 270M bundle, written by litetune.
- `tools/board-state/build/manifest-270m.json`: litetune verify manifest for that file.
- Input consumed: `tools/board-state/build/rows.jsonl` from Task 4, `tools/board-state/questions.json`.

- [ ] **Step 1: Install the pinned toolchain**

Run: `python3.12 -m venv .venv-board-state && .venv-board-state/bin/pip install -q litetune==0.13.1`
Expected: `litetune --version` reports `0.13.1`. Use the venv binary in the commands below as `litetune`.

- [ ] **Step 2: Prepare the split**

Run:

```bash
litetune prepare --data tools/board-state/build/rows.jsonl \
  --questions tools/board-state/questions.json --output-dir tools/board-state/build/data \
  --context-length 128 --base-model google/embeddinggemma-2 \
  --tokenizer google/embeddinggemma-2 \
  --tokenizer-revision 914f7f89142e33e77833254d9c9b90c3cef7303b
```

Expected: exit 0; `build/data/train.jsonl`, `heldout.jsonl`, `calibration.jsonl`, `decision.json` and `prepare.json` exist. Check the rows per label in `train.jsonl` and `heldout.jsonl`. If litetune refuses an option (fewer than ten training rows) or any label has fewer than 3 held-out rows, add rows for that label to `data/seed.jsonl` (target 60 per label or more), rerun Task 4's builder and repeat this step. Record the held-out count per label in `README.md`.

- [ ] **Step 3: Tune**

Run:

```bash
litetune tune --model google/embeddinggemma-2 \
  --data tools/board-state/build/data/train.jsonl \
  --decision tools/board-state/build/data/decision.json \
  --output-dir tools/board-state/build/tuned
```

Expected: exit 0; `build/tuned/model` exists.

- [ ] **Step 4: Convert the text tower**

Run: `litetune convert litertlm --model tools/board-state/build/tuned/model --output-dir tools/board-state/build/artifacts`
Expected: exit 0; `build/artifacts/int4/model.litertlm` exists and is `164,626,432` bytes; `convert.json` sits beside it.

- [ ] **Step 5: Verify the text-tower file**

Run:

```bash
litetune verify --model tools/board-state/build/artifacts/int4/model.litertlm \
  --reference tools/board-state/build/tuned/model \
  --data tools/board-state/build/data/heldout.jsonl \
  --with-base --json > tools/board-state/build/manifest-270m.json
```

Expected: exit 0 and `"status": "passed"` in the manifest. An `inconclusive` or `failed_gate` result stops the plan; add rows to the weak label (at least 20 more), rerun Task 4's builder and prepare, then retrain.

- [ ] **Step 6: Document and commit**

Put these five commands and their expected outputs in `tools/board-state/README.md` under "Build the bundle", then:

```bash
git add tools/board-state/README.md
git commit -m "docs(board-state): add bundle build steps"
```

---

### Task 6: Splice the text tower into the 740M bundle

**Files:**
- Create: `tools/board-state/splice740.py`
- Modify: `tools/board-state/test_boardstate.py`
- Modify: `tools/board-state/README.md`
- Build output only: `tools/board-state/build/phi-state-embeddinggemma-2-740m.litertlm`, `tools/board-state/build/manifest.json`

**Interfaces:**
- Constants in `splice740.py`:
  - `FILE_NAME = "phi-state-embeddinggemma-2-740m.litertlm"`
  - `BOARD_REPO = "litert-community/embeddinggemma-2-740m-litert-lm"`
  - `BOARD_SOURCE_FILE = "embeddinggemma-2-740m.litertlm"`
  - `BOARD_BYTES = 484_622_336`
  - `BOARD_SHA256 = "e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c"`
- `def base_problem(path: Path) -> str | None`: returns a message when the base is missing, is not `BOARD_BYTES` bytes, or does not hash to `BOARD_SHA256`; otherwise `None`.
- CLI: `python3 tools/board-state/splice740.py --grafted PATH --base-740m PATH --out PATH`.
  It refuses a base failing `base_problem`, refuses an existing `--out`, checks the output basename is `FILE_NAME`, then calls litetune 0.13.1's splice for the 740M target:
  `litetune.embedding_vision._splice(litetune.envs.EMBED_EXPORT, grafted, base_740m, out, sha256=BOARD_SHA256, parts=litetune.embedding_vision.TEXT_PARTS, kinds=litetune.embedding_vision.TEXT_KINDS, names={"vision": "Google's 740M file", "graft": "the graft", "spliced": "the spliced file", "source": "graft"}, events=None, auto_provision=True, timeout=litetune.embedding_vision.SPLICE_TIMEOUT_S)`.
  On success it prints one JSON line: `{"bytes": <int>, "sha256": "<hex>", "replaced": [...], "sections": <int>}` and returns 0; on any refusal it prints one error line, writes nothing, and returns 1.

- [ ] **Step 1: Add failing tests to `test_boardstate.py`**

- `test_splice740_constants_match_stock_decision_model`: parse `core/src/main/kotlin/dev/lattice/edge/decision/DecisionModels.kt` for `FILE_NAME`, `BYTES` and `SHA256`; assert they equal `BOARD_SOURCE_FILE`, `BOARD_BYTES` and `BOARD_SHA256`.
- `test_base_problem_refuses_wrong_file`: a missing path, a temp file of the wrong size, and a sparse file of `BOARD_BYTES` bytes (correct size, wrong hash) each return a non-empty message; skip the hash test when the sparse file cannot be created.

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: FAIL; `splice740` cannot be imported.

- [ ] **Step 3: Implement `splice740.py`**

Import litetune lazily inside `main` after the base checks, so the unit tests need no litetune install and no model files.

- [ ] **Step 4: Download Google's 740M file and run the splice**

Run: `hf download litert-community/embeddinggemma-2-740m-litert-lm embeddinggemma-2-740m.litertlm --local-dir tools/board-state/build/downloads`
Then:

```bash
python3 tools/board-state/splice740.py \
  --grafted tools/board-state/build/artifacts/int4/model.litertlm \
  --base-740m tools/board-state/build/downloads/embeddinggemma-2-740m.litertlm \
  --out tools/board-state/build/phi-state-embeddinggemma-2-740m.litertlm
```

Expected: exit 0 and one JSON line with `bytes`, `sha256`, `replaced` (which names both `embedder` and `text_encoder`) and the section count. If the splice refuses a section layout, stop; do not pin or ship the file.

- [ ] **Step 5: Verify the 740M bundle**

Run:

```bash
litetune verify --model tools/board-state/build/phi-state-embeddinggemma-2-740m.litertlm \
  --reference tools/board-state/build/tuned/model \
  --data tools/board-state/build/data/heldout.jsonl \
  --with-base --json > tools/board-state/build/manifest.json
```

Expected: exit 0 and `"status": "passed"`. The manifest's `quality.gain_over_base.centroid_k10.mean` and `quality.conversion_cost.centroid_k10.mean` are present.

- [ ] **Step 6: Run the Python tests and commit**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: OK.

Add the splice and verify commands to `README.md`, then:

```bash
git add tools/board-state/splice740.py tools/board-state/test_boardstate.py tools/board-state/README.md
git commit -m "feat(board-state): splice the tuned text tower into the 740M bundle"
```

---

### Task 7: MediaPipe-style choice evaluation

**Files:**
- Create: `tools/board-state/eval_choice.py`
- Create: `tools/board-state/requirements-eval.txt` (contents: `sentence-transformers==6.1.0`)
- Modify: `tools/board-state/test_boardstate.py`
- Modify: `tools/board-state/README.md`
- Build output only: `tools/board-state/build/eval-choice.json`

**Interfaces:**
- Pure helper `def summarize(scores: list[list[float]], labels: list[str], option_ids: list[str]) -> dict`:
  - `scores[i][j]` is the cosine between held-out row `i` and option `j`;
  - prediction is `option_ids[argmax(scores[i])]`;
  - returns `{"accuracy": float, "per_label": {id: {"n": int, "correct": int}}, "mean_margin": float}` where margin is the top score minus the second score.
- CLI: `python3 tools/board-state/eval_choice.py --base google/embeddinggemma-2 --tuned PATH --questions PATH --rows PATH --out PATH [--device cpu]`.
  For each model it loads `SentenceTransformer(model, device=device)`, encodes the five option `description` strings and every row `prompt` with `prompt_name="STS"`, `normalize_embeddings=True`, computes `Q @ D.T`, and writes `{"base": {...}, "tuned": {...}, "gain": tuned["accuracy"] - base["accuracy"]}`. It exits 0 only when `gain > 0`; otherwise it prints both accuracies and exits 1.

- [ ] **Step 1: Add failing tests to `test_boardstate.py`**

- `test_summarize_counts_hits_and_margin`: three option ids `["DONE","GATE","WAIT"]`, rows with labels `["DONE","GATE"]`, scores `[[0.9, 0.2, 0.1], [0.1, 0.3, 0.8]]`; accuracy `0.5`, per-label `DONE` `1/1`, `GATE` `0/1`, and `mean_margin` `0.6`.
- `test_exit_is_zero_only_on_a_gain`: `decide_exit(0.6, 0.7) == 0` and `decide_exit(0.7, 0.7) == 1` and `decide_exit(0.8, 0.7) == 1`.

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: FAIL; `eval_choice` cannot be imported.

- [ ] **Step 3: Implement `eval_choice.py`** with `summarize`, `decide_exit(base_accuracy: float, tuned_accuracy: float) -> int`, and `main(argv=None) -> int`. Keep the model import inside `main`.

- [ ] **Step 4: Run the evaluation**

Run:

```bash
python3 -m venv .venv-board-eval && .venv-board-eval/bin/pip install -q -r tools/board-state/requirements-eval.txt
.venv-board-eval/bin/python tools/board-state/eval_choice.py \
  --base google/embeddinggemma-2 --tuned tools/board-state/build/tuned/model \
  --questions tools/board-state/questions.json --rows tools/board-state/build/data/heldout.jsonl \
  --out tools/board-state/build/eval-choice.json
```

Expected: exit 0; `eval-choice.json` shows `gain > 0`. If `gain <= 0`, stop: the fine-tune does not beat the base on the MediaPipe-style choice, so do not pin or ship it; report the numbers.

- [ ] **Step 5: Run the Python tests and commit**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: OK.

Add the evaluation command and the measured numbers to `README.md`, then:

```bash
git add tools/board-state/eval_choice.py tools/board-state/requirements-eval.txt tools/board-state/test_boardstate.py tools/board-state/README.md
git commit -m "feat(board-state): add held-out choice evaluation"
```

---

### Task 8: Gate the bundle and write the pin

**Files:**
- Create: `tools/board-state/check_manifest.py`
- Create: `tools/board-state/model-pin.json` (generated from the passing bundle)
- Modify: `tools/board-state/test_boardstate.py`
- Modify: `tools/board-state/README.md`

**Interfaces:**
- CLI: `python3 tools/board-state/check_manifest.py --manifest PATH --bundle PATH --pin PATH`.
- `check_manifest.py` checks, in order:
  1. manifest `status` is `"passed"`;
  2. `quality.gain_over_base.centroid_k10.mean` is a number greater than 0;
  3. `quality.conversion_cost.centroid_k10.mean` is a number at most `0.01`;
  4. the bundle basename is `phi-state-embeddinggemma-2-740m.litertlm` and its first 8 bytes are `LITERTLM`.
- On success it writes the pin JSON and returns 0. The pin JSON has keys `file_name`, `bytes`, `sha256`, `gain_over_base_k10` and `conversion_cost_k10`; `bytes` and `sha256` are the built bundle's, and the two metric values come from the manifest. It prints `pin written: <bytes> bytes sha256 <hex>` and returns 0. On failure it prints every problem, writes nothing, and returns 1.

- [ ] **Step 1: Add failing tests to `test_boardstate.py`**

Use `tempfile.TemporaryDirectory`, a fake bundle file named `phi-state-embeddinggemma-2-740m.litertlm` with bytes `b"LITERTLM" + b"\0" * 16`, and a helper that writes a manifest dict. Cases:
- valid manifest (`status: "passed"`, gain `0.02`, cost `0.001`) returns 0 and writes a pin with the bundle's bytes and SHA-256;
- `status: "failed_gate"` returns 1 and writes no pin;
- gain `0.0` returns 1;
- cost `0.0101` returns 1;
- missing `gain_over_base` returns 1;
- a bundle with a `GGUF` header returns 1.

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: FAIL; `check_manifest` cannot be imported.

- [ ] **Step 3: Implement `check_manifest.py`** with `main(argv=None) -> int`. Tests call `main` with temporary manifest and bundle files.

- [ ] **Step 4: Run the gate on the real manifest**

Run:

```bash
python3 tools/board-state/check_manifest.py \
  --manifest tools/board-state/build/manifest.json \
  --bundle tools/board-state/build/phi-state-embeddinggemma-2-740m.litertlm \
  --pin tools/board-state/model-pin.json
```

Expected: exit 0; `tools/board-state/model-pin.json` exists with the real `bytes`, `sha256`, `gain_over_base_k10` and `conversion_cost_k10`.

- [ ] **Step 5: Run the Python tests and commit**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: OK.

Add the gate command to `README.md`, then:

```bash
git add tools/board-state/check_manifest.py tools/board-state/model-pin.json tools/board-state/test_boardstate.py tools/board-state/README.md
git commit -m "feat(board-state): gate the 740M bundle and record its pin"
```

---

### Task 9: Pin the board state bundle in core and document it

**Files:**
- Create: `core/src/main/kotlin/dev/lattice/edge/decision/BoardStateModels.kt`
- Create: `core/src/test/kotlin/dev/lattice/edge/decision/BoardStateModelsTest.kt`
- Modify: `tools/board-state/test_boardstate.py`
- Modify: `tools/board-state/README.md`
- Modify: `docs/DECISION.md`

**Interfaces:**
- `object BoardStateModels` in package `dev.lattice.edge.decision`:
  - `const val DIR = "board"`
  - `const val FILE_NAME = "phi-state-embeddinggemma-2-740m.litertlm"`
  - `const val BYTES = <pin bytes>L`
  - `const val SHA256 = "<pin sha256>"`
  - `const val MIN_BYTES = 100_000_000L`
  - `fun dir(modelsDir: File): File = LiteRtlmBundle.dir(modelsDir, DIR)`
  - `fun installed(modelsDir: File): File? = LiteRtlmBundle.installed(modelsDir, DIR, FILE_NAME, MIN_BYTES)`
  - `fun validate(file: File): String? = LiteRtlmBundle.validate(file, FILE_NAME, BYTES, "board state model")`
  - `fun sha256(file: File): String = LiteRtlmBundle.sha256(file)`
  - `fun checksumProblem(file: File): String? = LiteRtlmBundle.checksumProblem(file, BYTES, SHA256)`

- [ ] **Step 1: Write the failing Kotlin test**

`BoardStateModelsTest.kt` (JUnit 4, `TemporaryFolder`):
- `installed_reads_only_the_board_folder`: create `models/decision/phi-state-embeddinggemma-2-740m.litertlm` as a `RandomAccessFile` of `BoardStateModels.MIN_BYTES + 1` bytes; `installed(models)` is null. Then create `models/board/phi-state-embeddinggemma-2-740m.litertlm` the same way; `installed(models)` is the board file.
- `validate_accepts_the_pinned_size_and_refuses_other_files`: a sparse file with the `LITERTLM` header and length `BoardStateModels.BYTES` returns null from `validate`; a `GGUF` header returns a non-null reason; a `LITERTLM` file of length `BYTES - 1` returns a reason that contains the actual byte count.
- `checksum_refuses_the_wrong_size_without_hashing`: a small file returns a non-null `checksumProblem`.
- `constants_are_complete`: `FILE_NAME` ends with `.litertlm`, `SHA256` has 64 lower-case hex characters, `BYTES > MIN_BYTES`.
- `the_stock_decision_model_is_unchanged`: `DecisionModels.FILE_NAME == "embeddinggemma-2-740m.litertlm"` and `DecisionModels.BYTES == 484_622_336L`; `DecisionModels.installed` returns null when only the board file exists.

- [ ] **Step 2: Add the pin-sync test to `test_boardstate.py`**

`test_kotlin_pin_matches_model_pin`: read `tools/board-state/model-pin.json`, parse `BoardStateModels.kt` with the line-anchored patterns `r'(?m)^\s*const val BYTES\s*=\s*([0-9_]+)L'`, `r'(?m)^\s*const val SHA256\s*=\s*"([0-9a-f]{64})"'` and `r'(?m)^\s*const val FILE_NAME\s*=\s*"([^"]+)"'`; assert the three values equal the pin.

- [ ] **Step 3: Run the tests and confirm they fail**

Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateModelsTest' --console=plain`
Expected: FAIL; `BoardStateModels` is unresolved.
Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: FAIL; `BoardStateModels.kt` cannot be read.

- [ ] **Step 4: Implement `BoardStateModels.kt`** with the constants from `model-pin.json`.

- [ ] **Step 5: Run the Kotlin tests**

Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateModelsTest' --tests 'dev.lattice.edge.decision.BoardStateTextTest' --tests 'dev.lattice.edge.decision.DecisionModelsTest' --console=plain`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 6: Document the bundle**

In `docs/DECISION.md` add a short section "Board state choice model (training only)" that names the file `models/board/phi-state-embeddinggemma-2-740m.litertlm`, the five states, the build script folder `tools/board-state/`, the fact that the stock decision model is unchanged, that the board UI is not wired yet, and that a Pixel 10 run is still required. Finish `tools/board-state/README.md` with the tests commands (`python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`, the three Gradle test filters) and a note that the bundle is not committed and is pushed to `models/board/` with `adb` in a debug build.

- [ ] **Step 7: Run the checks**

Run: `python3 -m unittest discover -s tools/board-state -p 'test_*.py' -v`
Expected: OK.
Run: `./gradlew :core:test --tests 'dev.lattice.edge.decision.BoardStateModelsTest' --tests 'dev.lattice.edge.decision.BoardStateTextTest' --tests 'dev.lattice.edge.decision.DecisionModelsTest' --console=plain`
Expected: `BUILD SUCCESSFUL`.
Run: `python3 scripts/check-room-schemas.py`
Expected: exit 0.

- [ ] **Step 8: Commit**

```bash
git add core/src/main/kotlin/dev/lattice/edge/decision/BoardStateModels.kt core/src/test/kotlin/dev/lattice/edge/decision/BoardStateModelsTest.kt tools/board-state/test_boardstate.py tools/board-state/README.md docs/DECISION.md
git commit -m "feat(board-state): pin the tile state EmbeddingGemma 2 bundle"
```
