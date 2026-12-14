# SLM behaviour harness

A deterministic JVM harness for the Hex turn path. It drives the real `Router` with fake engine
streams and scripted tools, and the real `OwuiEngine` tool loop against a loopback server. There is
no external network, no model file, no Android runtime and no on-device fine-tuning.

- **Test:** `core/src/test/kotlin/dev/lattice/edge/harness/SlmBehaviourHarnessTest.kt`
- **Fallback reproducer:** `core/src/test/kotlin/dev/lattice/edge/harness/FallbackBudgetReproTest.kt`
- **Scenarios:** 36, each with a name, a stated rule, and a failure message containing both.

## Run it

```sh
./gradlew :core:test --tests '*SlmBehaviourHarnessTest*'
```

The normal repo check also runs it:

```sh
./gradlew :core:test :app:testDebugUnitTest
```

Every scenario runs inside one JUnit test. The test collects failures, so one broken expectation
reports every failed scenario and its violated rule, not just the first one.

## Scenarios

### Routing: should-call and should-not-call

| Scenario | Rule |
| :--- | :--- |
| `routing.tool_timer` | A timer request asks for a tool and prefers Gemma. |
| `routing.tool_time` | A clock question asks for a tool. |
| `routing.no_tool_poem` | Plain writing does not ask for a tool and prefers Nano. |
| `routing.tools_disabled` | `toolsEnabled = false` beats the keyword check. |
| `routing.tool_remember` | A remember request asks for a tool. |
| `routing.private_local` | Private mode keeps Open WebUI out of the order. |
| `routing.offline_local` | Offline mode keeps Open WebUI out of the order. |
| `routing.owui_unhealthy_local` | A failed Open WebUI health check keeps it out of the order. |

### Tool binding and the per-turn budget

| Scenario | Rule |
| :--- | :--- |
| `tool.binding_nano` | Nano is offered zero tools. |
| `tool.binding_filters` | Only requested bindable tools are offered; unknown tools are reported unbound. |
| `tool.budget_single_stream` | One stream stops after its own budget and explains the limit. |
| `tool.budget_shared_across_fallback` | A fallback stream shares the turn budget; the whole turn stops at 12 calls. |
| `tool.budget_minimum` | A non-positive budget is rejected. |
| `tool.unoffered_refused` | A call outside the binding never reaches the runner. |
| `tool.budget_bad_args_counted` | A refused bad-argument attempt still counts toward the budget. |

### Memory injection

| Scenario | Rule |
| :--- | :--- |
| `memory.local_only_scope` | A local-only value is in the local block and never in the cloud block. |
| `memory.pinned_first` | Pinned facts sort before newer facts. |
| `memory.char_cap` | The block stays inside its character cap and reports omitted records. |
| `memory.router_injects` | The Router attaches the memory block after the leading system text. |
| `memory.router_redacts` | A local-only value quoted in history is masked for Open WebUI. |
| `memory.empty` | No records produce no block. |

### Refusal and recovery

| Scenario | Rule |
| :--- | :--- |
| `recovery.invalid_args` | Bad tool arguments return a correction that names the bad field. |
| `recovery.fallback_answer` | An engine error hands over to the next engine and its answer is emitted. |
| `recovery.no_engine` | No available engine produces a visible error. |
| `recovery.tool_limit_text` | A refused tool call explains the limit. |
| `recovery.inactive_stream` | A call after the stream stops is cancelled and runs nothing. |

### SLM limits

| Scenario | Rule |
| :--- | :--- |
| `slm.tool_set_bound` | The engine receives only the requested bindable tools. |
| `slm.prompt_trimmed` | A long prompt fits the engine window and reports `ContextTrimmed`. |
| `slm.plan_bounded` | A plan stops at `OwuiEngine.MAX_TOOL_ROUNDS` and reports the production error. |
| `slm.plan_preserved` | A plan inside the limit runs its steps and finishes with the answer. |
| `slm.default_budget` | The default budget is 12 calls. |
| `slm.budget_used` | The budget counts attempted calls, including refusals. |
| `slm.turn_budget_independent` | Two turns do not share a budget object. |
| `slm.nano_no_tools` | Nano is offered zero tools through the Router. |
| `slm.memory_cap` | A memory block respects its policy cap. |
| `slm.budget_fallback_shared` | A fallback turn never exceeds the default budget. |

The plan bound is production code, not a harness constant. `OwuiEngine.MAX_TOOL_ROUNDS = 4` limits
how many tool rounds one Open WebUI turn can run. The loop sends at most `MAX_TOOL_ROUNDS + 1` chat
requests, runs no round whose result has no request left to carry it, and ends a longer plan with
`Stopped after 4 tool rounds`. The scenarios run the real engine against a loopback `MockWebServer`,
so a change to the limit or to the loop shows up in the harness.

## The defect: a 12-call ceiling per stream, not per turn

`ToolDispatch` used to create a fresh `maxCalls = 12` window for each engine stream. When Gemma used
its 12 calls and failed, the fallback engine started again at zero and could run a 13th call in the
same turn.

The fix creates one `ToolCallBudget` in `Router.run`, puts it in `TurnContext.toolBudget`, and passes
the same object to every engine stream. `ToolDispatch` accepts an optional `turnBudget` (direct
callers still get a private one). A reused conversation calls `useBudget(turn.toolBudget)` so its
dispatch follows the current turn rather than the budget from the turn that created it.

Proof sequence used for this change:

1. On the old code, `tool.budget_shared_across_fallback` failed with
   `tool calls across the whole turn expected=12 actual=13`.
2. With one turn budget, the same scenario passes.
3. Changing `slm.default_budget` to expect 13 made the harness red with
   `default max calls expected=13 actual=12`; restoring 12 made it green.

## What it does not prove

The harness runs scripted engines, not Gemma, Nano or a downloaded GGUF file. It checks routing,
budget, memory and recovery contracts at the Kotlin boundaries. Model quality, device latency and
real native tool-call parsing still need the Pixel 10 checks in `docs/E2E_PIXEL.md`.
