# Agent System Review: OpenClaw and Android Peers

Status: draft research with guardrail code. Base: `main` at `d2374ec` (2026-12-13).

**Historical note:** Open WebUI and Chatterbox were later removed. Mentions of the Open WebUI remote path below are history; the app is local-only now.
Method: source review and public documentation. No device or emulator was used. OpenClaw was not
decompiled; its public docs and repository are cited below.

## 1. Scope

This note compares the on-device agent path in lattice-edge with OpenClaw and three public Android
peers. It records what the phone does today, which parts are strong, which parts are missing, and
the two guardrails added in this change. It does not benchmark a model or claim runtime behaviour.

## 2. The agent path today

```
user turn
  -> Router.decide            route by Private, screen, image, local/remote, tools
  -> ChatEngine.stream        LiteRT-LM (Gemma), Nano, GGUF or Open WebUI
  -> ToolBinding              keep only the requested tools the engine can bind
  -> ToolDispatch             event pair per call, result cap, call budget
  -> AndroidToolRunner        schema check, seven tools, confirmation for side effects
  -> ConfirmationBroker       single-use approval bound to tool + arguments, audit receipt
  -> Android intent / Room    timer, browser, notes, battery, clock, decision model
```

Evidence:

- `Router` applies hard rules for Private, screen context and images, then chooses an engine and a
  fallback order (`core/src/main/kotlin/dev/lattice/edge/router/Router.kt`).
- `LocalTools` defines seven tools: `get_time`, `battery_status`, `set_timer`, `open_url`,
  `remember`, `recall`, `decide` (`core/src/main/kotlin/dev/lattice/edge/tools/LocalTools.kt`).
- `ToolBinding` gives Nano no tools and Gemma the full local set; a request binds only the tools it
  asks for (`core/src/main/kotlin/dev/lattice/edge/tools/ToolBinding.kt`).
- `ToolDispatch` reports one `ToolCall` and one `ToolResult` per call, refuses tools outside the
  binding, caps each result at `ContextBudget.TOOL_RESULT_MAX_CHARS` (2000 characters), and bounds
  the calls one engine stream may make.
- `AndroidToolRunner` asks `ConfirmationBroker` before `set_timer`, `open_url` and `remember`. Its
  `runWithContext` checks every call against the tool's `ToolSpec` before JSON flattening, so the
  on-device path and the Open WebUI path share one check.
- `ConfirmationBroker` binds one approval to one call (session, tool and arguments), allows one use,
  expires unused approvals after 300 s, and keeps 200 receipts in memory.
- `ChatRepository.send` holds `oneAtATime`, so one phone turn runs at a time.
- `DreamWorker` runs a nightly memory pass; notes have a private flag, and `recall` returns private
  notes only to an on-device model.
- `SkillStore` downloads content-addressed bundles but does not unpack or run them; the repository
  says so in `docs/HORUS_COCKPIT.md` line 30.

### What is already stronger than most peers

1. **Approval is bound to content, not to a server id.** A reused Open WebUI call id cannot carry an
   approval to different arguments (`AndroidToolRunnerContractTest`).
2. **Private and screen turns cannot reach Open WebUI.** The rule is applied in `Router.decide`, and
   the run also skips OWUI in defence in depth.
3. **Tools are bound per engine and per call.** Nano and GGUF are never offered a tool they cannot
   call; an unoffered tool is refused without reaching the runner.
4. **Tool output is capped before it returns to the model.** This protects the context window from a
   large note or page.

## 3. How OpenClaw shapes the same problem

| Concern | OpenClaw | lattice-edge today |
| --- | --- | --- |
| Entry | One long-lived Gateway daemon, typed WebSocket API, clients and nodes | App process; no gateway |
| Run identity | `agent` returns `{runId, acceptedAt}` at once; `agent.wait` returns the terminal state | One suspended `send` call |
| Ordering | Runs serialized per session and through an optional global lane | `ChatRepository.oneAtATime` serializes all turns |
| Tools | Tool resolution after agent, channel and surface policy; hooks before and after a call | Per-engine binding and a fixed seven-tool set |
| Retries | Idempotency keys required for side-effecting methods; bounded retry budget | No idempotency cache; approvals are single-use |
| Limits | Run timeout, model idle timeout, tool execution deadline | Router first-reply wait; no per-tool deadline |
| Audit | Metadata-only audit ledger projected from lifecycle and tool events | 200 in-memory receipts per broker; optional `auditSink` |
| Memory | Instructions, curated core, episodic, prospective, review tiers | Notes, dream pass, private flag |
| Devices | Android node pairs to a Gateway and exposes an approved command surface | Phone is the host; no node role |

Sources: [Gateway architecture](https://docs.openclaw.ai/concepts/architecture),
[agent loop](https://docs.openclaw.ai/concepts/agent-loop),
[memory architecture](https://docs.openclaw.ai/concepts/memory-architecture),
[node command policy](https://docs.openclaw.ai/nodes/command-policy).

The useful lesson is not "add a WebSocket gateway to a phone". It is that OpenClaw makes the limits
explicit: who may call a tool, how many times, with which identity, under which deadline, and what
receipt remains. lattice-edge already does the first and last of those well. It did not bound the
loop or check the arguments.

## 4. Android peers

- **OpenClaw Android** is a companion node, not an on-device model host. It pairs with a Gateway and
  exposes commands such as `camera.list`, `location.get`, `notifications.list`, `device.status` and
  `mobile.ui.observe` / `mobile.ui.act`. A command must be declared, approved on the pairing record,
  and allowed by the Gateway before it can run
  ([command policy](https://docs.openclaw.ai/nodes/command-policy),
  [Android app](https://docs.openclaw.ai/platforms/android)).
- **Google AI Edge Gallery** ships Mobile Actions, a demo where FunctionGemma (270M parameters) turns
  natural language into on-device function calls. It shows that a small model can drive a narrow tool
  set without a cloud round trip
  ([Google Developers Blog](https://developers.googleblog.com/on-device-function-calling-in-google-ai-edge-gallery/)).
- **ClawMobile** pairs an Android companion with an OpenClaw runtime in Termux and promotes recorded
  workflows into reusable skills ([clawmobile.ae](https://clawmobile.ae/)). It keeps the agent runtime
  off the app process.
- **AutoDroid Studio 1.2.0**, from the earlier note in this repository, serves LiteRT-LM over HTTP
  with 231 endpoints, but the static review found no on-phone tool loop
  (`docs/research/autodroid-1.2.0-2026-12-13.md`).

lattice-edge sits between these: it runs the model and the tools on the phone, with a stricter
approval model than the peers, but without their run, retry and audit machinery.

## 5. Gaps

### Fixed in this change

**G1. The tool loop had no budget.** `ToolDispatch` would run every call the model made until the
engine stopped. A small model that repeats a call, or corrects a bad call forever, could spend the
whole turn on tools. OpenClaw bounds retries and runs; this path did not.

**G2. Arguments were not checked against the tool schema.** `recall` with `{}` reached the runner
with an empty query; `{"query":3}` was flattened to the string `"3"`. Some tools validate their own
fields (`seconds`, URL scheme), but the shared path did not. The check now lives in
`AndroidToolRunner.runWithContext`, before JSON flattening and before any side effect, so the
on-device and Open WebUI paths get the same sentence the model can correct.

### Open, in priority order

**P1. No per-tool deadline.** The Router bounds the wait for an engine's first token, and the broker
bounds an approval wait. A tool body itself (for example `decide`, or a slow `remember` write) has no
deadline. A timeout must not cancel a queued approval; it should start after approval, and its result
must say that the outcome is unknown so the model does not repeat a side effect blindly.

**P1. No idempotency for side effects.** `ToolExecutionContext.idempotencyKey` is carried from Open
WebUI, but the code deliberately does not let it decide approval. That is correct. It is also unused
for replay. A client retry can set two timers or save a note twice. OpenClaw requires an idempotency
key for side-effecting methods and keeps a short dedupe cache.

**P1. The audit log is memory-only.** Receipts are capped at 200 and lost on process death. The
`auditSink` hook exists, so persistence is a wiring job, not a redesign. A receipt should survive a
restart and rotate on a size limit.

**P1. Every enabled tool is offered on every tool turn.** The model sees all seven tools. OpenClaw
resolves a tool surface from agent, channel and policy. A small intent map (`get_time` for "what
time", `remember` for "remember", actions for "set/open") would cut schema tokens and wrong picks.
The existing binding and refusal path already enforce a subset; only the selector is missing.

**P2. Skills are stored but never run.** `SkillStore` verifies and installs bundles; nothing exposes
them to the model. This needs a design first: a `skill` tool with a manifest allowlist, or skill
instructions loaded into the prompt. Do not unpack arbitrary bundles into the agent path without a
review of the execution surface.

**P2. Memory has notes and a dream pass, but no tier contract.** OpenClaw separates always-on
instructions, curated core, episodic notes, standing intents and review reports. lattice-edge has
the raw pieces (AGENTS.md, notes, dream) but no rule for what is always injected and what is recalled.

**P2. No node or gateway role.** The phone hosts the agent. Adding a remote node surface would need
device pairing, a command allowlist and a transport review. That is a product decision, not a quick
patch. At the time of this review, the Open WebUI client path was the remote surface; it has since been removed.

## 6. What this change adds

`ToolDispatch` now:

- counts offered-tool attempts per turn and stops after `DEFAULT_MAX_CALLS` (12);
- returns a model-readable refusal after the budget, without running the tool.

`AndroidToolRunner.runWithContext` now:

- validates arguments against the tool's `ToolSpec` before it flattens the JSON or asks for
  confirmation;
- covers both callers: `run` / `runWithContext` from Open WebUI, and `runOnDevice` from the engines.

`ToolArgs.validate` accepts a JSON object, requires every required parameter, and checks JSON
primitive types. It accepts a numeric string for INTEGER and NUMBER because both engines and Open
WebUI commonly send numbers as text, and the runner reads arguments as text. Extra arguments are
allowed. Every failure is a returned string, not an exception, so the model can correct itself.

Tests: `./gradlew :core:test` passes on Java 21. It includes the budget test, the direct validator
tests in `ToolArgsTest`, and the existing tool tests. The app test `AndroidToolRunnerContractTest`
covers the Open WebUI path and runs in CI.

Limits of the change:

- The budget is per `ToolDispatch`, so it is per engine stream. A fallback engine starts a new
  budget. That is acceptable for a first guard; a turn-wide budget belongs in the Router.
- The public `execute(name, args: Map)` overload is not checked. The two `ToolRunner` entry points
  are, and production callers use them.
- The cap and validator are unit-tested, not run on a phone.

## 7. Next steps, with acceptance tests

1. **Tool deadline.** Run the tool body under a deadline after approval. Acceptance: a fake runner
   that never returns yields a timeout `ToolResult`; a queued approval is not cancelled.
2. **Idempotent side effects.** Cache the result for (session, idempotency key, tool, arguments hash)
   for a short window. Acceptance: the same key and arguments run once and return the first result;
   different arguments run twice.
3. **Persistent audit.** Write every `AuditReceipt` through `auditSink` to Room with rotation.
   Acceptance: a receipt survives a process restart and the oldest rows rotate at the cap.
4. **Intent-based tool subset.** Map the last user turn to a small candidate set before binding.
   Acceptance: "what time is it" offers only `get_time`; "remember this" offers only `remember`; an
   unoffered call is refused as it is today.
5. **Skills, after a design review.** Decide between a manifest-gated `skill` tool and prompt
   injection. Acceptance: an unapproved bundle cannot run; an approved bundle's declared entry point
   runs with the same confirmation rules as a side-effect tool.
