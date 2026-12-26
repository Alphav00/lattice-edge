# Phi Board Tile-State Model (EmbeddingGemma 2) — Spec

Status: approved for planning, 2026-12-25 (Chi, chat).

## Goal

Train a custom EmbeddingGemma 2 model that picks one of five Phi board tile states
(`DONE`, `GATE`, `WAIT`, `TRAP`, `FOG`) from a tile's text. Ship it as a `.litertlm`
bundle pinned in `:core`, ready for the board's tile-state choice through the MediaPipe
Decision Maker path.

## Fixed decisions

- **Training base:** `google/embeddinggemma-2`, text tower (the 270M parameters inside the
  740M model), Apache-2.0, not gated. Tokenizer revision
  `914f7f89142e33e77833254d9c9b90c3cef7303b`.
- **Toolchain:** `litetune==0.13.1` for prepare, tune, convert, verify and splice.
  `sentence-transformers==6.1.0` for the held-out choice evaluation.
- **Phone bundle:** Google's 740M file from
  `litert-community/embeddinggemma-2-740m-litert-lm`,
  `embeddinggemma-2-740m.litertlm`, 484,622,336 bytes, SHA-256
  `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`.
  Its `embedder` and `text_encoder` sections are replaced by the fine-tuned text tower.
  Every other section stays byte-identical to Google's file.
- **Bundle slot:** `models/board/phi-state-embeddinggemma-2-740m.litertlm`.
  The stock decision model (`models/decision/embeddinggemma-2-740m.litertlm`, same size and
  hash) stays pinned and unchanged for the `decide` tool and the Decide screen.
- **Input text:** `BoardStateText.text(title, sub, note)` in core, at most 400 UTF-16 code
  units, one line. The training rows use the same text. `BoardStateText` supersedes
  `PhiShadowMath.tileText` (which builds the same parts with a newline before `note:`);
  the shadow lane keeps its current builder in this plan and a later wiring plan makes it
  call `BoardStateText`.
- **Options:** ids and descriptions in `tools/board-state/questions.json`. The five ids are
  the `PhiState` names without `YOU`. This file is the label source of truth; tests do not
  parse Kotlin source.
- **Training data:** at least 60 rows per label in `tools/board-state/data/seed.jsonl`. Every row follows the label rules in `tools/board-state/questions.json` and `LABELS.md`, even when a built-in board tile shows a different state. Rows carry no title, subtitle or note fields, so the builder checks the row rules and the 400 UTF-16 unit limit only. The decider's 128-token window is checked by `litetune prepare`, which writes no split if a row is too long.
  Optional `extra_rows.jsonl` in the same schema is merged before prepare.
- **Acceptance gates:**
  1. `litetune prepare`, `tune`, `convert` and `verify` exit 0.
  2. `litetune verify` on the 740M bundle has `status == "passed"`, conversion cost
     (`centroid_k10` mean) <= 0.01, and gain over Google's base (`centroid_k10` mean) > 0.
  3. The one-shot description-anchor evaluation on held-out rows scores the float tuned
     checkpoint (`tools/board-state/build/tuned/model`) higher than the base checkpoint. It
     prefixes option descriptions and row prompts explicitly with
     `task: sentence similarity | query: ` and records that prefix in its output; it does
     not use `prompt_name="STS"`. The shipped int4 file is checked by `litetune verify` on
     the 740M bundle (gate 2), not by this evaluation.
  4. `BoardStateModels` validates the bundle's exact size, SHA-256 and `LITERTLM` header,
     and reads only `models/board/`.

## Out of scope

- Wiring the bundle into `PhiBoardScreen.kt`, `PhiBoardDraft.kt` or `PhiBoardScreen`'s draft
  flow. That is a separate plan.
- The shadow similarity lane (`PhiShadowScore.kt`).
- Download or picker UI for the board bundle. A debug build pushes the file with `adb`.
- Vision or audio towers, and any change to the stock decision model.
- Exporting live board data from a phone; `extra_rows.jsonl` accepts it when someone adds it.
- The Pixel 10 device run. It stays a device gate and is never claimed from the host.

## Limits the implementer must know

- litetune writes the fine-tuned text tower into Google's 270M text bundle. The 740M bundle
  is produced by splicing that verified text tower into Google's 740M file with litetune's
  splice machinery. If the splice refuses (a section layout it cannot read back), the build
  stops; no unverified bundle ships.
- litetune refuses any option with fewer than ten training rows. The seed file asks for 60
  per label so the 10-shot decider and the held-out split are not starved; Task 5 checks
  that each label has at least 3 held-out rows before tuning.
- MediaPipe Decision Maker anchors a choice on the option description text, not on 10
  examples per option. The description-anchor evaluation in this spec covers that path.
- The bundle is a build artifact. It is not committed to git.
- The two Python venvs live under `tools/board-state/` (`.venv`, `.venv-eval`) and are
  ignored by `tools/board-state/.gitignore`; every command calls the explicit venv binary.
- `tools/board-state/model-pin.json` is the pin source of truth for the bundle's name,
  size, SHA-256 and the two verify metrics. A Kotlin test holds `BoardStateModels` to it.
- Check commands on Linux: run the gate scripts in `scripts/batch.ps1` directly
  (`verify_zp_gate.py`, `verify_macro_gate.py`, `verify_pr_gatekeeper.py --self-test`,
  `build_ontology.py --check`, the schema check) and
  `./gradlew :core:test testDebugUnitTest assembleDebug -PwithX86=true`. `scripts/batch.ps1`
  is Windows-only and its `ship` command opens a non-draft PR; open a draft with
  `gh pr create --draft --base main --head <branch> --fill`. Repo rules allow one open
  `batch/*` or `claude/*` PR at a time (PR #428 was open when this plan was reviewed).
