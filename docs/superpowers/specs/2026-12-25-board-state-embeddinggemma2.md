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
  units, one line. The training rows use the same text.
- **Options:** ids and descriptions in `tools/board-state/questions.json`. The five ids are
  the `PhiState` names without `YOU`.
- **Training data:** at least 60 rows per label in `tools/board-state/data/seed.jsonl`. Every row follows the label rules in `tools/board-state/questions.json` and `LABELS.md`, even when a built-in board tile shows a different state.
  Optional `extra_rows.jsonl` in the same schema is merged before prepare.
- **Acceptance gates:**
  1. `litetune prepare`, `tune`, `convert` and `verify` exit 0.
  2. `litetune verify` on the 740M bundle has `status == "passed"`, conversion cost
     (`centroid_k10` mean) <= 0.01, and gain over Google's base (`centroid_k10` mean) > 0.
  3. The one-shot description-anchor evaluation on held-out rows scores the fine-tuned model
     higher than the base model.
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
