# Keyboard App Logic Audit (2026-12-23)

- **Repository:** `Alphav00/lattice-edge`
- **Base `main` commit:** `92c986de01b5461c2572d83193286fc7c64b464a`
- **Audited PR:** #431 (`feat/ime-wire-prompt-settings`, head `6f1ce4df4c56e63bea0f1312671313e05952425f`)
- **Audit verdict on PR #431:** `NEEDS_FIXES` (CI `build` exit code `1` at line `145`)
- **Scope:** Documentation-only audit. Zero changes to `.boot/`, `pathofphi.com` apex, `games.pathofphi.com`, `/cerberus`, or any file touched by open PRs #428, #431, #432, or #433.
- **Cost ceiling:** `$0.00/mo`
- **Static gates:** `ZP-01..06` clean; UTF-8, LF-only, zero trailing whitespace.

## 1. Live `InputConnection` Path

The live keyboard refinement path flows through five primary components:

1. `LatticeImeService.kt` — hosts the Android IME lifecycle, reads the target editor via `InputConnection`, and dispatches saved prompt, macro, and refine actions into `ImeController`. PR #431 leaves `LatticeImeService.kt` unchanged.
2. `ImeController.kt` (`app/src/main/kotlin/dev/lattice/edge/ime/ImeController.kt`) — coordinates `fieldContext()` reads, stream ownership (`streamOwner`), `RefineSession` preparation, outcome status/scope notes, and applying results back to the host editor via `InputConnection`.
3. `RefineSession.kt` (`core/src/main/kotlin/dev/lattice/edge/ime/RefineSession.kt`) — preserves host-field reads in `prepare()`, selects `GenerationOptions` (`sampling`, `thinking`, prompt vs. keyboard defaults), evaluates `RewriteCap.forRun`, and constructs `RouteRequest`.
4. `KeyboardPrompt.kt` (`core/src/main/kotlin/dev/lattice/edge/ime/KeyboardPrompt.kt`) — classifies runs (`isPromptRun`), resolves `includesField`, `readsPage`, `readsChat`, `sampling`, `thinking`, `resultMode`, `shouldAutoApply`, `placement()`, and delegates prompt string assembly to `PromptBuilder`.
5. `PromptBuilder.kt` (`core/src/main/kotlin/dev/lattice/edge/ime/PromptBuilder.kt`) — assembles `system()` (including `promptSystem` / `DEFAULT_PROMPT_SYSTEM` and `LENS` / `NO_NEW_FACTS` constraints) and `user()` (including `[TEXT]` field framing and `includeField`).

## 2. Unwired UI Settings Wired by PR #431

Prior to PR #431 (`feat/ime-wire-prompt-settings`, head `6f1ce4df4c56e63bea0f1312671313e05952425f`), the following settings existed in `KeyboardSettings.kt` but were not wired into the live IME execution path:

- **`PromptSettings` fields:**
  - `includeField` — controls whether the host editor's field text is included in the prompt (`PromptBuilder.user(includeField = false)`, `KeyboardPrompt.includesField`, and `ImeController` skipping `fieldContext()` when `false`).
  - `pageContext` — controls whether page context is read on prompt runs (`KeyboardPrompt.readsPage`).
  - `chatContext` — controls whether open chat context is read on prompt runs (`KeyboardPrompt.readsChat`).
  - `sampling` — controls sampling parameters for prompt runs vs. `useKeyboardDefaults` (`KeyboardPrompt.sampling`, `RefineSession`).
  - `thinking` — controls thinking mode for prompt runs vs. `useKeyboardDefaults` (`KeyboardPrompt.thinking`, `RefineSession`).
  - `result` (`PromptResultMode`) — controls how the finished output is applied, including `PromptResultMode.INSERT` (empty insert range at `s.end`).
- **`applyResultsRightAway`** — retained for chip runs and consulted via `KeyboardPrompt.shouldAutoApply()` alongside `PromptSettings.result` on prompt runs.
- **`DEFAULT_PROMPT_SYSTEM`** — wired into `PromptBuilder.system(promptSystem = DEFAULT_PROMPT_SYSTEM)` as the fallback system instruction when `PromptSettings.systemPrompt` is absent.
- **Three misleading copy strings fixed** (removing implications of freeform typing inside the 12-key macro pad IME):
  - `app/src/main/kotlin/dev/lattice/edge/ui/KeyboardPromptScreen.kt:76` — `"For saved prompts and macro runs with no chip."`
  - `app/src/main/kotlin/dev/lattice/edge/ui/KeyboardSettingsScreen.kt:181` — `"For saved prompts and macro runs with no chip"`
  - `core/src/main/kotlin/dev/lattice/edge/ime/KeyboardDefaults.kt:11-13` — `"You are a writing helper inside a 12-key macro pad. Answer in plain text, briefly. Do not add greetings or sign-offs."`

## 3. Independent Audit Findings on PR #431 (`NEEDS_FIXES`)

PR #431 is marked **`NEEDS_FIXES`** with CI `build` failing with **exit code `1` at line `145`**. All 10 verified findings are listed below:

| # | Severity | Finding | Verified Location | Impact |
| --- | --- | --- | --- | --- |
| 1 | High | Empty `USER` message when `spec.savedBody == null && includeField == false` | `KeyboardPrompt.kt:148-153`, `PromptBuilder.kt:100-108` | Model can be dispatched with an empty or blank `USER` payload, violating `ZP-04` empty-dispatch safety and producing undefined output. |
| 2 | High | `LENS`/`NO_NEW_FACTS` contradiction and dangling `[TEXT]` marker when `includeField == false` | `PromptBuilder.kt:68`, `PromptBuilder.kt:103-107` | System instructions forbid introducing new facts while the user prompt omits field text yet leaves a dangling `[TEXT]` block header. |
| 3 | High | Overbroad `isPromptRun(spec)` hijacking `Tone`/`Length`/`Macro`/`CustomMacro` | `KeyboardPrompt.kt:88-89` | Non-prompt refinement runs lacking a chip (including Tone, Length, Macro, and CustomMacro actions) are misclassified as prompt runs and unexpectedly inherit `PromptSettings`. |
| 4 | High | Destructive `state.source` overwrite before `apply()` on `INSERT` | `ImeController.kt:492-495` | `state.source` is mutated before `apply()` succeeds on `PromptResultMode.INSERT`, corrupting undo/retry state if the editor rejects the edit or focus changes. |
| 5 | Medium | `outcome.scopeNote` and `RewriteCap.forRun` ignore `includeField == false` | `ImeController.kt:267-283`, `RefineSession.kt:172-186` | User-facing scope telemetry and rewrite length caps still assume host-field text is included even when `includeField == false`. |
| 6 | Medium | Missing `owns` guard on `state.buffer` | `ImeController.kt:484-487` | Auto-apply path mutates or commits `state.buffer` without verifying active stream ownership, risking stale or cross-run overwrites. |
| 7 | Low | Duplicate branch between `RefineSession` and `KeyboardPrompt` | `RefineSession.kt:173-177` vs. `KeyboardPrompt.kt:110-115` | Divergent copies of the same run-classification/option-selection branch create maintenance drift risk. |
| 8 | Low | `KeyboardPrompt.placement()` ignores prompt runs | `KeyboardPrompt.kt:133-134` | Placement calculation does not account for prompt runs, risking mismatched range/insertion semantics relative to `PromptResultMode`. |
| 9 | Process | Base drift (`b1f88299` vs. `main` `92c986de`) | PR #431 branch base | PR #431 is based on `b1f88299294860aada17ddaf99a5a485f91cb927`, behind current `main` (`92c986de01b5461c2572d83193286fc7c64b464a`); 5 commits ahead, 0 overlapping files with `main`. |
| 10 | Gap | Zero transparency or audit-trail settings beyond `debugLog` and `showProgress` | Keyboard prompt settings surface | No dedicated user-facing transparency or audit-trail setting exists for the keyboard prompt flow (0 matches for `transparency`, `auditTrail`, or `audit_trail`); only `graph.debugLog` length/word-only events and `KeyboardSettings.showProgress` exist. |

## 4. Concrete Remediation and Acceptance Criteria

### Required Fixes Before Merge

1. **Reject or guard empty `USER` payloads (`KeyboardPrompt.kt:148-153`, `PromptBuilder.kt:100-108`):**
   - If `spec.savedBody == null && !includeField`, fail closed (do not dispatch an empty `USER` message) and surface an explicit user-facing status note.
   - Acceptance criterion: unit test proves `build()` / `prepare()` never emits a blank `USER` message when `savedBody == null && includeField == false`.
2. **Eliminate `LENS`/`NO_NEW_FACTS` contradiction and dangling `[TEXT]` (`PromptBuilder.kt:68`, `103-107`):**
   - Omit the `[TEXT]` section header completely when `includeField == false`.
   - Suppress or rewrite `LENS`/`NO_NEW_FACTS` constraints when there is no source text to ground against.
   - Acceptance criterion: prompt snapshots for `includeField == false` contain zero `[TEXT]` markers and zero contradictory `NO_NEW_FACTS` text.
3. **Narrow `isPromptRun(spec)` (`KeyboardPrompt.kt:88-89`):**
   - Explicitly exclude `Tone`, `Length`, `Macro`, and `CustomMacro` (or allowlist saved-prompt runs directly) so existing keyboard transforms keep their exact prior behavior.
   - Acceptance criterion: unit tests verify `isPromptRun()` returns `false` for `Tone`, `Length`, `Macro`, and `CustomMacro`, and `true` only for intended saved-prompt runs.
4. **Preserve `state.source` until `apply()` succeeds on `INSERT` (`ImeController.kt:492-495`):**
   - Move `state.source` update to execute only after `apply()` returns success.
   - Acceptance criterion: simulated `apply()` failure leaves `state.source` unchanged.
5. **Honor `includeField == false` in `outcome.scopeNote` and `RewriteCap.forRun` (`ImeController.kt:267-283`, `RefineSession.kt:172-186`):**
   - Omit field-scope claims from `outcome.scopeNote` and skip or adjust field-derived caps in `RewriteCap.forRun` when `includeField == false`.
   - Acceptance criterion: unit tests assert accurate `scopeNote` and cap output for both `includeField == true` and `includeField == false`.
6. **Add `owns` guard on `state.buffer` (`ImeController.kt:484-487`):**
   - Gate `state.buffer` mutation on the same `streamOwner.end(me)` / `owns` check before auto-applying or committing.
   - Acceptance criterion: stale-token callback test leaves `state.buffer` untouched.
7. **Consolidate duplicate branch (`RefineSession.kt:173-177`, `KeyboardPrompt.kt:110-115`):**
   - Extract a single shared helper in `KeyboardPrompt` and call it from `RefineSession`.
   - Acceptance criterion: single source of truth; identical behavior across both call sites verified by existing and new unit tests.
8. **Update `KeyboardPrompt.placement()` for prompt runs (`KeyboardPrompt.kt:133-134`):**
    - Explicitly map prompt runs according to `PromptResultMode` (including `INSERT` at `s.end`).
    - Acceptance criterion: unit test matrix covers `placement()` for every `PromptResultMode` value on both prompt and chip runs.
9. **Rebase PR #431 onto `main` (`92c986de01b5461c2572d83193286fc7c64b464a`) and fix CI exit code `1` (line `145`):**
   - Rebase cleanly (0 overlapping files expected), resolve the CI `build` failure at line `145`, and confirm full green CI checks.
10. **Document transparency/audit-trail gap explicitly (or track as follow-up issue):**
    - Do not add speculative placeholder toggles in PR #431. Track any future transparency or audit-trail toggle as a separate scoped PR once requirements are finalized.

### Merge Gate Checklist

- [ ] CI `build` and all JVM tests (`:core:test`, `:app:testDebugUnitTest`) pass with exit code `0`.
- [ ] Rebased cleanly onto latest `main` (`92c986de01b5461c2572d83193286fc7c64b464a` or newer).
- [ ] `git diff --check` clean; `python3 scripts/verify_zp_gate.py` reports `STATIC_GATE_VIOLATIONS=0`.
- [ ] Zero touches to `.boot/`, `pathofphi.com` apex, `games.pathofphi.com`, or `/cerberus`.
- [ ] Independent review passed (no self-merge).
