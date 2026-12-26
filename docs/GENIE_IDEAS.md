# Genie vs lattice-edge: seven ideas

Read of [`Akeem1955/Genie`](https://github.com/Akeem1955/Genie) at commit `28c7728` (2026-05-18), compared with our code at `main`. Nothing here is built yet. Each idea names the file it would land in.

## The two apps in one table

| | Genie | lattice-edge |
|---|---|---|
| Build | one `app/` module, 69 Kotlin files | four modules: `core`, `app`, `runner`, plus tests |
| Engines | LiteRT-LM only | Gemini Nano (ML Kit), Gemma 4 E2B (LiteRT-LM), GGUF |
| Tool safety | risk score, then one confirm dialog | `ToolDispatch` budget, `ConfirmationBroker`, single-use hashed approvals |
| Tests | about 10% of the code | `core` unit tests gate every batch |
| Code size | `AgentOrchestrator.kt` 110 KB, `GenieAccessibilityService.kt` 92 KB | mostly small files, one job each |

Genie is a good source of small, sharp ideas. It is a bad source of structure: its files are too big and it has almost no tests. Take the ideas, not the layout.

## Ranked list

| Rank | Idea | Value | Effort | Lands in |
|---|---|---|---|---|
| 1 | Risk score before a confirm dialog | high | S | `core/.../screen/ConfirmationBroker.kt`, `app/.../tools/AndroidToolRunner.kt` |
| 2 | Post-step outcome check | high | S | `core/.../hexplan/HexPlan.kt`, `core/.../hexplan/ScreenVerifier.kt` |
| 3 | Four-tier tool failure taxonomy | medium | S | `core/.../tools/ToolBinding.kt`, `app/.../tools/AndroidToolRunner.kt` |
| 4 | Numbered screen map with node ids | medium | M | `core/.../screen/ScreenSnapshot.kt`, `core/.../hexplan/PlanParser.kt` |
| 5 | Tool sets per task profile | medium | M | `core/.../tools/ToolBinding.kt`, `core/.../tools/LocalTools.kt` |
| 6 | Learned-plan cache (skill cache) | high | L | `core/.../hexplan/HexPlan.kt` plus a new local store |
| 7 | Loop delegation (repeat one step over a list) | high | M | `core/.../hexplan/HexPlan.kt`, `core/.../hexplan/PlanExecutor.kt`, `app/.../tools/AndroidToolRunner.kt` |

`S` is about a day, `M` about a week, `L` more than a week. Value is for our next release, not in general.

## 1. Risk score before a confirm dialog

**Genie** (`tools/RiskAssessor.kt`, 207 lines) scores each call from two signals: what the tool does to the phone, and what the arguments reach. A low score runs at once. A high score must pass a biometric check. The score is a plain function, so a test can pin it.

**Why for us:** today every side-effect tool asks the same dialog. `ToolCallApprovals` already binds one approval to one call key, so a score can decide *when* to ask, not *whether* to run. The user then sees fewer dialogs for safe calls and a stronger gate for risky ones.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/screen/ConfirmationBroker.kt`: a pure `RiskScore` type next to `AuditReceipt`. The score is an argument of `authorize`.
- `app/src/main/kotlin/dev/lattice/edge/tools/AndroidToolRunner.kt`, in `execute` where `spec.sideEffect` is checked: compute the score, then pick confirm level.
- Receipt: add a `risk` field, so the audit trail says why the dialog was shown.

**Gate:** the low score must never skip the dialog for `open_url`, `fetch_url`, or any tool in `LocalTools.OUTBOUND`. Score only lowers friction for calls that change nothing off the phone.

## 2. Post-step outcome check

**Genie** (`agent/Planner.kt`) gives each plan step an `expectedOutcome`. After the step runs, the app checks the outcome. A failed check starts a replan, not a blind next step.

**Why for us:** we already have half of it. `PlanStep.expect` lists names that must be on screen *before* the step. Nothing checks the screen *after* the step. A tap that lands on the wrong row still counts as done.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/hexplan/HexPlan.kt`: add `after: List<String>` to `PlanStep`, and include it in `canonical()`, so the approval hash covers it.
- `core/src/main/kotlin/dev/lattice/edge/hexplan/ScreenVerifier.kt`: check `after` the same way `expect` is checked now.
- `core/src/main/kotlin/dev/lattice/edge/hexplan/PlanExecutor.kt`: stop with a `StopReason` when the check fails. Do not replan: our plan is fixed and approved, so a failed check ends the run.

**Gate:** `canonical()` changes, so every stored approval hash changes. Update the hash test first.

## 3. Four-tier tool failure taxonomy

**Genie** (`telemetry/ErrorTaxonomy.kt`, 19 lines) puts every failure in one of four tiers: retry, replan, ask the user, stop. `AgentState` carries `maxRetries` and `maxReplans`, both 3.

**Why for us:** our tool failures are sentences for the model. They work, but nothing counts them. A tier tag lets us log "three retryable failures in one turn" and stop the loop earlier than the 12-call budget.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/tools/ToolBinding.kt`: a `FailureTier` enum and one `tierOf(result)` function. `ToolDispatch.call` tags each `ChatEvent.ToolResult`.
- `app/src/main/kotlin/dev/lattice/edge/tools/AndroidToolRunner.kt`: each return path names its tier.
- `core/src/main/kotlin/dev/lattice/edge/debug/Journal.kt`: log the tier counts, never the text.

**Gate:** the user-facing sentence must not change. The tier is a tag on the event, not a new message.

## 4. Numbered screen map with node ids

**Genie** (`UINodeParser.kt`, `ScreenMapStore.kt`) numbers every node on screen and keeps the map for a short time. A plan step names a node id, not a pixel or a label, so a repeated label is no longer ambiguous.

**Why for us:** `PilotNode` already holds a label and bounds. Two identical labels ("Next", "Next") cannot be told apart. `PlanStep.target` is a name string.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/screen/ScreenSnapshot.kt`: a stable id per node for one snapshot (index in reading order).
- `core/src/main/kotlin/dev/lattice/edge/hexplan/PlanParser.kt` and `PlanStep`: an optional `targetId`, used only when the label matches more than one node.
- `app/src/main/kotlin/dev/lattice/edge/pilot/PilotAgent.kt`: `readPilotNodes` fills the id.

**Gate:** the id is valid for one screen only. A stale id must refuse the step, never guess. Keep the schema in `docs/keyboard.schema.json`-style form: a versioned plan format, so `canonical()` can add the id safely.

## 5. Tool sets per task profile

**Genie** (`tools/ToolProfile.kt`, `tools/ToolRegistry.kt`) gives each task profile its own small tool set. The model never sees tools that do not fit the task.

**Why for us:** `ToolBinding.bind` filters by engine, then the router picks the tools. A profile layer would also cut the prompt size on Nano and lower the chance of a wrong call.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/tools/ToolBinding.kt`: a `ToolProfile` enum and one map from profile to tool names, applied inside `bind`.
- `core/src/main/kotlin/dev/lattice/edge/tools/LocalTools.kt`: a profile tag per spec.
- `core/src/main/kotlin/dev/lattice/edge/router/`: choose the profile from the request, next to where it picks the tool list today.

**Gate:** a profile must never remove a tool the router already promised. The router's offer list wins; the profile can only narrow it.

## 6. Learned-plan cache (skill cache)

**Genie** (`agent/Planner.kt`, `data/Skill.kt`, 30 lines) saves a plan after it works: a goal pattern, the plan as JSON, and a success count. A later goal that matches replays the stored plan and skips planning.

**Why for us:** the Pilot runs a fixed approved plan. A user who does the same task twice writes it twice. A cache would offer the last good plan for a matching goal, and the user still approves it, because the hash check stays.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/hexplan/HexPlan.kt`: keep `HexPlan` as the unit; it is already hashable and text-free for typed text.
- A new store in `app/src/main/kotlin/dev/lattice/edge/data/`: Room table of goal pattern, plan body, success count. `SkillStore.kt` under `horus/` is not the place: that one installs signed bundles from the Horus origin.
- `app/src/main/kotlin/dev/lattice/edge/pilot/PilotAgent.kt`: after a `PlanRun` with `DONE`, add a success count.
- Proposal UI: show the cached plan as a draft the user can approve. Never run it without an approval hash.

**Gate:** a cached plan is untrusted input. It must pass `PlanParser` and `canonical()` again, and a private or password screen invalidates it. A Room schema change needs the migration plus `scripts/check-room-schemas.py`.

## 7. Loop delegation

**The idea:** the plan states a repeated action once, with a list of items. The host repeats the step for each item. There is no model call per item, so a plan with 10 rows costs the same as a plan with 1 row.

**Why for us:** `PlanStep` holds one `target`. A user who taps ten rows, or types ten names, needs ten steps, ten hash lines, and ten chances for the model to drift. `PlanExecutor.run` already runs steps with no model in the loop. A repeated step is the same promise, written smaller. It also removes the biggest token cost: one model turn per item.

**Where it lands:**
- `core/src/main/kotlin/dev/lattice/edge/hexplan/HexPlan.kt`: add `over: List<String>` to `PlanStep`. Write it into `canonical()` as a sorted, normalized list, so the approval hash covers every item. An empty list means one run, as today.
- `core/src/main/kotlin/dev/lattice/edge/hexplan/PlanExecutor.kt`: in `run`, expand a step with `over` into one inner attempt per item. Keep every stop rule: the plan hash check, Stop, the plan timeout, the Witness write, `ScreenVerifier.check` and Dissent run for each item. Record the item index in the Witness event.
- `app/src/main/kotlin/dev/lattice/edge/tools/AndroidToolRunner.kt`: in `execute`, let the side-effect approval cover the whole list once. The approval is bound to the full `argumentsJson`, so one dialog approves all items and no item gets a separate pass.

**Gate:** the list has a hard cap, and the plan timeout still applies, so a long list cannot outrun Stop. A failed item stops the loop; it does not skip to the next item. A side-effect tool with a list must show the user how many items it will run before the dialog.

## What not to copy

- **File size.** `AgentOrchestrator.kt` is 110 KB and `GenieAccessibilityService.kt` is 92 KB. Our small, single-job files are easier to test and review.
- **Test coverage.** Genie has 7 test files for 69 sources. Our `core` tests gate every batch; keep that.
- **One engine.** Genie uses LiteRT-LM only. Our engine choice is a feature; do not collapse it.
- **Free replanning.** Genie replans in a loop with `maxReplans = 3`. Our plan is approved by hash, so any change is a new plan and a new approval. Keep that rule.

## Next step

Pick one idea from the ranked list and make it a card. Idea 1 or 2 is a good first batch: small, testable, and both touch files that already have tests. Idea 7 is the best follow-up: it reuses the executor we already trust and it saves model calls on every long list.
