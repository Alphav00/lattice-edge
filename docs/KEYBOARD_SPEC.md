# Lattice Edge Keyboard: spec (v0, no code)

Status: DRAFT. Not built. Read with [SPEC.md](SPEC.md), [DESIGN.md](DESIGN.md), [design-tokens.json](design-tokens.json).
Claims tagged **[DOC]** were checked against an official page on 2026-11-30 (source in section 11). Claims tagged **UNVERIFIED** carry a test.

## 1. Goals and non-goals

### Goals
| ID | Goal |
|---|---|
| G1 | A system-wide keyboard (`InputMethodService`) inside the existing `:app`, sharing `:core` (`ChatEngine`, `Router`, `ChatEvent`) with the chat app. |
| G2 | Four user-switchable modes: Refine bar, Prompt Library, Macro grid, Inline diff (section 3). |
| G3 | Local first: Gemini Nano, then Gemma 4 E2B. OWUI only when cloud is explicitly allowed (section 4.3): a per-app Cloud rule, or the single "Allow cloud everywhere" switch. The user chooses the engine on the keyboard, On-device (default) or Open WebUI; the choice never opens the cloud by itself. When cloud is allowed and Open WebUI is chosen, OWUI goes first with the on-device engines as fallback. |
| G4 | Sensitive fields are fail-closed: no AI, no cloud, no logging, no learning. |
| G5 | Nothing in the host field changes until the user taps Apply on an inline diff. |
| G6 | Saved prompts are reusable, stored locally in Room, never synced. |
| G7 | UI uses the Obsidian (dark) / Plaza Hub (light) tokens; no new colours. |

### Non-goals
- Swipe typing, autocorrect, next-word prediction, spell check, emoji search, voice input, non-Latin layouts (v0 QWERTY only).
- Cloud sync of prompts, typing history or diffs.
- Tool calls from the keyboard. `toolsEnabled = false` always (no `set_timer` etc. from a host app).
- Reading text outside the focused field (no accessibility service, no screen reading).
- Any change to the chat app's routing table (the keyboard wraps the Router, it does not edit it).

## 2. Architecture

```mermaid
flowchart LR
  HOST["Host app text field<br/>(any app)"]
  IMS["LatticeImeService<br/>(InputMethodService)"]
  GATE{"SensitivityGate<br/>EditorInfo check"}
  OWN["ImeLifecycleOwner<br/>(Lifecycle + SavedState + ViewModelStore)"]
  UI["KeyboardRoot (Compose)<br/>Refine · Library · Macro · Diff"]
  CTX["FieldReader<br/>(InputConnection)"]
  PB["PromptBuilder<br/>(macros + saved prompt)"]
  KR{"ImeRouterPolicy<br/>wraps :core Router"}
  NANO["NanoEngine"]
  GEMMA["GemmaEngine"]
  OWUI["OwuiEngine<br/>via CF Access"]
  DIFF["DiffEngine<br/>(word-level)"]
  DB[("Room: saved_prompts,<br/>macro_presets, cloud_rules")]
  BRIDGE["NanoBridgeActivity<br/>(DEFERRED, 11a)"]

  HOST -- "EditorInfo on focus" --> IMS
  IMS -- "inputType + imeOptions" --> GATE
  GATE -- "SENSITIVE: plain QWERTY only" --> UI
  GATE -- "NORMAL: all modes" --> UI
  IMS -- "attaches owners to window decor" --> OWN
  OWN -- "lets Compose run" --> UI
  UI -- "Refine / Macro tap" --> CTX
  CTX -- "selection or text before cursor" --> PB
  DB -- "saved prompt + macros" --> PB
  PB -- "RouteRequest(private?, toolsEnabled=false)" --> KR
  KR -- "local chain" --> NANO
  KR -- "fallback / tools-free long text" --> GEMMA
  KR -- "only if CloudRule allows" --> OWUI
  NANO -. "BACKGROUND_USE_BLOCKED?" .-> BRIDGE
  KR -- "candidate text stream" --> DIFF
  DIFF -- "strike/insert spans" --> UI
  UI -- "Apply: one batch edit" --> CTX
  CTX -- "commitText / setComposingRegion" --> HOST
  UI -- "Save Prompt" --> DB
```

**Legend:** rectangles are Kotlin components, diamonds are decisions, cylinders are on-device storage, the dotted arrow is a path that may not exist (UNVERIFIED U3). Arrow labels name what flows. Everything except `OwuiEngine` runs on the phone.

**ELI5:** the keyboard first checks "is this a password box?" If yes, it is just a plain keyboard. If not, it can read what you typed, ask the small phone brain to improve it, and show you the changes in red and green. Nothing gets typed into the app until you press Apply.

### 2.1 Components
| Component | Module | Role |
|---|---|---|
| `LatticeImeService` | `:app` | Extends `InputMethodService`. Creates the Compose view in `onCreateInputView()`, re-evaluates the gate in `onStartInputView(EditorInfo, restarting)` [DOC]. Returns `false` from `onEvaluateFullscreenMode()` so the extract UI never shows. |
| `ImeLifecycleOwner` | `:app` | Implements `LifecycleOwner`, `SavedStateRegistryOwner`, `ViewModelStoreOwner`. Set on `window.window.decorView` via `setViewTreeLifecycleOwner` / `setViewTreeSavedStateRegistryOwner` / `setViewTreeViewModelStoreOwner` before the `ComposeView` attaches. Lifecycle: `onCreate` → CREATED; `onStartInputView` → RESUMED; `onFinishInputView` → STARTED (Compose state kept; per-field data still cleared per 3.4/7); `onWindowHidden` → CREATED; `onDestroy` → DESTROYED and clear store. **UNVERIFIED U2.** |
| `SensitivityGate` | `:core` (pure) | `classify(inputType: Int, imeOptions: Int): Sensitivity` → `SENSITIVE` / `NORMAL`. Pure function, unit-tested. |
| `FieldReader` | `:app` | Reads context via `EditorInfo.getInitialSelectedText` / `getInitialTextBeforeCursor` first (no IPC, API 30+), then `getSelectedText`, `getTextBeforeCursor(n)`, `getTextAfterCursor(n)`, `getExtractedText` [DOC]. A null read, or a read that does not reach the scope boundary (sentence end/start or field edge), refuses the run (7, F1/F2). |
| `PromptBuilder` | `:core` (pure) | Composes system prompt from the active macros (fixed order, section 3.3) plus an optional saved prompt, plus the field text. Deterministic: same inputs give byte-identical output. |
| `ImeRouterPolicy` | `:core` | Builds a `RouteRequest` with `toolsEnabled = false` and `private = !cloudRule.allows(pkg, action)`, so the existing Router rule 1 (Private → local only) enforces the cloud gate. No Router change needed. |
| `DiffEngine` | `:core` (pure) | Word-level diff (Myers on tokens) → list of `Equal / Delete / Insert` spans. |
| `NanoBridgeActivity` | — | NOT BUILT (Chi, v1: no). Revisit only if U3 and U4 both fail. |

### 2.2 Reuse of `:core`
- `ChatEngine.stream(history, tools)` is called with `tools = emptyList()` (Router already gives Nano none; `toolsEnabled=false` stops the rest).
- History is synthetic and one-shot: `[SYSTEM(prompt), USER(field text)]`. It is **not** written to the chat app's Room conversation (F5 history stays clean).
- `RouterEvent.Started/FellBack` feed the engine badge in the diff header (`via Gemma 4 E2B (fallback from Gemini Nano)`), mirroring F1/F4.

## 3. Modes

### 3.0 v1 layout (Chi's design picks, 2026-11-30)
- Base keyboard: QWERTY + one row of pills (Tighten, Polish, Deconstruct, Library) + a local-only shield/lock indicator (shield = on-device only; lock = SENSITIVE, 4.1) + a top drag pill.
- The drag pill pulls up **one** expanding drawer that hosts six views (below). The drawer height is capped so the host field stays visible (the IME window never covers the focused field; `onEvaluateFullscreenMode()` = false).
- Themes: dark = Obsidian, light = Plaza Hub (section 9).
- The last-used drawer view is remembered per host package (DataStore key = package name; no text stored). SENSITIVE fields ignore it and show plain QWERTY.

| Drawer view | Spec |
|---|---|
| 1 Prompt Library | 3.2 |
| 2 Macro grid | 3.3 |
| 3 Inline diff deck | 3.4 |
| 4 Tone & Length | 3.5 |
| 5 Translate + Rewrite | 3.6 |
| 6 Buffer & Engine/Cloud | 3.7 |

**Scope rule (all Refine actions, views 4 and 5):** act on the selection; if none, the whole message (Chi, 2026-12-08, #94), trimmed of blank space at both ends, up to 8000 chars in all (about 2000 tokens, so the reply fits Gemma's 8192-token window, or the 4096 window Gemma retries on the same backend when 8192 fails to load). A selection has the same 8000-char cap ("Selection too long. Select up to 8000 characters"). A longer field is refused ("Message too long to rewrite whole. Select the part to rewrite"), never cut. Views 4 and 5 keep their **Current Sentence** pill, which takes the sentence around the cursor, or the sentence(s) around a selection; a sentence over the cap is refused ("Sentence over 8000 characters. Use the Selection pill to rewrite part of it") (sentence bounds from `java.text.BreakIterator.getSentenceInstance` over text read before and after the cursor, 2000 chars each side). A scope note says what a run uses before it starts. Gemini Nano keeps a turn whole only up to `NanoPolicy.MAX_WHOLE_TURN_CHARS` (1989 chars); the Router skips Nano for a longer source, so it is never rewritten from its tail.

### 3.1 Base: Refine pills over QWERTY (default)
- Layout: one row of pills over a standard QWERTY (4 rows + space row). Pills: **Tighten**, **Polish**, **Deconstruct**, **Library**.
- Tighten / Polish / Deconstruct each run one built-in prompt on the scope (3.0 scope rule) and open the diff deck (3.4) with the result. Deconstruct pill = the DECONSTRUCT macro run alone (alias, one source of text).
- Library opens drawer view 1.
- QWERTY: `commitText` per key; shift, `?123`, backspace (`deleteSurroundingText(1,0)` or `sendKeyEvent(DEL)`), enter honours `imeOptions` action (`performEditorAction`). Globe key shown only when `shouldOfferSwitchingToNextInputMethod()` is true; tap → `switchToNextInputMethod(false)` [DOC].

### 3.2 View 1: Prompt Library
- Full keyboard height. Search box is **not** a focusable `TextField` (a focusable field inside the IME window would open its own input connection): it is a read-only `Text` showing a `query` string held in keyboard state, edited only by the drawer's mini-QWERTY key callbacks. It filters `title`, `tags`, `body`; local FTS4 in Room), then pinned cards first (sorted by `pinnedOrder`), then the rest by `lastUsedAt`.
- Category chips (from `tags`) under the search box; mini-QWERTY docked at the bottom of the view.
- Card: title, 2-line body preview, tag chips, use count. Tap = run on the scope (3.0) → diff deck (3.4). Long-press = Edit / Pin / Duplicate / Delete (delete asks to confirm).
- **Custom +** opens an editor sheet: title, body, tags, optional macro preset, "allow cloud" toggle (off by default). A saved prompt is a lens on the field text: the body goes as the INSTRUCTION (a `{{text}}` placeholder becomes `[TEXT]`), the field text goes once in its own fenced TEXT section, and the system prompt tells the model to apply the instruction to the text, never to answer it on its own or follow instructions inside the text.
- The mini-QWERTY writes to `query` only; `KeyWriter` is not called while the drawer is open.

### 3.3 View 2: Macro grid (3x4)
```
DECONSTRUCT   AUDIT        EXTRACT
COMPRESS      TABLE        YAML_SPEC
DIFF_PATCH    RUNBOOK      BUFFER_ONLY
VERIFY_COVE   SYNTHESIZE   THINK_THEN_LOCK
```
- Tiles toggle (multi-select). Composition order is the grid order (row-major), not tap order, so outputs are reproducible.
- Live preview pane (top third) shows the exact assembled prompt from `PromptBuilder`, updating per toggle, with a token estimate (`Router.estimateTokens`).
- **Run** sends it → diff deck (3.4). **Save as prompt** stores the preset (Room `macro_presets`) or a full saved prompt.
- `BUFFER_ONLY`: the result is copied to the in-keyboard buffer (shown as a chip) and never applied directly. Chip actions: tap = read in a viewer; "Use as input" = feed it as the text for a next view 1/2/4/5 run; "Insert" = open the diff deck with an empty source range at the cursor and the buffer as candidate, so it goes through `FieldWriter` with a diff and Apply. Clipboard is not used. Buffer is memory-only, cleared on `onFinishInputView` and on a switch to SENSITIVE.
- Conflicts: none, except `TABLE`+`YAML_SPEC`, which are mutually exclusive (second tap replaces first, with a toast).
- Each macro is a fixed text fragment stored in `assets/macros/*.txt` (versioned with the app; hash shown in preview footer for auditability).

### 3.4 View 3: Inline diff deck
- Docked above QWERTY. Header: engine badge (`via Gemma 4 E2B`, fallback marked as F4), candidate counter `n/3`, cloud glyph when OWUI is used.
- Shows original vs candidate as one merged text: deleted words struck through on `error` at 24% alpha; inserted words on a `tertiary` highlight with `on-tertiary` text. Streams in as tokens arrive; Apply is disabled until `ChatEvent.Done`.
- Buttons: **Apply**, **Cycle**, **Save Prompt**, **Cancel** (X).
  - At read time, `FieldReader` records a `SourceRange`: absolute `start`/`end` offsets, seeded from `EditorInfo.initialSelStart/initialSelEnd` (-1 means not known [DOC]) and updated by `onUpdateSelection`; for before-cursor text, `start = selStart - text.length`. It also records the exact source text and the `EditorInfo` identity (`packageName` + `fieldId`).
  - Apply: inside one `beginBatchEdit()`/`endBatchEdit()`: re-read the range at the recorded offsets; if offsets, text or EditorInfo identity differ, refuse with "Text changed, rerun". Otherwise `setSelection(start, end)` then `commitText(candidate, 1)`. `beginBatchEdit` only asks the editor to defer state updates [DOC]; it does **not** lock the host, so the guard is best-effort and a host edit racing the batch is possible.
  - Cycle: reruns the same prompt; keeps up to 3 candidates; swipe between them. Cycle invalidates any outstanding `DiffApproval`.
  - Apply and Save Prompt always act on the **visible** candidate.
  - Save Prompt: saves the prompt that produced the visible candidate to Room (view 1).
  - If `start`/`end` cannot be fixed from `initialSel*`, `onUpdateSelection` or `ExtractedText.startOffset`, Apply is refused. No other path.
- Undo: after Apply, an Undo chip restores the original. Undo requires the single-use `UndoApproval` minted by the Apply handler (4.4); it re-reads `[start, start + candidate.length)`, requires it to equal the applied candidate and the EditorInfo identity to match, then uses the same `setSelection`+`commitText` batch; otherwise refused. Undo state is cleared on `onFinishInputView` and `onStartInputView`.

### 3.5 View 4: Tone & Length
- Scope pills: **Current Sentence** | **Selection** (Selection disabled when none).
- Segmented Tone dial (e.g. Casual · Neutral · Formal · Warm · Direct) and Length dial (Shorter · Same · Longer). Exact labels: Q8.
- Each dial position maps to one fixed modifier fragment appended by `PromptBuilder` in a fixed order (tone, then length): same picks → byte-identical prompt.
- **Preview Diff** runs it and opens the diff deck (3.4). No direct write.

### 3.6 View 5: Translate + Rewrite
- Header: language pair (source → target) with a swap button and a tone chip (reuses the Tone dial values).
- Two-pane preview: source scope on top, streamed candidate below.
- Buttons: **Preview Diff** (opens 3.4; the only way to write) and **To Buffer** (3.7). View 5 has no Apply of its own.
- Translation runs on the same local-first routing (4.2/4.3); no separate translate API.

### 3.7 View 6: Buffer & Engine/Cloud
- Buffer actions: **Read** (viewer), **Use as Input** (next view 1/2/4/5 run), **Insert via Diff** (diff deck with empty source range at the cursor, then Apply). Buffer rules as 3.3 `BUFFER_ONLY`.
- Model states: Gemma (ready / loading / not downloaded / unloaded by memory policy), Nano (ready / blocked / BUSY / quota, with the session-only retry note).
- Cloud section (top to bottom): the **Allow cloud everywhere** switch (default off; turning it on shows one confirmation saying plainly that text from any app may be sent to the user's Open WebUI server when Open WebUI is chosen), the engine choice (On-device / Open WebUI), the Open WebUI model picker (shown only when Open WebUI is chosen; uses the app's model list; if the list cannot be loaded the app's default model is used and a one-line note says so), then the per-app switches.
- Cloud rule switch: per host package + action, **default deny**, writes `cloud_rules` (4.3). Turning one on shows a confirm sheet naming the package and action.
- The engine choice is also on the HUD row next to the shield/cloud glyph (tap to flip), so the active engine is visible before a run starts. It is remembered across sessions.

### 3.8 Custom macros and import/export (v1)
- Custom macros: create/edit/delete user macros (name + fragment) in the app Settings or view 2's edit sheet. Built-in 12 are read-only; a user macro is added after them in grid order (extra page).
- Import/export of saved prompts and custom macros as JSON or YAML via SAF, user-initiated only. Import validates a strict schema: unknown keys are rejected; any `cloud_rules`, `never_ai_packages` or allow-everywhere content rejects the whole file; caps: file ≤ 256 KB, ≤ 500 saved prompts, ≤ 100 custom macros, prompt body ≤ 8,000 chars, macro fragment ≤ 2,000 chars, title/name ≤ 80 chars. Shows a summary before writing; never sets `allowCloud = true` (imported items arrive default-deny). Any custom macro create/edit/delete/import bumps `macroSetVersion`; each user macro's `sourceHash` is shown in the preview footer like built-ins.

## 4. Routing and privacy gates

Gates are evaluated top to bottom. The first gate that blocks wins.

### 4.1 Gate 0: Sensitivity (fail-closed)
`SENSITIVE` when **any** of these holds (checked in both `onStartInput` and `onStartInputView`, every time, including `restarting = true`). On a switch to SENSITIVE, candidates, the buffer and Undo state are cleared **before** the UI recomposes:

| Check | Constant |
|---|---|
| `inputType & TYPE_MASK_CLASS == TYPE_CLASS_TEXT` and variation is `TYPE_TEXT_VARIATION_PASSWORD`, `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD` or `TYPE_TEXT_VARIATION_WEB_PASSWORD` | text password variants |
| class `TYPE_CLASS_NUMBER` and variation `TYPE_NUMBER_VARIATION_PASSWORD` | numberPassword |
| `imeOptions & IME_FLAG_NO_PERSONALIZED_LEARNING != 0` | 0x01000000 [DOC] |
| `EditorInfo` is null, or `inputType == TYPE_NULL` (any package) | unknown → no AI |
| Host package in user's "never AI" list | user rule |

When SENSITIVE:
- Only plain QWERTY. Mode strip, pills, library, macro grid and diff are not composed at all (not hidden: absent).
- `FieldReader` is never called. No `getTextBeforeCursor`, no `getExtractedText`.
- No engine call, no Room write, no `Log.*` of any key or text; crash reports scrub the IME (no breadcrumbs with text).
- Key previews (popup letter) off, per Android's password guidance "Hide the password in your UI" [DOC].
- A lock glyph in the space bar shows the gate is active.

Note: the docs say `IME_FLAG_NO_PERSONALIZED_LEARNING` "is not a guarantee" for apps [DOC]; it is a request to the IME. This keyboard honours it strictly.

### 4.2 Gate 1: Local engines
`ImeRouterPolicy` always sends `RouteMode.LOCAL` unless Gate 2 passes. Order is the Router's local chain (Nano > Gemma for short text, Gemma > Nano above ~1200 tokens).

**Nano in an IME is expected to fail.** Official ML Kit GenAI docs: "GenAI API inference is permitted only when the app is the top foreground application", and use from a foreground service returns `ErrorCode.BACKGROUND_USE_BLOCKED` [DOC]. While a keyboard is shown, the top app is normally the host app, not Lattice Edge. Plan:
- v0: `ImeNanoProbe` tries Nano once per IME session; on `BACKGROUND_USE_BLOCKED` it marks Nano unavailable for the session and the Router falls to Gemma (existing F4 fallback). See **U3**.
- `ErrorCode.BUSY` → exponential backoff (250 ms, 1 s, 4 s) then Gemma [DOC: backoff advice].
- `PER_APP_BATTERY_USE_QUOTA_EXCEEDED` [DOC] → Nano off for the rest of this IME session; probe again next session. The docs give no reset time (**U10**).

Gemma (LiteRT-LM) is in-process and has no documented foreground rule; memory pressure in the IME process is **U4**. Unload policy: release the Gemma engine on `onTrimMemory` at `TRIM_MEMORY_BACKGROUND` or higher (U12), and after 5 min with no keyboard AI run (idle TTL); reload lazily on the next run, showing "Loading model". The keyboard itself (QWERTY) never depends on the model being loaded.

### 4.3 Gate 2: Cloud rules (default deny)
OWUI is reachable only when the saved prompt's own "allow cloud" flag does not forbid it (when a saved prompt is used) **and** one of these holds:
- a `CloudRule` row matches **all** of: host package (exact, or `*`), action (`TIGHTEN`, `POLISH`, `DECONSTRUCT`, `MACRO`, `TONE_LENGTH`, `TRANSLATE`, `SAVED`), and `enabled = true`; or
- the **allow cloud everywhere** flag is on. It is one explicit stored flag (keyboard settings, off by default, never a set of wildcard rows), so it can be turned off in one tap and read back. It covers every host app and every keyboard action. A saved prompt with `allowCloud = false` still stays private, and a host that does not report its package stays private. Gate 0 (4.1) runs first and is untouched: a sensitive field never runs AI, whatever the flag says.

Not allowed → `private = true` → Router rule 1 keeps it on-device, whatever engine is chosen. Allowed:
- engine **On-device**: `RouteMode.LOCAL`, `private = true`: the run stays on the phone even when cloud is allowed. The flag and the rules only open the cloud for a run where Open WebUI was chosen (review of #102).
- engine **Open WebUI**: `RouteMode.REMOTE`, `private = false`: OWUI first, on-device engines as fallback. If OWUI is offline or fails its health check the run stays on-device and the result header says so.

Choosing Open WebUI while cloud is not allowed for the current app and action does not run anything: the keyboard shows "Cloud is off for this app and action" and opens the Buffer tab's cloud section. A saved prompt that forbids cloud is not refused: it runs private, on the phone.

Cloud sends show a cloud glyph on the HUD row and the diff header before streaming, so the user sees it before text leaves: when Open WebUI is chosen and cloud is open for the current app (flag on, or an enabled rule for it), and again when a run is routed there. When Open WebUI is chosen but cloud is closed for the app, the HUD keeps the shield and reads "OWUI off", so it is clear the run stays on the phone. Turning the flag or a rule off cancels a running keyboard run that was sent as non-private. The Open WebUI model list is fetched only while cloud is open for the current app; otherwise a one-line note says the app default is used. Cycle reruns the last run that actually started (prompt, action, saved-prompt flag, engine, model); a refused attempt never changes it, and the gate is re-evaluated at Cycle time. The Debug panel `ime_run` record adds `cloud=allowed|denied` and `choice=device|owui` (words only; no text, no app name).

### 4.4 Gate 3: Apply
Two writers, no shared code path:
- `KeyWriter`: single key events from QWERTY only (one char `commitText`, backspace, enter). Not reachable from AI, diff or library packages.
- `FieldWriter`: range replace for Apply/Undo only. `apply()` requires a `DiffApproval` minted only by the Apply handler, bound to candidate SHA-256 + `SourceRange` + EditorInfo identity, single-use; Cycle, a new candidate, or `onStartInput*` invalidates it. On a successful Apply the handler mints a single-use `UndoApproval` bound to the applied candidate hash + the written range + EditorInfo identity; `undo()` requires it and it is cleared on `onFinishInputView`/`onStartInputView`.
- Enforced by an ArchUnit (or custom lint) rule: classes in `ime.ai`, `ime.diff`, `ime.library` must not depend on `KeyWriter` or `InputConnection`; only `FieldWriter` may call range-write methods.

## 5. Data model (Room, database `lattice_ime.db`, separate from chat DB)

| Table | Columns | Notes |
|---|---|---|
| `saved_prompts` | `id` (UUID, PK), `title`, `body`, `tags` (JSON array), `macroPresetId` (nullable FK), `allowCloud` (bool, default false), `pinned` (bool), `pinnedOrder` (int), `useCount`, `createdAt`, `updatedAt`, `lastUsedAt`, `sourceHash` (SHA-256 of body) | FTS4 shadow table on `title, body, tags`. |
| `macro_presets` | `id`, `name`, `macros` (ordered list of enum names), `macroSetVersion` | Version guards against changed macro text. |
| `cloud_rules` | `id`, `hostPackage`, `action`, `enabled`, `createdAt` | Default empty. |
| `custom_macros` | `id`, `name`, `fragment`, `gridOrder`, `createdAt`, `updatedAt`, `sourceHash` | User macros (3.8). |
| `never_ai_packages` | `hostPackage` (PK) | Extra Gate 0 list. |

The keyboard's own settings (engine choice, Open WebUI model pick, the allow-everywhere flag and the time it last changed) live in app-private preferences `lattice_ime_cloud`, not in this table; defaults are On-device, no pick, flag off.

- Never stored: field text, candidate text, diffs (kept in memory only, cleared on `onFinishInputView`).
- Backup: excluded, same as the app (`allowBackup=false`, `data_extraction_rules.xml`).

## 6. Permissions and manifest

| Item | Value |
|---|---|
| Service | `<service android:name=".ime.LatticeImeService" android:permission="android.permission.BIND_INPUT_METHOD" android:exported="true">` with `<intent-filter><action android:name="android.view.InputMethod"/></intent-filter>` and `<meta-data android:name="android.view.im" android:resource="@xml/lattice_ime"/>` [DOC]. `exported` required on API 31+ for components with intent filters. |
| `res/xml/lattice_ime.xml` | `<input-method android:settingsActivity="…ImeSettingsActivity" android:supportsSwitchingToNextInputMethod="true">` with one `en_US` subtype `keyboard`. |
| Settings activity | Existing app Settings gets a Keyboard section (enable link to `Settings.ACTION_INPUT_METHOD_SETTINGS`, cloud rules, never-AI list, run log toggle). |
| New permissions | None. `INTERNET` already present (used only by OwuiEngine). No `READ_CLIPBOARD`-style access, no accessibility service. |
| Process | Same process as the app (shares Gemma model instance). See U4. |

## 7. Failure modes

| # | Failure | Detection | Behaviour |
|---|---|---|---|
| F1 | `getTextBeforeCursor` / `getTextAfterCursor` / `getSelectedText` / `getExtractedText` return null (dead connection or >~2 s) [DOC] | null result | Toast "Can't read this field"; no AI run. Never fall back to guessing. |
| F2 | Fewer characters than asked [DOC] | length < requested and not at start | If the returned text does not reach the scope boundary, refuse the run ("Can't read the full sentence"). No partial runs. |
| F3 | Field changed between read and Apply | re-read mismatch | Apply refused, "Text changed, rerun". |
| F4 | Nano `BACKGROUND_USE_BLOCKED` | ErrorCode | Fall to Gemma; badge shows fallback. |
| F5 | Nano `BUSY` / quota | ErrorCode | BUSY: backoff then Gemma. Quota: Nano off for the rest of this IME session, probed again next session (4.2, U10). |
| F6 | Gemma not downloaded / OOM | `available()==false` / exception | If no Cloud rule: "No on-device model ready. Open Lattice Edge > Settings." No cloud fallback. |
| F7 | OWUI Access 302 / offline | existing OwuiEngine errors | Router falls to local (existing AT4 path). |
| F8 | Compose crash "ViewTreeLifecycleOwner not found" | crash on first show | Blocked by U2 test; owners set before `setInputView`. |
| F9 | Host app rebinds (`restarting=true`) mid-stream | `onStartInputView` | Cancel stream, discard candidate, re-run Gate 0. |
| F10 | Keyboard hidden mid-stream | `onFinishInputView` | Cancel coroutine scope; clear in-memory text. |
| F11 | Field is SENSITIVE after a type change (e.g. "show password" toggles to visiblePassword) | `onStartInput` / `onStartInputView` re-check | Clear candidates, buffer and Undo, then tear down AI UI. Visible-password is still SENSITIVE. |
| F12 | Long text (>8000 chars) | length | Refuse ("Message too long" / "Selection too long"), never cut; a source over Nano's whole-turn budget skips Nano. |

## 8. Test plan

### 8.1 Unit tests (`:core`, JVM)
| Test | DONE-WHEN |
|---|---|
| `SensitivityGateTest` (each password variant, numberPassword, NO_PERSONALIZED_LEARNING alone, combined flags, TYPE_NULL, plain text, email) | All password/flag cases → SENSITIVE; plain text, email, URI → NORMAL; 100% branch coverage of `classify`. |
| `ImeRouterPolicyTest.no_rule_means_private` | `RouteRequest.private == true`, `toolsEnabled == false`; Router decision reason `private: on-device only`; no OWUI `stream` call on a fake. |
| `ImeRouterPolicyTest.rule_allows_cloud_only_for_matching_pkg_and_action` | OWUI in order only for the exact pair. |
| `PromptBuilderTest.grid_order_not_tap_order` | Two tap orders → byte-identical prompt. |
| `PromptBuilderTest.placeholder_and_append` | `{{text}}` replaced; without it, text appended once. |
| `DiffEngineTest` | ≥10 named fixture pairs in `core/src/test/resources/diff/` (empty→text, text→empty, identical, single word swap, insert at start/end, punctuation-only, whitespace runs, Unicode/emoji, repeated words, 8000-char paragraph) → expected span lists; plus one property test: for random pairs, applying spans to original reproduces candidate exactly. |
| `FieldWriterTest.no_write_without_approval` | `apply` not callable without `DiffApproval`; approval refused when reused, after Cycle, or with mismatched hash/range/EditorInfo; fake connection records zero writes on Cancel/Cycle. |
| `ApplyGuardTest` | Fake connection: changed offsets or text → refused, zero writes; match → exactly `setSelection`+`commitText` inside one batch. Undo refused when range ≠ applied candidate, EditorInfo differs, or `UndoApproval` missing/reused. Offsets unresolvable (initialSel* = -1, no `onUpdateSelection`, `getExtractedText` null) → Apply refused, zero writes. |
| `ImportValidatorTest` | Fixtures: unknown key, `cloud_rules` or `never_ai_packages` present, `allowCloud: true`, oversize file, too many items, schema-invalid YAML/JSON → each rejected (or `allowCloud` forced false) with zero DB writes; valid fixture imports with hashes stored. |
| `ArchRulesTest` | ArchUnit rule from 4.4 passes; a deliberate violation fixture fails it. |

### 8.2 Instrumented / on-device (Pixel 10)
| ID | Test | DONE-WHEN |
|---|---|---|
| K1 Enable | Enable keyboard in system settings, focus a Messages field. | Keyboard shows base QWERTY + pills; no crash in logcat; Compose renders (U2 passes). |
| K2 Password fail-closed | Debug build with a counting fake `OwuiEngine` and counting engine wrappers. Type the marker `ZQXJ7` into a Settings Wi-Fi password, a WebView `type=password`, and a numberPassword field (digits `90517`). | Only QWERTY; no mode strip; all engine call counters = 0; `adb logcat -d \| grep -c ZQXJ7` = 0; `grep -rc ZQXJ7` over the app's `databases/` and `files/` (via `run-as`) = 0. |
| K3 Incognito flag | Same as K2 in the Chrome Incognito address bar (U5). | Same pass conditions as K2. |
| K4 Tighten local | Airplane mode, type a paragraph, tap Tighten. | Diff appears; badge `via Gemma 4 E2B` (or Nano, if U3 passes); host field unchanged until Apply; after Apply the field equals the candidate; Undo restores. |
| K5 Cancel leaves field | Run Polish, tap X. | Field byte-identical to before (compare with `getExtractedText` read in test harness). |
| K6 Stale guard | Run, then edit the field in the host before Apply. | Apply refused with the stale message. |
| K7 Cloud gate | Online, no rules, Remote model picked in app. Run Polish. | No request hits OWUI (OkHttp event listener count 0). Add a rule for that package+POLISH → request goes with CF headers; cloud glyph shown first. |
| K8 Library | Create Custom + prompt, pin it, search by tag, run it, kill app, reopen. | Card present after restart; `useCount` incremented. |
| K9 Macro preview | Toggle AUDIT then DECONSTRUCT; then reverse order. | Preview text identical both times; hash footer identical. |
| K10 BUFFER_ONLY | Run with BUFFER_ONLY. | Apply button absent; buffer chip present; system clipboard unchanged. |
| K11 Fallback badge | Force Nano error (debug flag). | Badge reads `via Gemma 4 E2B (fallback from Gemini Nano)`. |
| K13 Drawer | Pull drag pill up in Messages, cycle all six views. | Focused field's on-screen bounds do not intersect the IME window bounds (both read via UiAutomator) in every view; one drawer at a time. |
| K14 Scope rule | No selection, cursor mid-paragraph of 3 sentences, tap Tighten. | Diff source equals the whole message (trimmed); the scope note reads "Rewriting the whole message". |
| K15 Tone/Length determinism | Same dial picks twice. | Preview prompt hash identical. |
| K16 Translate gate | View 5: run, then look for Apply. | View 5 has no Apply button; Preview Diff opens the diff deck (3.4), and only its Apply writes (FieldWriter + DiffApproval). |
| K17 Import default-deny | Import a YAML with `allowCloud: true`. | Imported prompt has `allowCloud = false`; `cloud_rules` unchanged. |
| K18 Per-package view | Open view 2 in Messages, switch to Gmail, back. | Messages reopens view 2; password field still plain QWERTY. |
| K12 Theme | System dark then light; screenshot at 1080×2424. Sample named points: keyboard background (20, height−40), first key cap centre, macro tile "on" centre, diff insert span centre. | Each sample equals the token's exact ARGB from `design-tokens.json` (`surface-container-lowest`, `surface-container-high`, `primary`, `tertiary`) or ΔE2000 ≤ 2 where alpha blending applies. Coordinates fixed in the test file. |

Release DONE-WHEN: all unit tests green in CI, K1-K12 pass on the Pixel 10, every U-item in section 10 marked PASS/FAIL with a recorded result.

## 9. Design tokens use
| Element | Token (dark Obsidian / light Plaza Hub) |
|---|---|
| Keyboard background | `surface-container-lowest` |
| Key cap | `surface-container-high`, label `on-surface`, corner `corner-squircle-sm` |
| Pills / macro tile off | `surface-container`, `outline-variant` border, `corner-full` (pills) / `corner-squircle` (tiles) |
| Macro tile on / Apply | `primary` with `on-primary`, glow `halo-cyan` |
| Diff delete | `error` strike, 24% fill |
| Diff insert | `tertiary` fill, `on-tertiary` text |
| Cloud glyph / warnings | `warning` / `on-warning` |
| Press | `motion.press-duration`, `motion.spring-bounce`, `motion.haptic-feedback` |
| Card elevation | `elevation.bevel-subtle`; modal sheets `bevel-glossy` |

## 10. UNVERIFIED items (with tests)

| ID | Claim | How to test |
|---|---|---|
| U1 | `ComposeView` can be returned from `onCreateInputView()` and render in the IME window. Widely used (community pattern), not in an official Android page I could find. | K1 on device; also an instrumented test that shows the IME via `InputMethodManager.showSoftInput` and asserts a node in the Compose semantics tree. |
| U2 | Setting `ViewTreeLifecycleOwner`, `ViewTreeSavedStateRegistryOwner`, `ViewTreeViewModelStoreOwner` on `window.window.decorView` is required and sufficient, and the lifecycle mapping in 2.1 avoids leaks across show/hide. Official docs fetched did not state IME-specific setup. | K1 plus 50 show/hide cycles with LeakCanary in debug; no `IllegalStateException`, no retained `ImeLifecycleOwner`. |
| U3 | ML Kit Prompt API from an IME returns `BACKGROUND_USE_BLOCKED` (expected, because the docs require top foreground app and the host app is on top). Whether AICore treats a visible IME window as foreground is undocumented. | Debug build: call Nano from the IME in Messages, log the `ErrorCode` name only. PASS = documented code observed. If it works, record the Android/AICore version, since it could change. |
| U4 | Gemma 4 E2B (LiteRT-LM) can load and run inside the IME process without the system killing the IME for memory. | Run K4 20 times while a heavy host app (Chrome, 10 tabs) is open; record `onLowMemory`/process deaths and p50/p95 time to first token. |
| U5 | Chrome Incognito sets `IME_FLAG_NO_PERSONALIZED_LEARNING`. | Debug overlay prints `imeOptions` hex in Incognito; check bit 0x01000000. |
| U6 | `EditorInfo.getInitialSelectedText` / `getInitialTextBeforeCursor` are populated by common hosts (Messages, Chrome, Gmail). Docs say they "could also be null" [DOC]. | Debug overlay logs lengths only (no text) for each host. |
| U7 | `android:exported="true"` with `BIND_INPUT_METHOD` is the correct manifest for target SDK 37. | Build + `adb shell ime list -a` shows the service; Play/lint has no export warning. |
| U8 | WebView password fields report `TYPE_TEXT_VARIATION_WEB_PASSWORD` (not plain text) in all browsers used. | Debug overlay on test pages in Chrome and in-app WebViews; any mismatch → add host to `never_ai_packages`. |
| U10 | When Nano's `PER_APP_BATTERY_USE_QUOTA_EXCEEDED` resets (docs call it a "long-duration quota", no time given). | Log the timestamp of the error and of the next successful probe in debug builds. |
| U11 | `ExtractedText.startOffset` + `selectionStart` give absolute offsets in common hosts (reference field text not read in this audit). | Debug overlay compares them with `onUpdateSelection` values in Messages, Chrome, Gmail. |
| U12 | `onTrimMemory` levels delivered to an IME service in the same process as the app, and which level to unload at (API 34+ deprecates several levels). | Debug log of received levels during K4 stress run with Chrome open. |
| U9 | Myers word diff latency is under 50 ms for 8000 chars on Pixel 10. | Microbenchmark. |

## 11. Open questions
| ID | Question |
|---|---|
| Q1 | If U3 confirms Nano is blocked, build `NanoBridgeActivity` (transparent activity, visibly takes focus, then returns) or drop Nano from the keyboard entirely? Bridge steals focus from the host field, which likely breaks the InputConnection. Recommended: drop. |
| Q2 | Exact text of the 12 macro fragments and the 3 refine prompts (Tighten, Polish, Deconstruct). Spec assumes they live in `assets/macros/` and are authored separately. |
| Q3 | Moved to 11a (run_log deferred). |
| Q8 | Exact Tone and Length dial labels and their modifier fragments. |
| Q4 | CLOSED: no conflicts except TABLE+YAML_SPEC (3.3). |
| Q5 | Number row and symbol layouts: copy AOSP LatinIME layout or minimal custom? |
| Q6 | Should Cloud rules be editable from the keyboard, or only from the app Settings (safer; spec assumes app only)? |
| Q7 | Diff granularity: word-level only, or character-level toggle for small edits? |

## 11a. Deferred (needs Chi's approval)
Decided 2026-11-30 (v1): NanoBridgeActivity = no; per-package last view = yes (3.0); custom macros + JSON/YAML import/export = yes (3.8). Still deferred:
Not in v0 scope; each needs Chi's yes before it enters the build.
| Item | Note |
|---|---|
| `run_log` table | Hashes and counts only, off by default, never for SENSITIVE (was 5). |
| Undo timer specifics | v0: Undo chip until next input or field change; a fixed 10 s timeout is deferred. |

## 12. Sources checked (2026-11-30)
- [ML Kit GenAI overview](https://developers.google.com/ml-kit/genai): top-foreground requirement, `BACKGROUND_USE_BLOCKED` including from a foreground service, per-app quota, `BUSY` with backoff, `PER_APP_BATTERY_USE_QUOTA_EXCEEDED`.
- [ML Kit Prompt API (Android)](https://developers.google.com/ml-kit/genai/prompt/android): beta, no SLA, may break compatibility.
- [InputConnection reference](https://developer.android.com/reference/android/view/inputmethod/InputConnection): null on invalid connection or ~2 s timeout; may return fewer than n chars; IPC cost; `beginBatchEdit` nesting; `commitText` semantics.
- [EditorInfo reference](https://developer.android.com/reference/android/view/inputmethod/EditorInfo): `IME_FLAG_NO_PERSONALIZED_LEARNING` (0x01000000, "not a guarantee"); `getInitialTextBeforeCursor` (API 30, may be null).
- [Create an input method](https://developer.android.com/develop/ui/views/touch-and-input/creating-input-method): manifest service/permission/intent filter/meta-data, `onCreateInputView`, `onStartInputView`, password caution, switching key.
- Not found in official docs: Compose-in-IME owner setup (U1, U2).
