# Phi Board Tile-State Suggestion — Spec

Status: revised 2026-12-26 to baseline-first, for review in draft PR #490. The earlier
2026-12-25 version is in the PR history.

## Goal

Suggest one of five Phi board tile states (`DONE`, `GATE`, `WAIT`, `TRAP`, `FOG`) from a
tile's text, at the lowest cost that meets an accuracy bar, and show it in the board UI.
The user taps to accept; the suggestion never changes a tile by itself.

Try the methods in this order and stop at the first one that meets the bar:

1. **Rules** in `:core`: no model, no new file.
2. **Stock decision model** already pinned at `models/decision/embeddinggemma-2-740m.litertlm`:
   zero-shot with the five option descriptions. No training, no conversion, no new file.
3. **Tuned text tower** (only if both fail): fine-tune `google/embeddinggemma-2`, convert to
   the text-only `.litertlm` bundle (about 165 MB), and ship it in `models/board/`.
4. **Tuned 740M bundle** (only if the phone's decision path refuses the text-only bundle):
   splice the tuned text tower into Google's 740M file.

## Decision bar

On the sample set (at least 30 rows per label, 150 rows or more), a method passes when
overall accuracy is at least 90% and every label is at least 80%. The tuned model must also
score higher than the stock baseline.

The bar is fixed before the numbers are seen. A baseline that passes ends the model work.

## Fixed decisions

- **Label source of truth:** `tools/board-state/questions.json` (five ids and descriptions)
  and `tools/board-state/LABELS.md`. The tile text decides the label. When a built-in tile's
  current board state disagrees with the guide (`Offer / locked`, `Hold / wait`,
  `3 Inputs / open`), the guide is the suggestion, and the board keeps its current state
  until the user taps.
- **Input text:** `BoardStateText.text(title, sub, note)` in `:core`, at most 400 UTF-16
  code units, one line. `BoardStateText` supersedes `PhiShadowMath.tileText`; the shadow
  lane is not edited in this plan, and a later plan makes it call `BoardStateText`.
- **Rule baseline:** `BoardStateRules` in `:core`. Ordered word rules over the tile text,
  first match wins; returns null when no rule matches or two different labels match the
  same text (for example `check` alone). Shared cases in `rules_cases.json` hold the Kotlin
  rules and the Python evaluation table to the same answers.
- **Stock baseline:** the text tower of `google/embeddinggemma-2`, scored on the host with
  `sentence-transformers==6.1.0` and explicit prefix
  `task: sentence similarity | query: ` on option descriptions and prompts. This is a proxy
  for the phone's MediaPipe Decision Maker choice path; the phone path is checked on the
  device in the wiring task.
- **Tune base and toolchain (only if needed):** `google/embeddinggemma-2`, text tower,
  Apache-2.0, not gated, tokenizer revision
  `914f7f89142e33e77833254d9c9b90c3cef7303b`. `litetune==0.13.1` for prepare, tune,
  convert, verify and splice.
- **Sample and seed rows:** `tools/board-state/data/sample.jsonl` has at least 30 rows per
  label for the baselines. `data/seed.jsonl` (tune path only) has at least 60 rows per
  label. Rows follow `LABELS.md` and the guide even where a built-in tile disagrees.
  Optional `extra_rows.jsonl` in the same schema is merged before prepare. Rows are
  synthetically written; live board data is out of scope.
- **Token window:** the tuned path's 128-token window is checked by `litetune prepare`,
  which writes no split if a row is too long. Row checks cover only the 400 UTF-16 units.
- **Bundle slot (tune path only):** `models/board/phi-state-embeddinggemma-2-270m.litertlm`
  (the smaller text-tower bundle). The 740M fallback is
  `models/board/phi-state-embeddinggemma-2-740m.litertlm` and is used only when the phone
  refuses the text-only bundle. The bundle binary is a build artifact and is never committed.
- **Stock model unchanged:** `models/decision/embeddinggemma-2-740m.litertlm`,
  `484_622_336` bytes, SHA-256
  `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`. It stays pinned for
  the `decide` tool and the Decide screen.
- **Suggestion in `:core`:** `BoardStateSuggester` with `source` (`rules`, `stock`,
  `tuned`) and `suspend fun suggest(title, sub, note): String?`. A null answer means no
  suggestion. A missing, slow or failing model returns null; it never blocks the board.
- **UI wiring is in scope:** `PhiBoardScreen.kt` shows `Suggested: <ID> (<source>)` and one
  `Accept + set <ID>` button for the selected tile. Only the tap changes state or note.
  `AppGraph.kt` picks the source: tuned bundle if installed, else stock model if the
  baseline chose stock and it is installed, else rules.

## Acceptance gates

1. Rule baseline and stock baseline are measured on the sample and recorded with the
   overall accuracy, per-label accuracy, null count and margin; the decision (rules, stock
   or tune) is recorded in `tools/board-state/README.md`.
2. Tune path only: `litetune prepare`, `tune`, `convert` and `verify` exit 0; the verify
   manifest has `status == "passed"`, conversion cost (`centroid_k10` mean) <= 0.01, and
   gain over Google's base (`centroid_k10` mean) > 0.
3. Tune path only: the held-out choice evaluation on the float tuned checkpoint meets the
   bar (overall >= 0.90, every label >= 0.80) and beats the stock baseline accuracy.
4. Tune path only: `BoardStateModels` validates the bundle's exact size, SHA-256 and
   `LITERTLM` header, and reads only `models/board/`.
5. Always: core tests cover the rule baseline, the suggester with a fake engine, and the
   four UI outcomes (chip shown, tap applies, no tap no change, no error text). A Pixel 10
   run shows the chip, the accept tap and the no-tap case. The host never claims the device
   result.

## Out of scope

- The shadow similarity lane (`PhiShadowScore.kt`).
- Download or picker UI for the board bundle. A debug build pushes the file with `adb`.
- Vision or audio towers, and any change to the stock decision model.
- Exporting live board data. The sample and seed rows are written by hand.
- Writing a tile note from the suggestion. The note field stays as it is.

## Limits the implementer must know

- **Fine-tune is the fallback, not the default.** Do not buy GPU time or build a bundle
  until Task 4 shows both baselines miss the bar.
- **The smaller bundle comes first.** The text-tower `.litertlm` is about 165 MB. The 740M
  splice adds about 320 MB of unused vision and audio sections and depends on litetune's
  private `_splice` API and Google's 740M section layout. Use it only if the phone refuses
  the text-only bundle. If the splice refuses a layout, stop and ship the best baseline.
- **The baseline evaluation is a host proxy.** The phone uses MediaPipe Decision Maker;
  the host uses `sentence-transformers` with the same five descriptions and prefix. The
  phone check in the wiring task confirms the choice path on the device.
- **Synthetic rows limit confidence.** The sample and seed rows are written by the same
  team as the label guide. A passing score shows agreement between the method and the
  guide, not behavior on unseen live notes. Add real rows and rerun Task 4 if they become
  available.
- litetune refuses an option with fewer than ten training rows; the seed asks for 60 per
  label so the split has at least 3 held-out rows per label before tuning.
- The two Python venvs live under `tools/board-state/` (`.venv`, `.venv-eval`) and are
  ignored by `tools/board-state/.gitignore`; every command calls the explicit venv binary.
- `tools/board-state/model-pin.json` is the pin source of truth for the tuned bundle; a
  Kotlin test holds `BoardStateModels` to it. No Python test parses Kotlin source.
- Check commands on Linux: run the gate scripts in `scripts/batch.ps1` directly
  (`verify_zp_gate.py`, `verify_macro_gate.py`, `verify_pr_gatekeeper.py --self-test`,
  `build_ontology.py --check`, the schema check) and
  `./gradlew :core:test testDebugUnitTest assembleDebug -PwithX86=true`.
  `scripts/batch.ps1` is Windows-only and its `ship` command opens a non-draft PR; open a
  draft with `gh pr create --draft --base main --head <branch> --fill`. Repo rules allow
  one open `batch/*` or `claude/*` PR at a time (PR #428 was open when this plan was
  reviewed).
