# IME-M1 — Unpack & Spec Lock

- Date: 2026-12-22
- Base: `origin/main@3aed95ac` (PR #375 merged)
- Work branch: `batch/2026-12-22-ime-m1-spec-lock` (local only; no push, no PR)
- Mockup source: Space `/My Uploads/Lattice Edge keyboard settings mockup (1).html`
  - bytes 1059435, sha256 `8ece218df2cd329308e341797009c090768ece5a088842705c8c302396a8b523`
- Unpacked copies and hashes: `docs/keyboard/artboards/manifest.json`
- Renders (headless Chromium, 390 px, deviceScaleFactor 2): `docs/keyboard/artboards/renders/`

Gate for IME-M1: OK only when zero artboards remain UNVERIFIED and zero OWUI paths remain.
Status: **zero UNVERIFIED artboards** (all four unpacked, hashed, rendered, no page errors).
OWUI paths: **zero live paths** (see §7).

Historical note: Open WebUI and Chatterbox were removed. The OWUI references below record that verification and are history.

---

## 1. The four artboards, unpacked

The mockup is a bundler page. Its manifest holds four page assets, each of which unpacks to a
self-contained page with 13 assets (3 JS + 10 woff2). Each artboard was extracted, hashed, and
rendered headless (no `pageerror`, no console error).

| # | Title | Preview px | Page sha256 | Template sha256 | Repo copy |
| --- | --- | --- | --- | --- | --- |
| 1 | Keyboard settings | 390×1520 | `51c8b5e02b3574b5be1154fb23e317216c4a2e82df2848ce502fce30954bc481` | `52fd9ba8292eb7502333710904d7d991a00f5ff5d0ff7a60bd96c1da81710af6` | `docs/keyboard/artboards/artboard1.html` |
| 2 | Edit chip: Tighten | 390×1800 | `d14940362c94113d3d46270fbcfb9aedcb0e22d0f42ec84ab41ed6564123621f` | `cc1988559f7860119959bf202d098c457a72e83ff8cde87d8468fcf211bc236f` | `docs/keyboard/artboards/artboard2.html` |
| 3 | Tones and Translate | 390×1800 | `f5632d722a27b6a2e4d21b509b128ed2cdeb3899d4ea19f7b09c152108493d40` | `9fe56fcae43e952c1550abcff68d8f98b0cd642195c693fb1dbc7756ddf52b33` | `docs/keyboard/artboards/artboard3.html` |
| 4 | Prompt from the keyboard | 390×1760 | `d9c1811a7a486611cf3e950ad61520407159856299989185df11929636842c0f` | `7abc317556a24770ef6b28b98f04ef72ed9a95707499347b928ebfddbc0df9ed` | `docs/keyboard/artboards/artboard4.html` |

`manifest.json` is the authority for the digests; this table is a reading aid.

## 2. Artboard 1 — Settings › Keyboard

Controls, exactly as drawn:

- **Model for keyboard runs** card
  - Engine: segmented **Auto | Gemma | GGUF**, Auto selected; "On-device" label with green dot.
  - Engine help: "Auto tries Gemma, then GGUF. Nano is not offered in the keyboard."
  - "Use the open chat's settings": switch **off**.
  - Temperature **0.2** ("Low keeps rewrites close to your words.")
  - Top-k **40**, Top-p **0.90**
  - Max output **1.5 × input, min 128 tokens**
  - Thinking: switch **off** ("Off makes rewrites faster.")
- **Refine chips** card, four rows with chevrons:
  - Tighten — "Field or selection · no context · 0.2"
  - Polish — "Field or selection · no context · 0.2"
  - Deconstruct — "Field or selection · page context · 0.4"
  - Macros (12) and custom — "Shared rules, edit each one"
- **More** card
  - Tones and Translate — "10 tones · 7 languages"
  - Prompt from the keyboard — "When you type a request with no chip"
  - Apply results right away — switch **off** ("Off: results wait in the Diff view for Apply.")
  - Show what it's doing — switch **on** ("Reading page…", "Waiting for Gemma…" before the first word.)
- Footer: "Never-AI apps and password fields are set in Privacy, not here."

## 3. Artboard 2 — Edit a chip: Tighten

- Instruction text field: "Tighten the text: remove filler, keep meaning and voice." + "Reset to default" link.
- Three rule switches, all **on**: "Same language as the text", "Never longer than the original", "Return only the rewritten text".
- What it reads:
  - Your text: segmented **Selection, else field** | Whole field. "Up to 8,000 chars. Longer text is refused, not cut."
  - Page on screen: switch **off** ("On: adds up to 1,200 chars read from the app behind the keyboard.")
  - Open chat: switch **off** ("On: adds up to 4,000 chars of the chat you last had open.")
  - Where context goes: segmented **Before the instruction** | After the instruction.
- Model: "Use the keyboard defaults" switch **on** ("Gemma or GGUF · temperature 0.2 · top-k 40 · top-p 0.90").
- Result: segmented **Show diff** | Apply now | Copy.
- Preview ("What the model gets") system block, five lines, verbatim:

  ```
  Follow the instruction on the user's text. Reply with the result only, no preamble.
  Tighten the text: remove filler, keep meaning and voice.
  Reply in the same language as the text.
  Never make it longer than the original.
  Return only the rewritten text. Do not wrap it in quotes. No commentary, no leading blank lines.
  ```

  Preview user block, verbatim:

  ```
  <text>
  hey so i just wanted to say that i think we should maybe move the call to friday if thats ok
  </text>
  ```

  Caption: "New: your text is fenced, so the model edits it instead of answering it."
- Buttons: outlined **Test on this text**, filled **Save**.

## 4. Artboard 3 — Tones and Translate

- Tones: ten rows — Casual, Neutral, Formal, Warm, Direct, Professional, Confident, Empathetic, Playful, Persuasive — each with a visibility switch and a text field. Neutral adds nothing. Link "Add a tone".
- Translate: Instruction field "Translate the text into {language}. Keep names, numbers and formatting."; Languages as checked chips — English, Spanish, French, German, Italian, Portuguese, Japanese — plus a dashed "Add language" chip; switch "Include page and chat context" **off** ("Off for Translate.").

## 5. Artboard 4 — Prompt from the keyboard

- System prompt field: "You are a writing helper inside a phone keyboard. Answer in plain text, briefly. Do not add greetings or sign-offs."
- What it sees: segmented **Prompt only** | Prompt + field (selected). Page on screen **off** (1,200 chars), Open chat **off** by default (4,000 chars).
- Model: "Use the keyboard defaults" **off**; Temperature **0.7**, Top-k **64**, Top-p **0.95**, Max output **512 tokens**, Thinking **off**.
- Result: segmented **Insert** | Replace | **Preview** selected.
- Preview: system prompt, then user `write a reply saying yes to friday`, then `<text>` / `(what is already in the box)` / `</text>`.
- Buttons: outlined **Reset**, filled **Save**.

---

## 6. Diff against the existing IME (base `origin/main@3aed95ac`)

| Drawn control | Today in code | Verdict |
| --- | --- | --- |
| Engine segmented Auto/Gemma/GGUF | `ImeRouterPolicy.request` hardcodes `choice = ModelChoice.Auto` (`core/src/main/kotlin/dev/lattice/edge/ime/ImeRouterPolicy.kt:33`); the Router's local chain may still pick **Nano** for a short turn (`core/src/main/kotlin/dev/lattice/edge/router/Router.kt:815`, `:825`) | **new** — needs an explicit keyboard chain that never offers Nano |
| Temperature / top-k / top-p per keyboard run | Keyboard borrows the chat's options: `optionsProvider = { genOptionsCached }` (`app/src/main/kotlin/dev/lattice/edge/AppGraph.kt:211`, `:230`, `:235`); engines read it at `GemmaEngine.kt:438`, `GgufEngine.kt:427`, `NanoEngine.kt:93` | **new** — `RouteRequest`/`TurnContext` need an `options` field |
| "Use the open chat's settings" (off) | Always on (the borrow above) | **new** switch |
| Max output 1.5× input, min 128 | `RewriteCap.MULTIPLIER = 1.5`, `FLOOR = 128` (`core/src/main/kotlin/dev/lattice/edge/ime/RewriteCap.kt:16`, `:17`) | **already matches** — the slider moves the multiplier (D9) |
| Thinking off | `ImeRouterPolicy` sets `thinking = false` (`ImeRouterPolicy.kt:37`) | **already matches** for chips; artboard 4's own switch is new |
| Chip scope Selection,else field / Whole field | `ScopeReader` with `WHOLE_MAX = 8000` (`core/src/main/kotlin/dev/lattice/edge/ime/ScopeReader.kt:118`); refusal, not truncation | **already matches** |
| Page on screen (1,200 chars) | Page block cap today is `ScreenContext.LOCAL_MAX_CHARS = 8_000` (`core/src/main/kotlin/dev/lattice/edge/screen/ScreenContext.kt:38`); the 1,200 figure is `ImeController.FIELD_READ` (`app/src/main/kotlin/dev/lattice/edge/ime/ImeController.kt:566`), the field window, not the page cap | **new + must disambiguate** (D4) |
| Open chat (4,000 chars) | Chat block local cap is 4,000 (`ImeController.kt:356`) | **already matches** |
| Page/chat per-chip switches (off for Tighten/Polish) | Context is merged unconditionally: `mergeBlocks(mergeBlocks(field, page), chat)` (`ImeController.kt:258`) | **new** — the cause of the Tighten bug |
| Where context goes (before/after) | No placement control; context is attached via `RouteRequest.screen` | **new** — placement must move into `PromptBuilder.system` |
| Text fenced as `<text> … </text>` | `PromptBuilder.user` sends the text bare unless a saved prompt exists (`core/src/main/kotlin/dev/lattice/edge/ime/PromptBuilder.kt:95`–`:99`) | **new** — the second cause of the Tighten bug |
| Strip echoed `<text>` tags from the candidate | No strip step on the candidate | **new** |
| Tone rows, editable text | `Tone` is a fixed enum of 10 (`core/src/main/kotlin/dev/lattice/edge/ime/Macros.kt:26`–`:33`) | **new** — saved text per tone, plus user-added tones (D7) |
| Translate instruction wording | Code builds "Translate the text into $it." (`PromptBuilder.kt:70`) | **change** to the drawn wording (D6) |
| 7 languages + "Add language" | `LANGS` list of the same 7 (`app/src/main/kotlin/dev/lattice/edge/ime/views/Drawer.kt:406`) | **matches**; "Add language" is new |
| Result: Show diff / Apply now / Copy | Drawer offers Preview Diff and Copy (`Drawer.kt:369`); no per-chip Apply-now mode | **partial** |
| Apply results right away (off) | No such global switch | **new** |
| Show what it's doing (on) | Status strings exist for the assist path, not the keyboard | **new** |
| Prompt-from-keyboard screen | No keyboard-only prompt input path | **new** (phase 5) |
| Macros (12) and custom | 12 built-ins in `Macro` (`Macros.kt:6`–`:19`) plus `CustomMacro` | **matches** (D8: link to the Library) |

**Tighten root cause, confirmed in code.** Three causes, all present on this base:

1. `ImeController.kt:258` merges page and chat context into every keyboard run, after the
   instruction (`LocalPrompt.system` appends a context block after the system text).
2. `PromptBuilder.kt:95`–`:99` sends the text bare, so the model answers it instead of editing it.
3. `AppGraph.kt:211`/`:230`/`:235` hand the keyboard the open chat's sampling, so a rewrite can run
   at temperature 1.0.

## 7. OWUI paths (historical: zero live paths)

Zero live Open WebUI paths remain:

- The only OWUI strings in `app/src/main` are the one-time retirement cleanup (`app/src/main/kotlin/dev/lattice/edge/data/RetiredSettings.kt:25`, `:30`, `:33`) and comments naming what was removed (`app/src/main/kotlin/dev/lattice/edge/ime/data/ImeDatabase.kt:28`, `:44`, `:177`; `app/src/main/kotlin/dev/lattice/edge/defense/DefenseAppFunctions.kt:97`).
- `SavedPromptEntity.allowCloud` and `cloud_rules` are retained columns/tables so the saved database needs no migration; nothing reads them (`ImeDatabase.kt:28`, `:44`).
- The keyboard request path is on-device by construction: `ImeRouterPolicy.request` sets `mode = RouteMode.LOCAL`, `private = true`, `toolsEnabled = false`, `ephemeral = true` (`ImeRouterPolicy.kt:28`–`:38`).

## 8. Local-only policy for artboard 4 (locked)

The keyboard-only prompt is a phone-only path:

- Engine choice: Gemma or GGUF only. Nano is never offered on any keyboard screen (artboard 1 says so explicitly). Any keyboard `RouteRequest` must carry an explicit `ModelChoice.Local(GEMMA|GGUF)` or a local chain that excludes Nano.
- Turn context: `TurnContext(thinking = false)` by default; thinking is a per-screen switch, and artboard 4 draws it off. The prompt's own cap is 512 tokens (artboard 4), the chips' cap is `RewriteCap` (1.5× input, floor 128).
- Conversation lock: one keyboard run at a time per engine; `GemmaEngine.convLock` (`app/src/main/kotlin/dev/lattice/edge/engine/GemmaEngine.kt:107`) is held for the turn and released in the engine's own finally (`GemmaEngine.kt:656`–`:663`). A cancelled run must unwind that lock without a `release()`.
- Timeout and Cancel: a bounded timeout with a cancel path; on timeout the engine is **not** released (the model stays loaded for the next run). `release()` happens only on an explicit reset or model swap.
- No cloud route, no tools, no chat persistence: `RouteMode.LOCAL`, `toolsEnabled = false`, `ephemeral = true` (`ImeRouterPolicy.kt:28`–`:38`).

## 9. Fonts and database (signed)

- **Fonts.** The mockup bundles JetBrains Mono and Plus Jakarta Sans, both SIL OFL 1.1. The app
  already ships both as bundled resources — `app/src/main/res/font/jetbrains_mono.ttf`,
  `app/src/main/res/font/plus_jakarta_sans.ttf`, bound as `InstrumentSans` / `InstrumentMono`
  (`app/src/main/kotlin/dev/lattice/edge/ui/theme/Type.kt:27`–`:28`) — and already carries the
  licence texts at `app/src/main/assets/licenses/OFL-JetBrainsMono.txt` and
  `OFL-PlusJakartaSans.txt`. **No new font is required and no new licence file is needed.**
  The mockup's own licence block agrees (JetBrains Mono and Plus Jakarta Sans, OFL 1.1).
- **Database.** Settings live in the DataStore `SettingsRepository` (62 preference keys,
  `app/src/main/kotlin/dev/lattice/edge/data/SettingsRepository.kt:201`–`:238`), not Room. The
  keyboard screens add preferences (per-chip settings, keyboard sampling defaults, tone text,
  language list, prompt-screen settings). **No Room schema change and no migration is needed**;
  `ImeDatabase` stays at version 2 (`app/src/main/kotlin/dev/lattice/edge/ime/data/ImeDatabase.kt:160`).
  Chip/tone/prompt overrides go in DataStore as structured strings, matching the existing pattern
  (for example `dream_settings`, `gen_options_default`).

## 10. Open decisions carried forward

| # | Decision | Status |
| --- | --- | --- |
| D1 | NPU ignores temperature/top-k/top-p (`GemmaNpu.samplerAllowed` is false for NPU) | **DECIDED (Chi, 2026-12-22): force GPU for keyboard runs**, so the sliders always work. The keyboard never asks for the NPU backend; a keyboard run on NPU would silently ignore the temperature the user set. |
| D4 | Page cap: drawn 1,200 vs code 8,000 (`ScreenContext.kt:38`) | **DECIDED (Chi, 2026-12-22): page 1,200 and chat 4,000 as drawn, both editable settings; the field window stays 1,200 per side.** Carried in `KeyboardSettings.pageContextChars` and `chatContextChars`. |
| D7 | "Add a tone" needs a model change (`Tone` is an enum pinned by tests) | Recommend: keep the enum with saved text plus a hidden flag; user-added tones in a separate list. Ask before the model change. |
| D9 | What the "Max output" slider moves | Recommend: the multiplier, 0.5–3.0 in 0.1 steps; the floor stays 128. |
| D10 | Per-chip Result vs the global "Apply results right away" | Recommend: per-chip Result wins; the global switch is the default for chips that were never edited. |
| D11 | "Test on this text" runs a real request | Recommend: include it only if it goes through the keyboard request path (on-device, private, no tools); otherwise defer with Chi's OK. |
| D12 | Artboard 4's defaults | Take the drawn state as the defaults (0.7 / 64 / 0.95 / 512, thinking off, chat off). |
| D2/D3/D5/D6/D8 | Prompt wording, `<text>` fencing everywhere, context defaults for macros/saved prompts, Translate wording, Macros row link | Settled in the v2 plan (2026-12-20); applied as written in §6. |

## 10a. IME-M2 slice S1 - built on this lock

Branch `batch/2026-12-22-ime-m1-spec-lock`, commits `f7fcdf2d` (this lock) and `c09da802` (the slice).

What landed:

- `core/src/main/kotlin/dev/lattice/edge/ime/KeyboardSettings.kt` - the keyboard's own settings: engine
  (Auto / Gemma / GGUF, never Nano), sampling (0.2 / 40 / 0.90 / 1.5x / floor 128), the "use the open
  chat's settings" switch (off), per-chip settings (instruction, three rule switches, scope, page and chat
  context, placement, result mode), tone lines, the language list, the Translate instruction and the
  keyboard-only prompt's settings (0.7 / 64 / 0.95 / 512, chat off).
- `core/src/main/kotlin/dev/lattice/edge/ime/KeyboardDefaults.kt` - the drawn defaults as constants.
- `core/src/main/kotlin/dev/lattice/edge/ime/KeyboardPrompt.kt` - the text fenced as `<text> ... </text>`,
  `stripFence` for an echoed fence, and the context block headed as reference data, placed before or after
  the instruction as the chip says.
- `app/src/main/kotlin/dev/lattice/edge/ui/KeyboardSettingsScreen.kt` - Settings > Keyboard (artboard 1).
- `app/src/main/kotlin/dev/lattice/edge/data/SettingsRepository.kt` - one DataStore key
  (`keyboard_settings`) holding the whole blob. No Room change; `ImeDatabase` stays at version 2.

Tests: `KeyboardSettingsTest` and `KeyboardPromptTest` in `:core`.

**Not yet wired**: `KeyboardPrompt` and `KeyboardSettings` are the new shapes, but the live IME run path
(`ImeController.run`, `RefineSession.request`) still sends the old prompt and still merges page and chat
context unconditionally. That wiring is slice S2 (the Tighten fix), the next branch. The D1 GPU rule and
the D4 context sizes are stored in the settings model; the run path does not read them yet.

## 10b. IME-M2 slice S2 - the live path wired

Same branch `batch/2026-12-22-ime-m1-spec-lock`, local only. No push, no PR, no merge.

What landed:

- `KeyboardPrompt` gained the run-level shape: `chipName` (Tighten / Polish / Deconstruct; the
  DECONSTRUCT macro is the Deconstruct chip, spec 3.1), `chip`, `readsPage`, `readsChat`,
  `placement`, `user(spec, text)` and `system(spec, keyboard, context)`.
- `RefineRequest` and `RefineRun` carry `keyboard: KeyboardSettings`; `RefineRun` also carries the
  `context` the host read, so Cycle re-sends exactly what the first run sent.
- `RefineSession.request(run, text)` now builds the prompt through `KeyboardPrompt`: the text fenced,
  the context where the chip says, and `choice = keyboard.modelChoice()` (Auto / Gemma / GGUF, never Nano).
- `ImeRouterPolicy.request` takes `choice` (default `ModelChoice.Auto`, so nothing else changes).
- `ImeController.run` reads the keyboard settings per run, reads the page only when the run's chip asks
  and the chat only when the chip asks, cuts each to the D4 caps (`pageContextChars` 1,200,
  `chatContextChars` 4,000), and puts the merged block into the prompt instead of attaching it as a
  screen block. The field block is unchanged (still skipped for a whole-field rewrite).

Decisions taken by Chi on 2026-12-22 for this slice:

- Per-run sampling (`RouteRequest`/`TurnContext` `options` + the three engines) is **deferred** to its
  own slice: it would tie the prompt fix to a cross-backend regression. The keyboard still borrows the
  open chat's sampling until then, so S2 does not by itself fix the inherited-sampling half of Tighten.
- D1 (force GPU for keyboard runs) is **deferred** to its own slice: the backend is bound at model load
  (`GemmaEngine.kt:263`), so a per-run switch would mean an implicit reload.
- A run with no chip (a macro other than DECONSTRUCT, a tone, a translation, a saved prompt) reads
  neither the page nor the chat.

Still not wired after S2: the per-chip instruction and the three rule switches, the per-chip Result mode
and the global "Apply results right away", `KeyboardSampling.maxOutputMultiplier` / `maxOutputFloor`
(the output cap still comes from `RewriteCap`), tone lines, the language list, and artboards 2-4's
screens. `maxTokens` and `thinking = false` are unchanged.

Tests: `KeyboardRunPromptTest` (fencing, chip resolution, what a run may read, context placement, engine
choice) plus the updated `RefineSessionTest` rows, in `:core`.

## 12. Push record (2026-12-22)

- Branch `batch/2026-12-22-ime-m1-spec-lock` is on the remote. **No pull request was opened and nothing was
  merged.**
- The push went through the connected GitHub app, which writes text only and commits one file set per call,
  so the remote history does not mirror the four local commits one-to-one. The **file contents are
  identical**: every one of the 20 pushed text files has the same git blob SHA on the remote as in
  `3292d686` (checked file by file against the remote tree).
- The four artboard renders (`docs/keyboard/artboards/renders/artboard*.png`, 876 KB of binary) are
  **not on the remote**: the app cannot write a binary file, and a base64 copy would be a text file that
  no image viewer opens. Chi's decision (2026-12-22): the remote keeps the self-contained artboard HTML
  and `manifest.json` (which carries the sha256 of every render), and the PNGs stay local.
- Local commits: `f7fcdf2d` (this lock), `c09da802` (S1), `692fec1e` (D4 sizes), `3292d686` (S2), plus
  this record. The branch stays unmerged until the S2 CI run is green.

## 11. Verification notes

- The build ran locally in this sandbox: JDK 21 (Temurin), Android SDK 37.2 (platform, build-tools
  37.0.0, NDK 28.2), all under `tools/`, outside the repo.
- `:core:test`, `:runner:test` and `:app:testDebugUnitTest` all pass (BUILD SUCCESSFUL).
- `:app:compileDebugKotlin` succeeds.
- Local gates: dp ratchet 553/553 (unchanged), ZP 0 violations over 406 files, PR gatekeeper PASS
  over 1075 files, Room schema check OK (`ImeDatabase` version 2, `AppDatabase` version 7).
- No OWUI path was added, removed or edited by this change.
- No Drive, Gmail or GitHub write was made. The branch is local; the working tree change is
  docs and artboard copies only.
