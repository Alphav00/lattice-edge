# Google's design, read from the outside

This is a reverse engineering analysis of the Android AppFunctions design. "Reverse engineering"
here means reading the public contract, the bytecode and the generated output, then asking why the
pieces are shaped that way. No Google source was read.

## What I inspected

- `androidx.appfunctions:appfunctions:1.0.0` AAR: manifest, classes, public annotations.
- `javap` output for `AppFunctionService`, `AppFunctionServiceEntryPoint`,
  `AppFunctionDeclaration`, `AppFunctionException` and `AppFunctionManager`.
- The KSP output this app generates: `DefenseAppFunctionService.kt`,
  `defense_app_function_service.xml` and the inventory class.
- Google's own AppFunctions skill suite in `.claude/skills/appfunctions`.

## Seven design moves

| Move | What Google did | Why it works |
| --- | --- | --- |
| Metadata is the API | KDoc on the function becomes the schema an agent reads. | The description and the code cannot drift, because one source makes both. |
| One door | One entry point class; KSP generates the concrete service. | One dispatch point to guard, one place to change. |
| The caller is untrusted | The platform binds with `BIND_APP_FUNCTION_SERVICE`; the app still checks its own state. | Authority stays with the app, not with the agent. |
| State is data | Enabled or disabled is a per-function state, separate from the code. | The same build can be off, then on, without a release. |
| Refusal is a product surface | Fourteen typed error codes, with plain messages. | The agent can stop or retry. Silence cannot be understood. |
| Wrap the platform | The AndroidX service extends the platform service and bundles a `required=false` extensions library. | One API works on old and new Android. |
| Small surface | The docs ask for a few safe tasks, not a remote admin API. | Every function is a permission decision. |

The deepest move is the fourth and fifth together: **the app is the authority, and every refusal
has a name.** Google does not trust the model to behave. It trusts the boundary and the state.

## What Lattice Edge copies

- The app checks its own opt-in before every call. The platform permission is not the only gate.
- Each function maps to one fixed plan in `StrikeBack`. The same threat always gives the same answer.
- A refusal is a typed `AppFunctionDisabledException` with a sentence the agent can report.
- The metadata says what the function does, not how the agent should behave.
- The surface stays small: block a host, close the cloud, stop the run.

## What Lattice Edge rejects

- Letting an agent enable its own powers. The user's toggle is the only switch.
- Broad functions such as "run any action" or "read any state".
- Returning text, a message or a host list to the agent when a single word is enough.
- Trusting the model to follow a prompt. The prompt is not a control.

## The hex boundary

Hexagonal architecture means the policy sits in the center and each outside surface is an adapter.

**Ports (in `core`, no Android imports):**

- `Threat`, `Strike`, `StrikeBack`: the policy and the fixed answer table.
- `DefenseCenter`: the use case. Its callbacks are the ports.
- `AgentRequest`: the input rule for an agent call.
- `StrikeLog`: the one allowed shape of a status line.

**Adapters (in `app`):**

- `ImeDatabase` (Room) stores the never-AI list.
- `SettingsScreen` shows the list and removes a block.
- `DefenseAppFunctions` is the system-agent adapter.
- `DefenseBridge` reaches the live keyboard in the same process.
- `DebugLog` is the audit trail the Status row reads.

**Why this fits the need:** the policy can change without touching Android, and each surface owns
one job. The boundary is not only tidy; it is the place where the gate lives.

**Gaps this change closed:**

1. The keyboard read the never-AI list once. A block or unblock from Settings or an agent did not
   reach an open keyboard. It now watches the table, so the next field sees the change.
2. A block had no way back. Settings now lists blocked apps and removes one.
3. A strike had no visible record outside the Debug tab. Status now shows the latest strike word
   and time, never text and never an app name.

## The strategic lesson

Google's design says: do not make the model trustworthy. Make the boundary trustworthy. A prompt is
not a control; a state machine and a signed caller are. For a defense that is hard to reverse, put
the authority where the client cannot reach it: a pass minted on the server, bound to the phone's
secure chip, one use, checked on every call. Then the client only holds a request. There is nothing
in the APK to copy and nothing in the prompt to talk around.
