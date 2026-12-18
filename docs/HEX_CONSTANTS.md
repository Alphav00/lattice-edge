# Hex system constants

The caps and defaults the Hex audit tracks, where each one lives in the code, and how a change to one
is caught.

## How it is enforced

- `core/.../hex/SystemConstants.kt` reads every constant from the place the code really uses. No number
  is typed there.
- `HexBaseline.VALUES` in the same file is the baseline of record: the one table where the audited
  numbers are written a second time, on purpose.
- `SystemConstantsTest` (core) and `SystemConstantsRowsTest` (app) fail when a live value differs from
  the baseline, when a constant has no baseline row, or when a baseline row has no owner.
- To change a cap, change the code, `HexBaseline.VALUES` and the table below in the same pull request.
  The reviewer then sees the cap move.
- On the phone, Status > Debug > System constants lists every row with the value in force. A setting
  the user changed shows as their own value with the default named under it. That is not a fault.

## The baseline

| Id | What | Value | Kind | Owner in the code |
|---|---|---|---|---|
| keyboard.rewrite_cap | Keyboard rewrite cap | 8,000 characters | fixed | `ScopeReader.WHOLE_MAX` |
| litert.window_full | LiteRT-LM window | 8,192 tokens | fixed | `GemmaWindow.FULL` |
| litert.window_reduced | LiteRT-LM window after a failed load | 4,096 tokens | fixed | `GemmaWindow.REDUCED` |
| nano.prompt_cap | Gemini Nano prompt cap | 4,000 characters | fixed | `NanoPolicy.MAX_PROMPT_CHARS` |
| context.reply_reserve | Room kept for the reply | 1,024 tokens | fixed | `ContextBudget.DEFAULT_RESERVE` |
| decision.situation_cap | Decision situation cap | 4,000 characters | fixed | `DecisionArgs.MAX_SITUATION_CHARS` |
| decision.input_window | Decision input window | 512 tokens | fixed | `MediaPipeDecisionEngine.MAX_TOKENS` |
| gguf.reply_default | GGUF reply default | 4,096 tokens | default | `LlamaCppJniBackend.MAX_NEW_TOKENS` |
| owui.min_context | Open WebUI context to set | 32,000 tokens | fixed | `OWUI_MIN_CONTEXT` |
| fallback.wait | Fallback wait | 20 s | default | `DEFAULT_FALLBACK_WAIT_S` |
| dream.proposals | Dreaming proposals a run | 10 | default | `DreamSettings.DEFAULT_MAX_PROPOSALS` |
| dream.passes | Dreaming passes a run | 5 | default | `DreamSettings.DEFAULT_MAX_PASSES` |
| dream.minutes | Dreaming time a run | 10 min | default | `DreamSettings.DEFAULT_MAX_MINUTES` |
| dream.journal_days | Dream journal kept | 30 days | default | `DreamSettings.DEFAULT_JOURNAL_DAYS` |
| overlay.tick | Companion frame tick | 33 ms | fixed | `FrameClock.CONTINUOUS_MS` |
| roam.tick | Companion roam tick | 33 ms | fixed | `Roam.TICK_MS` |
| overlay.bubble | Companion bubble size | 60 dp | default | `EdgeDock.BUBBLE_DP` |
| overlay.bubble_min | Smallest bubble | 48 dp | fixed | `EdgeDock.MIN_BUBBLE_DP` |
| overlay.bubble_max | Largest bubble | 120 dp | fixed | `EdgeDock.MAX_BUBBLE_DP` |
| overlay.sounds | Companion sounds | 1 flag (0 off, 1 on) | default | `CompanionSounds.DEFAULT_ENABLED` |
| debug.log_capacity | Debug events kept | 100 events | fixed | `DebugLog.DEFAULT_CAPACITY` |

## Where this differs from the Hex audit of 2026-12-11

The audit recorded build 848 on one phone. Four values in it no longer describe the code. Each moved
before this table existed, so the baseline starts from the code as it is on main and records the move here.

| What | Audit of 2026-12-11 | Now | Why |
|---|---|---|---|
| Keyboard rewrite cap | 4,000 characters | 8,000 | Raised in pull request 249 with the larger window. |
| LiteRT-LM window | 4,096 tokens | 8,192, with 4,096 as the retry | The window ladder of pull request 249, merged 2026-12-11. |
| GGUF reply default | 1,024 tokens | 4,096 | Raised in pull request 249. |
| Fallback wait | 60 s | 20 s default | The audit's own target was a wait of 20 s or less. 60 s was that phone's saved setting. |

The audit also named a 100 dp bubble. That was the phone's saved size. The default is 60 dp and the
allowed range is 48 to 120 dp.

## Not covered yet

The audit's speed and memory targets (time to first token, frame time, overlay memory, idle CPU) are
measurements, not constants. No test here checks them. They need the on-phone journal and a phone run.

## Phone check

1. Open Lattice Edge, then Status, then the Debug tab.
2. Scroll to "System constants". The line under the title reads "21 constants, all match the baseline".
3. Find "Fallback wait". If you changed it in Settings, it shows your value, and under it
   "Your setting. The default is 20 s".
4. Find "Companion bubble size". If you resized the bubble, it shows your size with the default under it.
