# Lattice Edge project board

Generated from `docs/ontology/board.json` by `scripts/build_ontology.py`. Edit the JSON, not this file.

Source: `origin/main @ f382d66`. Every card below is a real, triaged work item, not an idea.

## Columns

| Column | Cards | Meaning |
| :--- | ---: | :--- |
| Backlog | 29 | Triaged and real, not started. |
| Ready | 0 | Scoped, with its acceptance written, and ready to pick up. |
| Building | 1 | In progress. |
| In review | 2 | Built, waiting on an independent auditor. |
| Device verify | 2 | Built and checked locally, waiting on a Pixel 10 run. |
| Done | 4 | Landed and closed. |

## Count reconciliation

The card totals come from `board.json`. The issue totals come from the triage table in `docs/IMPLEMENTATION_PLAN.md`. They measure different units, so both are shown.

| Measure | Value | Detail |
| :--- | ---: | :--- |
| Cards | 38 | 29 Backlog, 1 Building, 2 In review, 2 Device verify, 4 Done |
| Issue references on cards | 40 | includes the shipped issues on K32 |
| Unique issues on cards | 36 | board-only issues: none |
| Plan triage issues | 37 | issue rows in the plan, not cards |
| Plan verdicts | 9 / 6 / 22 / 0 | shipped / partial / open / stale |
| Open issues (partial + open) | 28 | the plan's open total |
| Plan-only issues | 1 | #16 |
| Cards with no issue | 6 | K1, K2, K3, K36, K37, K38 |
| Issues with two cards | 4 | #123, #135, #152, #262 |

The cards cover 36 of 37 plan issues. Plan-only: #16. Cards without an issue: K1, K2, K3, K36, K37, K38. Issues with two cards: #123, #135, #152, #262.

## The rules every card obeys

- One card, one builder, one independent auditor. The auditor is not the builder.
- No card lands without the invariants in docs/IMPLEMENTATION_PLAN.md holding.
- A card that needs the phone waits in Device verify, never in Done.

## Backlog

### K4 Apply works right after the keyboard opens

- **Workstream:** W2  **Size:** M  **Area:** app
- **Issues:** #262
- **Depends on:** none
- **Ontology nodes:** pkg:app:ime, gate:apply_guard
- **Touches:** app/.../ime/ImeController.kt

Apply works on a fresh show when the app's reported start selection can be confirmed, and still refuses when it cannot.

### K5 A test that fails if the reported-selection gate is undone

- **Workstream:** W2  **Size:** S  **Area:** app
- **Issues:** #262
- **Depends on:** none
- **Ontology nodes:** pkg:app:ime, gate:apply_guard
- **Touches:** app/src/test/.../ime

A JVM test fails if the keyboard ever reports a selection that the app never reported. The rule lives in the app module, so CI is the only guard.

### K6 A voice or decision bundle can never become the chat model

- **Workstream:** W3  **Size:** L  **Area:** app
- **Issues:** #263
- **Depends on:** none
- **Ontology nodes:** pkg:app:engine, pkg:app:download
- **Touches:** app/.../engine/EngineCoordinator.kt

The chat model list leaves out the known bundles, a saved path pointing at one is refused, and the new file loads before the old one is released.

### K7 The decision bundle check gets a real signature

- **Workstream:** W3  **Size:** M  **Area:** core
- **Issues:** #266
- **Depends on:** none
- **Ontology nodes:** pkg:core:download, pkg:core:decision
- **Touches:** core/.../decision/DecisionModels.kt, app/.../download/ModelImporter.kt

The check reads the LiteRT-LM magic and the pinned size, and the import renames the new file before the working model is deleted.

### K8 Debug-only adb import

- **Workstream:** W3  **Size:** S  **Area:** app
- **Issues:** #267
- **Depends on:** none
- **Ontology nodes:** pkg:app:download
- **Touches:** app/src/debug, app/.../download/ModelImporter.kt

A debug build imports a named file from the Download folder through the same code path as the picker, so a phone run needs no taps.

### K9 R8, ProGuard rules and a signed release smoke test

- **Workstream:** W4  **Size:** L  **Area:** app
- **Issues:** #136
- **Depends on:** none
- **Ontology nodes:** pkg:app:root
- **Touches:** app/build.gradle.kts

The release build is minified, the rules keep the Room entities, the serializers, the native engine and the service components, and a signed release APK is installed and smoke-tested.

### K10 Encrypt the chat database at rest

- **Workstream:** W5  **Size:** L  **Area:** app
- **Issues:** #150
- **Depends on:** none
- **Ontology nodes:** pkg:app:data, gate:secret_store
- **Touches:** app/.../data/AppDatabase.kt

The database is SQLCipher-encrypted with the key in the Android Keystore, the migration exports, verifies the row count and swaps atomically, and the file header is unreadable without the key.

### K11 A faster GGUF on CPU

- **Workstream:** W6  **Size:** L  **Area:** app
- **Issues:** #147
- **Depends on:** none
- **Ontology nodes:** pkg:app:engine
- **Touches:** app/src/main/cpp, app/.../engine/GgufEngine.kt

An i8mm build variant is picked at runtime, the thread count follows the big cores, and a follow-up turn reuses the prompt prefix.

### K12 Fallback waits from measured first-token times

- **Workstream:** W6  **Size:** M  **Area:** core
- **Issues:** #274
- **Depends on:** K14
- **Ontology nodes:** pkg:core:router
- **Touches:** core/.../router/FallbackWaits.kt

Medians of first-token time and load time are stored per engine and backend, the waits are derived from them, and a cold load is not counted against a warm engine.

### K13 Release on memory pressure and unload when idle

- **Workstream:** W6  **Size:** M  **Area:** app
- **Issues:** #145
- **Depends on:** none
- **Ontology nodes:** pkg:app:engine
- **Touches:** app/.../engine/EngineCoordinator.kt

A model is released when the phone runs low on memory while it is idle, and a model that is not needed stays out of memory.

### K14 Diagnose the Gemma language drift

- **Workstream:** W6  **Size:** M  **Area:** core
- **Issues:** #71
- **Depends on:** none
- **Ontology nodes:** pkg:app:engine
- **Touches:** app/.../engine/GemmaEngine.kt

The cause of English prompts answering in Portuguese or Spanish is found and fixed, or the model is marked unusable for English.

### K15 Wire the MCP portal client

- **Workstream:** W7  **Size:** L  **Area:** core
- **Issues:** #123
- **Depends on:** K16
- **Ontology nodes:** pkg:core:net, ext:mcp_portal
- **Touches:** core/.../net/McpPortalClient.kt

The end-to-end path exists with size caps, backpressure and a fail-closed fallback, and the same Cloudflare Access treatment as Open WebUI.

### K16 Bounded UI interaction with audit receipts

- **Workstream:** W7  **Size:** M  **Area:** app
- **Issues:** #123
- **Depends on:** none
- **Ontology nodes:** gate:tool_confirmation, gate:screen_cloud_rule
- **Touches:** app/.../tools/ConfirmationBroker.kt

Every side-effecting UI action waits for the user, carries a receipt, and is refused by default when no screen is visible.

### K17 A device self-check in Settings

- **Workstream:** W8  **Size:** L  **Area:** app
- **Issues:** #153
- **Depends on:** none
- **Ontology nodes:** pkg:app:ui
- **Touches:** app/.../ui/SettingsScreen.kt

One copyable report covers the engines, the NPU and the GPU, the voice, the overlay, the battery and the memory, with pass, warn and fail rows.

### K18 The Hub kit screen respects the system bars

- **Workstream:** W8  **Size:** S  **Area:** design
- **Issues:** #242
- **Depends on:** none
- **Ontology nodes:** pkg:app:ui
- **Touches:** app/.../ui/HubShowcaseScreen.kt

The title and the Close button sit below the status bar and clear of the cutout, in portrait and in landscape, and Back closes the screen.

### K19 The Hub kit screen shows what it demonstrates

- **Workstream:** W8  **Size:** S  **Area:** design
- **Issues:** #243
- **Depends on:** K18
- **Ontology nodes:** pkg:app:ui
- **Touches:** app/.../ui/components/HubUiState.kt

The accordion and the expandable open on first view, the badge reads as a count, and the copy is real.

### K20 A landscape keyboard that fits

- **Workstream:** W8  **Size:** M  **Area:** app
- **Issues:** #96
- **Depends on:** none
- **Ontology nodes:** pkg:app:ime.views
- **Touches:** app/.../ime/views/KeyboardRoot.kt

In landscape the keyboard fits the screen and the drawer handle is always reachable.

### K21 Nano: unsupported, or the check failed

- **Workstream:** W8  **Size:** S  **Area:** app
- **Issues:** #265
- **Depends on:** none
- **Ontology nodes:** pkg:app:engine
- **Touches:** app/.../engine/NanoEngine.kt

Not supported on this phone appears only when the feature itself is unavailable. A failed check shows its reason, is marked as possibly temporary, and can be retried.

### K22 Close the Pixel E2E checklist

- **Workstream:** W8  **Size:** M  **Area:** device
- **Issues:** #162
- **Depends on:** K8
- **Touches:** docs/E2E_PIXEL.md

The twenty unrun manual cases are run, the password and privacy cases first, and the results are in the issue.

### K23 Image input for on-device Gemma in Chat

- **Workstream:** W9  **Size:** L  **Area:** app
- **Issues:** #149
- **Depends on:** none
- **Ontology nodes:** pkg:core:vision, gate:image_gate
- **Touches:** app/.../ui/ChatScreen.kt

An image can be attached in Chat and goes to the local model when the file supports vision, with a clear note when it does not.

### K24 An Open WebUI fallback URL

- **Workstream:** W9  **Size:** M  **Area:** core
- **Issues:** #156
- **Depends on:** none
- **Ontology nodes:** pkg:core:engine, ext:owui
- **Touches:** core/.../engine/OwuiEngine.kt, app/.../data/SettingsRepository.kt

A connection failure retries once on a LAN or Tailscale address. A 401, a 403, an Access rejection and any 4xx never retry, and the Access token is not sent to the fallback host unless the user asks.

### K25 An inline // instruction trigger

- **Workstream:** W9  **Size:** M  **Area:** app
- **Issues:** #154
- **Depends on:** none
- **Ontology nodes:** pkg:app:ime
- **Touches:** app/.../ime/ImeController.kt

Text followed by // and an instruction runs the instruction on the text before the //, and the instruction itself never reaches the target app.

### K26 A clipboard AI chip

- **Workstream:** W9  **Size:** M  **Area:** app
- **Issues:** #155
- **Depends on:** none
- **Ontology nodes:** pkg:app:ime
- **Touches:** app/.../ime/ImeController.kt

A chip runs any refine action on the clipboard text, the clipboard is read only on a tap, and the result offers Insert and Copy.

### K27 Spoken-reply captions

- **Workstream:** W9  **Size:** M  **Area:** app
- **Issues:** #158
- **Depends on:** none
- **Ontology nodes:** pkg:app:tts
- **Touches:** app/.../tts/SpeechController.kt

A caption shows the sentence being spoken next to the bubble and disappears when the speech ends.

### K28 Neural voices as a system TTS engine

- **Workstream:** W9  **Size:** L  **Area:** app
- **Issues:** #159
- **Depends on:** none
- **Ontology nodes:** pkg:app:tts
- **Touches:** app/.../tts

Lattice Edge can register as a text-to-speech engine, off by default, and other apps can use the downloaded voices.

### K30 A LAN server for the on-device model

- **Workstream:** W9  **Size:** L  **Area:** app
- **Issues:** #160
- **Depends on:** none
- **Ontology nodes:** pkg:app:engine, gate:secret_store
- **Touches:** app/.../engine/EngineCoordinator.kt

The server is off by default, bound to the LAN only, guarded by a bearer token from the secret store, serialized through the coordinator, and never forwards to the cloud.

### K31 Quick-reply chips in keyboard chat

- **Workstream:** W9  **Size:** S  **Area:** app
- **Issues:** #269
- **Depends on:** none
- **Ontology nodes:** pkg:app:ime.views
- **Touches:** app/.../ime/views/KeyboardRoot.kt

Up to three reply chips appear above the input, a tap inserts without sending, and nothing appears when there is no suggestion.

### K33 Sweep the issue lifecycle labels

- **Workstream:** W10  **Size:** S  **Area:** docs
- **Issues:** #135
- **Depends on:** none
- **Touches:** the issue list

Every open issue carries a lifecycle label and a priority, so priority can be read off the list. Issue #135 was closed before the sweep was finished, so this card is still open.

### K34 Reconcile the documentation

- **Workstream:** W10  **Size:** M  **Area:** docs
- **Issues:** #135
- **Depends on:** none
- **Touches:** docs/HANDOVER.md, docs/C03RC_ENG_SPEC.md

The handover names the current head, and the drafted view spec says whether it is built or dropped.

## Building

### K3 Test the keyboard cloud path

- **Workstream:** W1  **Size:** M  **Area:** core
- **Issues:** none
- **Depends on:** K1, K2
- **Ontology nodes:** pkg:core:ime, pkg:app:ime
- **Touches:** core/src/test, app/src/test

Done: the policy for both fixes is covered by JVM tests in core, and the stored rule row the drawer reads is covered in the app module. Still open: a Robolectric render test for the drawer switch itself.

## In review

### K37 Hex roam memory and return to dock

- **Workstream:** W9  **Size:** M  **Area:** core
- **Issues:** none
- **Depends on:** K36
- **Ontology nodes:** flow:roam_on_screen, pkg:core:avatar, pkg:app:overlay, pkg:app:data, pkg:app:ui
- **Touches:** core/.../avatar/Roam.kt, core/.../avatar/RoamTrail.kt, app/.../overlay/AvatarOverlay.kt, app/.../data/SettingsRepository.kt, app/.../ui/StatusScreen.kt

Roam keeps at most eight targets as safe-box fractions, avoids the two newest by 96 dp, and clamps them after inset, rotation or cutout changes. The trail survives a new SettingsRepository instance, clears on Roam-off or Forget trail, and a Roam-off return reaches the saved dock edge and Y. Covered by RoamTrailTest and SettingsRepositoryTest; the Pixel 10 run is still open.

### K38 An offline SLM behaviour harness and a turn-wide tool budget

- **Workstream:** W10  **Size:** M  **Area:** core
- **Issues:** none
- **Depends on:** none
- **Ontology nodes:** pkg:core:engine, pkg:core:memory, pkg:core:router, pkg:core:tools
- **Touches:** core/.../router/Router.kt, core/.../tools/ToolBinding.kt, core/.../engine/ChatEngine.kt, core/src/test/.../harness

A deterministic JVM harness of 36 named scenarios drives Router with fake engines and scripted tools: routing, memory injection, refusal and recovery, and the SLM limits. The 12-call tool budget is one object per turn, shared by every fallback stream; the fallback scenario fails on the old per-stream budget with 13 calls and passes after the fix. Run ./gradlew :core:test --tests '*SlmBehaviourHarnessTest*'.

## Device verify

### K29 Assistant role: activity entry

- **Workstream:** W9  **Size:** M  **Area:** app
- **Issues:** #152
- **Depends on:** none
- **Ontology nodes:** pkg:app:ui, flow:assist_invocation
- **Touches:** app/src/main/AndroidManifest.xml, app/.../ui/MainActivity.kt

ACTION_ASSIST opens MainActivity; AppRoot renders the default Hub; Chat is one tap away. The API 34 AVD check passed for the role and focus. The Pixel 10 install, picker, physical gesture and focus check are still pending.

### K35 Voice assistant route (VoiceInteractionService)

- **Workstream:** W9  **Size:** L  **Area:** app
- **Issues:** #152
- **Depends on:** none
- **Ontology nodes:** pkg:app:assist, pkg:app:overlay, flow:assist_invocation
- **Touches:** app/src/main/AndroidManifest.xml, app/src/main/res/xml/hexcore_voice_interaction.xml, app/src/main/kotlin/dev/lattice/edge/assist

A VoiceInteractionService and a VoiceInteractionSession read the focused screen once under the screen rules and open HexCoreAssistActivity for a text answer, read aloud when "Read replies aloud" is on. MainActivity stays the fallback. Not device-verified.

## Done

### K1 The per-app cloud switch shows the real permission

- **Workstream:** W1  **Size:** M  **Area:** core
- **Issues:** none
- **Depends on:** none
- **Ontology nodes:** pkg:core:ime, pkg:app:ime.views, gate:cloud_default_deny
- **Touches:** core/.../ime/ImeRouterPolicy.kt, app/.../ime/views/Drawer.kt

An explicit rule for this package and action decides on its own. On opens the cloud; off shuts it against the allow-everywhere flag and against a wildcard rule. The switch reads the same function the policy uses, so the display and the behaviour cannot drift. Shipped in #280.

### K2 Open WebUI with no model refuses instead of answering from the phone

- **Workstream:** W1  **Size:** M  **Area:** core
- **Issues:** none
- **Depends on:** none
- **Ontology nodes:** pkg:core:ime, pkg:app:ime, gate:cloud_default_deny
- **Touches:** core/.../ime/RefineSession.kt, core/.../ime/ImeRouterPolicy.kt, app/.../ime/ImeController.kt

The refine session refuses with a message that names the cause and points at the model picker. No run reaches the router as a silent on-device turn. Shipped in #280.

### K32 Close the shipped issues with their evidence

- **Workstream:** W10  **Size:** S  **Area:** docs
- **Issues:** #72, #73, #86, #124, #128, #130, #144, #146, #157
- **Depends on:** none
- **Touches:** the issue list

Closes the shipped issues with a file:line comment each.

### K36 Hex roams the screen on its own

- **Workstream:** W9  **Size:** M  **Area:** core
- **Issues:** none
- **Depends on:** none
- **Ontology nodes:** flow:roam_on_screen, pkg:core:avatar, pkg:app:overlay, pkg:app:data, pkg:app:ui
- **Touches:** core/.../avatar/Roam.kt, app/.../overlay/AvatarOverlay.kt, app/.../data/SettingsRepository.kt, app/.../ui/StatusScreen.kt

The Status Companion switch Roam on screen is off by default. When it is on, AvatarOverlay moves the shown bubble to a point inside WindowInsets.systemBars() and displayCutout(), at least 25% of the safe width and 96 dp away. The move eases at 40-80 dp/s and lasts 0.9-6 s; then it rests 2-6 s and repeats. A touch cancels and holds it for 30 s. An open panel, a hidden bubble, screen off, Battery Saver, or Remove animations stops it. No new permission and no saved resting spot. Shipped in #333.

## Dependencies

```mermaid
flowchart LR
  K1 --> K3
  K2 --> K3
  K14 --> K12
  K16 --> K15
  K18 --> K19
  K8 --> K22
  K36 --> K37
```
