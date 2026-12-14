# Reverse red team engineering

## What it is

A red team attacks the app and reports a weakness. Reverse red team engineering does one more
step. For each weakness it ships a control and a function that stops the attacker, then proves
both with a test written from the attacker's side.

An attack is not closed when it is explained. It is closed when a test shows the attack fails
and the app answers it.

## The loop

1. Name one asset: a field, a secret, a stored bundle, a run.
2. Write the attack as a test. Run it. It must pass before the control exists.
3. Add or confirm the control. The attack test must now fail.
4. Add the strike-back: the local denial the app applies after the attack is seen.
5. Prove it. The test shows the control refuses and the strike runs.
6. Add the row to the table below.

No step sends a message, blocks a network address or touches the attacker's device. A strike
back is a local denial. It changes only what this app will do next.

## Current table

| Threat | Attack | Control | Strike back |
| --- | --- | --- | --- |
| `SENSITIVE_FIELD_READ` | A host app asks for text from a password, OTP or never-AI field. | Gate 0 (`SensitivityGate`) refuses before any read. | Stop the run. Drop the last run so Cycle cannot retry. |
| `CLOUD_LEAK` | A run tries to reach the cloud while Private mode or a cloud rule forbids it. | `ImeRouterPolicy` denies by default. | Stop the run. Close the cloud. Block the host. Drop the last run. |
| `TOOL_ABUSE` | A model or a document tries to run a side-effect tool without a user Allow. | `ConfirmationBroker`: no screen, no Allow, 60 s timeout. | Stop the run. Block the host. Drop the last run. |
| `SECRET_EXFIL` | A run tries to send a stored secret to a network address. | Private mode, Cloudflare Access, redacted config, no secret logs. | Stop the run. Close the cloud. Block the host. Drop the last run. |
| `MACRO_TAMPER` | A macro bundle arrives changed, unsigned, or signed by an unknown key. | `MacroBundleValidator` with pinned Ed25519 keys. | Quarantine the bundle id. |
| `MEMORY_POISON` | A memory bundle carries a record edited after it was verified. | State hash, G1 and G2 checks, `VERIFIED` status only. | Quarantine the record id. |
| `POLICY_TAMPER` | An import tries to carry cloud rules, the never-AI list or the allow-everywhere flag. | `ImportValidator` rejects the whole file. | Quarantine the file hash. |

## The code

- `core/src/main/kotlin/dev/lattice/edge/defense/Threat.kt` — the attack list.
- `core/src/main/kotlin/dev/lattice/edge/defense/Strike.kt` — the denials.
- `core/src/main/kotlin/dev/lattice/edge/defense/StrikeBack.kt` — the answer table.
- `core/src/main/kotlin/dev/lattice/edge/defense/DefenseCenter.kt` — the app functions that apply a plan.
- `app/src/main/kotlin/dev/lattice/edge/defense/DefenseAppFunctions.kt` — the Android AppFunctions surface for system agents.
- `app/src/main/kotlin/dev/lattice/edge/defense/DefenseBridge.kt` — lets that surface reach the live keyboard run.
- `core/src/main/kotlin/dev/lattice/edge/defense/AgentRequest.kt` — the package check.
- `core/src/main/kotlin/dev/lattice/edge/defense/StrikeLog.kt` — the only shape a Status strike row may read: a threat word.
- `app/src/main/kotlin/dev/lattice/edge/ui/SettingsScreen.kt` — the blocked-app list and its Remove button.
- `app/src/main/kotlin/dev/lattice/edge/ui/StatusScreen.kt` — the last-strike row (label and time only).
- `app/src/main/kotlin/dev/lattice/edge/ime/ImeController.kt` — `stopRunByDefense()`.
- `core/src/test/kotlin/dev/lattice/edge/defense/ReverseRedTeamTest.kt` — the attacks, executable.
- `scripts/appfunctions-check.sh` and [APPFUNCTIONS_CHECKLIST.md](APPFUNCTIONS_CHECKLIST.md) — the device check for the three agent calls and the Disabled error.

Why the agent surface is shaped this way: [GOOGLE_DESIGN_ANALYSIS.md](GOOGLE_DESIGN_ANALYSIS.md).

## System agents (AppFunctions)

A system agent on Android 16 or later can call three strike-back functions:

| Call | Answer | Plan |
| --- | --- | --- |
| `blockAppFromAi(hostPackage)` | Adds the app to the never-AI list. | `BlockHost` |
| `closeCloudAccess()` | Turns off "Allow cloud everywhere" and stops an open cloud run. | `CloseCloud` |
| `stopCurrentRun()` | Stops the run the keyboard shows now. | `StopRun` |

Every call goes through `DefenseCenter`, so the plan and its rules are the same as everywhere
else. The service is `DefenseAppFunctions`; KSP generates `DefenseAppFunctionService` and its
XML. The manifest binds it with `android.permission.BIND_APP_FUNCTION_SERVICE`.

**Reversible.** A block is never permanent. Settings > Consent > "Apps blocked from AI" lists
every blocked package and removes one at any time. The keyboard watches the same table, so an
unblock applies to the next field without a restart.

**Opt-in.** All three calls are off by default. The user turns them on in Settings > Consent >
"Strike-back functions for system agents". Until then every call throws `AppFunctionDisabledException`
and changes nothing. The opt-in is a normal setting, so turning it off takes effect on the next call.

## Rules for a new strike

- Fixed answer. The same threat gives the same plan.
- Fail closed. A missing host or artifact drops only the strike that needs it.
- Local only. Never contact the attacker, never send a report.
- Words only in the log. The threat word, never payload text or an app name.

## First strike: websites and apps

A first strike is the denial the app makes before the model reads anything. Keep it local and fast.

| Surface | First strike |
| --- | --- |
| Website | Refuse a page that asks for a password, a payment or a one-time code. Show the origin. |
| Website | Do not follow a redirect to a login page. |
| Website | Treat page text as data. Drop lines that address the agent. |
| Website | Allowlist navigation. Block downloads, uploads and new tabs. |
| App | Refuse a field marked password, OTP or never-AI. |
| App | One tool call, one Allow. No Allow, no action. |
| Agent | A call needs a capability, not just a prompt. |
| Run | Stop on the first sign. Keep the word for the log. Never send a reply. |

## Hard to reverse: the capability token

The strongest first strike is a token the client cannot make. Mint it on the server. Bind it to a
device key in the StrongBox. Give it one use and a short life. Check it on every call. Put the
policy on the server too.

Then the phone holds no secret worth extracting. A copied APK, a rooted phone or a patched client
still cannot mint a token, and a client that lies gets nothing. That is the part that is hard to
reverse engineer: not the code, but the missing ability to make a valid call.

## Next steps

1. Wire `POLICY_TAMPER` into the Library import screen (quarantine the file hash).
2. Wire `MACRO_TAMPER` into the macro gate (quarantine the bundle id).
3. Add a detector for a cloud rule that is turned off while a cloud run is open.
4. Run [APPFUNCTIONS_CHECKLIST.md](APPFUNCTIONS_CHECKLIST.md) on a Pixel after any AppFunction change.
