# Lattice Edge implementation plan

Scope: `Alphav00/lattice-edge` at `origin/main` = `f382d66`. Both Gradle modules, production sources, plus the open GitHub backlog.

- **Ontology:** `docs/ontology/README.md`, `docs/ontology/ontology.json`
- **Board:** `docs/PROJECT_BOARD.md`, `docs/ontology/board.json`

## What this plan is

The triage table below records which issues were already built, which were half built, and which are open. This plan starts from the code, triages every open issue against it, and schedules only what is genuinely missing.

The triage is not a formality. Issue #135 itself reported that 9 of the 21 then-open issues already had merged implementation PRs, and the code has moved on since. Scheduling #72 or #86 again would send engineers to rebuild working code.

## Method

Each issue was broken into its checkable claims, and each claim was looked for in the sources. A verdict rests on a `file:line`, never on the issue body asserting something is missing.

| Verdict | Meaning | Action |
| :--- | :--- | :--- |
| `SHIPPED` | Implemented and reachable in the current code | Close the issue with the evidence |
| `PARTIAL` | The substance is there, a named part is not | Schedule the missing part only |
| `OPEN` | Genuinely not implemented | Schedule in full |
| `STALE` | The premise no longer holds | Close or rewrite |

Verdicts carry their evidence in the board, so nothing here has to be taken on trust.

## Part 1: the triage

The triage table is the `72f28067` snapshot; the verdicts and counts below are that snapshot, not a live count of the backlog. It was re-checked against the merged source in the scope line above. The three main commits (#324, #325, #326) change no verdict or count.

**The shipped issues are already built and are now closed**, each with the `file:line` that proves it. The partial issues were half built and now carry a comment that names exactly what is left.

| Issue | Verdict | Evidence |
| --- | :--- | :--- |
| #16 Prompt Library CRUD and pinning | `PARTIAL` | DAO CRUD, pinning and slot routing exist in `ime/data/ImeDatabase.kt` (`ImeDao`); the drawer controls the issue asks for are not all there |
| #71 Gemma drifts into Portuguese or Spanish | `OPEN` | No language handling in `engine/GemmaEngine.kt` |
| #72 Apply fails when extracted text is null (P0) | `SHIPPED` | `ime/FieldPortImpl.kt:22` falls back to surrounding text; `:36-43` is the fallback |
| #73 Interactive macro button components | `SHIPPED` | `ime/views/MacroButton.kt:63` press state, `:87-90` semantics, `:121-137` composition badge |
| #86 Fallback hand-over waits for the slow engine | `SHIPPED` | `core/.../router/Router.kt:363-372` runs the stream outside `coroutineScope` |
| #96 Keyboard taller than the screen in landscape | `OPEN` | No landscape layout in `ime/views/KeyboardRoot.kt` |
| #123 Screen context and bounded UI interaction | `PARTIAL` | Capture, redaction and the broker exist (`overlay/ScreenGuard.kt:37`, `core/.../screen/ScreenRedactor.kt:30`, `app/.../tools/ConfirmationBroker.kt:70`); the MCP transport is never wired |
| #124 Persistent Memory Store | `SHIPPED` | Staging, audit log and bundles at `app/.../data/memory/MemoryDatabaseEntities.kt:48-106`, gate at `core/.../memory/MemoryValidationGate.kt:15` |
| #128 Verify downloads against pinned SHA-256 | `SHIPPED` | `app/.../download/ModelDownloadWorker.kt:113-128`, `ModelImporter.kt:68-77` |
| #130 Avatar frame density and tweening | `SHIPPED` | `core/.../avatar/AvatarPose.kt`, atlas v2 schema with `durationsMs`, `easing`, `substeps` |
| #135 Backlog triage and doc reconciliation | `PARTIAL` | README lists the subsystems at `README.md:5-15`; no stale patch left in `docs/`; labels still need a sweep. The issue was closed before the sweep was done |
| #136 Release build hardening | `OPEN` | `app/build.gradle.kts:106` still `isMinifyEnabled = false`, no rules file |
| #144 On-device engine stats and benchmark | `SHIPPED` | `app/.../engine/EngineBenchmarker.kt`, `core/.../engine/TurnStats.kt`, `app/.../ui/HubTelemetry.kt:91` |
| #145 Free-memory check before loading a model | `PARTIAL` | `app/.../AppGraph.kt:169` checks free memory; release on pressure exists; idle unload is not there |
| #146 NPU hardening | `SHIPPED` | No custom sampler on NPU at `app/.../engine/GemmaEngine.kt:569`; a lasting failure is remembered at `:276` |
| #147 Faster GGUF on CPU | `OPEN` | No i8mm variant, threads capped at 8, no prefix reuse |
| #149 Image input for on-device Gemma in Chat | `OPEN` | `app/.../ui/ChatScreen.kt` has no image attach |
| #150 Encrypt the chat database | `OPEN` | No `sqlcipher` anywhere in the repo |
| #152 Val as the default digital assistant | `PARTIAL` | `HexCoreVoiceService`, `HexCoreAssistSession` and `HexCoreAssistActivity` are in `app/.../assist`; `MainActivity` keeps the activity fallback. The Pixel 10 picker, gesture and spoken reply are not measured |
| #153 Device self-check in Settings | `OPEN` | Nothing assembles the rows |
| #154 Keyboard inline `//` instruction | `OPEN` | No trigger in the keyboard |
| #155 Keyboard clipboard AI chip | `OPEN` | The clipboard is only written, never read back (`ime/ImeController.kt`, `copyResult`) |
| #156 OWUI fallback URL | `OPEN` | One base URL in `data/SettingsRepository.kt` |
| #157 Configurable engine fallback chain | `SHIPPED` | `app/.../ui/SettingsScreen.kt:203-205` exposes enable, pin and wait |
| #158 Spoken-reply captions | `OPEN` | No caption surface |
| #159 Export neural voices as a system TTS engine | `OPEN` | No `TextToSpeechService` |
| #160 Opt-in LAN server | `OPEN` | No server code |
| #162 Pixel E2E follow-ups | `OPEN` | A checklist, not a code change; it gates the device-verified cards |
| #242 Hub UI kit screen under the status bar | `OPEN` | No window insets in `app/.../ui/HubShowcaseScreen.kt` |
| #243 Hub UI kit screen polish | `PARTIAL` | The badge exists at `app/.../ui/components/HubTabs.kt:53`; the open states and the copy do not |
| #262 Apply right after the keyboard opens | `OPEN` | `ime/ImeController.kt` (`selection`) trusts only a reported selection, and no test covers it |
| #263 A voice bundle unloads the chat model | `OPEN` | `app/.../engine/EngineCoordinator.kt:74` releases the other heavy engine before the new one is ready |
| #265 Nano says unsupported when the check failed | `OPEN` | `app/.../engine/NanoEngine.kt:45-49` maps every failure to `UNAVAILABLE` |
| #266 Decision import accepts a wrong file | `OPEN` | `core/.../decision/DecisionModels.kt:53-57` checks size and the first byte only |
| #267 Debug-only adb import | `OPEN` | No adb import path |
| #269 Quick-reply chips in keyboard chat | `OPEN` | No smart-reply integration |
| #274 Fallback waits from measured first-token times | `OPEN` | `core/.../router/FallbackWaits.kt:12-15` still a constant, marked "first estimate" |

Counts: 37 issue rows; 9 shipped, 6 partial, 22 open, 0 stale. These are issue rows in the triage table, not board cards. The shipped issues are closed. The partial issues stay open, except #135, which was closed before its label sweep was finished. The plan-only partial issue is #16 (Prompt Library CRUD and pinning); it has no board card. The other partial issues have cards. The open issues at the time of the triage were the partial and open rows, and every one of them is real work.

The board is card-level. Its generated reconciliation in `docs/PROJECT_BOARD.md` prints the card total, the issue total, the plan-only issue, the cards without an issue (K1, K2, K3, K36, K37), and the issues that have two cards (#123, #135, #152, #262). K32 carries the shipped issues. The generator checks the triage counts above against the table.

## Post-snapshot feature: Hex roam (PR #333)

Current `main` is `f382d66`. PR #333 adds the opt-in "Roam on screen" switch and the pure `Roam` rules. The bubble picks a target inside the system-bar and display-cutout safe box, eases to it at 40-80 dp/s for 0.9-6 s, rests 2-6 s, and repeats. A touch cancels the move and holds roaming for 30 s; an open panel, a hidden bubble, screen off, Battery Saver, or Remove animations stops it. The resting spot is not saved; a drag still sets the dock. Card K36 records it. It has no GitHub issue row, so the triage counts above do not change.

The follow-up on `feat/hex-roam-memory` adds K37. It keeps the eight newest targets as safe-box fractions in `SettingsRepository`, avoids the two newest by 96 dp, clamps after inset, rotation or cutout changes, clears on Roam-off or **Forget trail**, and returns to the saved dock when Roam turns off. K36 and K37 have no GitHub issue rows, so the triage counts above do not change.

### K37 Hex roam memory and return to dock (review)

On `feat/hex-roam-memory`, updated with `main`. `RoamTrail` holds at most eight `RoamPoint` fractions; `Roam.nextTarget` takes an avoid list; `Roam.home` derives the saved dock; `Roam.canReturn` keeps the pause guards. `SettingsRepository` stores `avatar_roam_trail` and clears it on Roam-off. The overlay saves each target, and one **Forget trail** pill clears the trail without turning Roam off. Tests cover the cap, last-two avoidance, restart persistence, inset/rotation clamping and the return target. Not merged; the Pixel 10 run is still open.

## Part 2: the workstreams

Ten workstreams. Each names the DAG nodes it touches, the gates it must not weaken, and what "done" means.

### W1 Keyboard cloud correctness

The keyboard's per-app cloud feature is built and ships upstream. Two defects were found by re-running the earlier review against the current code, and both are fixed now, in the keyboard cloud fix that shipped in #280. The other three of that review's findings were already fixed upstream.

**K1 The per-app switch did not show the real permission. Fixed, shipped.**
The switch in `app/.../ime/views/Drawer.kt` (the Buffer tab, one row per action) read only the row for this package and action, and the policy in `core/.../ime/ImeRouterPolicy.kt` (`appRuleAllowed`) also opened the cloud through the allow-everywhere flag and through a `*` rule. So the switch could read OFF while the text went to the cloud, and switching it OFF did not close anything, because a disabled row was never consulted.
*Fix, shipped in #280:* an explicit rule for this package and action decides on its own. On opens the cloud; off shuts it even against the flag and a `*` rule. The switch reads that same function, so the display and the policy cannot drift. The HUD chip and the model-list load ask the same question now, and screen text keeps a rule of its own.
*Touches:* `core/.../ime/ImeRouterPolicy.kt`, `app/.../ime/views/Drawer.kt`, `app/.../ime/ImeController.kt`.
*Gate:* `cloud_default_deny` must still deny by default.

**K2 "Open WebUI" with no model ran on-device without saying so. Fixed, shipped.**
The keyboard picks a model, or falls back to the app's default. When neither is set, `core/.../engine/OwuiEngine.kt:121` reports the engine unavailable, `core/.../router/Router.kt:216` answers `localOnly("Remote picked but OWUI health check failed")`, and the user saw a reply from the phone. They asked for the cloud.
*Fix, shipped in #280:* the refine session refuses with a message that names the cause and points at the model picker. The refusal never blames a missing model when the model list simply failed to load, and the header says when Open WebUI was chosen but the answer came from the phone.
*Touches:* `core/.../ime/RefineSession.kt`, `core/.../ime/ImeRouterPolicy.kt`, `app/.../ime/ImeController.kt`.

**K3 Test the keyboard cloud path. Half done.**
No app test runs `ImeController` or touches the `lattice_ime_cloud` preferences. The policy is tested in core; the wiring is not.
*Done so far:* a JVM test covers K1 and K2 at the policy level, and an app test covers the stored rule row the drawer reads.
*Still open:* a Robolectric render test for the drawer switch itself.

### W2 Apply correctness

**K4 Apply right after the keyboard opens.**
`ime/ImeController.kt` (`selection`) returns a selection only once `onUpdateSelection` has reported it, so Apply refuses in apps that hide the window offset until the cursor moves.
*Done when:* Apply works on a fresh show when the reported start selection can be confirmed, and still refuses when it cannot.

**K5 A test that fails if the reported-selection gate is undone.**
Issue #262 asked for exactly this and no test exists. A rule that only lives in the app module can be undone with CI green.
*Done when:* a JVM test fails if `ImeController.selection()` ever returns a selection that was never reported.

### W3 Model integrity

**K6 A voice or decision bundle must never become the chat model.**
Issue #263: picking `kokoro_int8_gpu_fp16.litertlm` released the working chat model. The import routes known bundles by name, but a renamed or misplaced file can still be picked, and `app/.../engine/EngineCoordinator.kt:74` gives up the old engine before the new one is ready.
*Done when:* the chat list leaves out the known bundles, a saved path pointing at one is refused, and the new file loads before the old one is released.

**K7 The decision bundle check needs a real signature.**
`core/.../decision/DecisionModels.kt:53-57` checks size and the first byte. A 164 MB `.gguf` or `.tflite` passes. The import deletes the working model before the new file is renamed in.
*Done when:* the check reads the LiteRT-LM magic and the pinned size, and the import renames first, deletes after.

**K8 Debug-only adb import.**
Issue #267. Every device case that starts from "import this file" needs a person at the phone, which breaks batched runs.
*Done when:* a debug build accepts an adb import of a named file from the Download folder through the same code path as the picker.

### W4 Release hardening

**K9 R8, ProGuard rules and a signed release smoke test.**
`app/build.gradle.kts:106` ships release builds unshrunk with full Kotlin symbol names, and no rules file exists.
*Done when:* the release build is minified, the rules keep the Room entities, the serializers, the native engine and the service components, and a signed release APK is installed and smoke-tested.

### W5 Privacy at rest

**K10 Encrypt the chat database.**
Issue #150. `AppDatabase` holds private conversations, AGENTS.md text and Val asks in plain text. Backups are off, but a forensic image reads it.
*Done when:* the database is SQLCipher-encrypted with the key in the Android Keystore, the migration exports, verifies the row count and swaps atomically, and the file header is unreadable without the key.

### W6 On-device performance

**K11 A faster GGUF on CPU.** Issue #147. No i8mm build variant, threads capped at 8 with no big-core bias, and the prompt prefix is rebuilt every turn.
**K12 Fallback waits from measured first-token times.** Issue #274. The waits are constants marked "first estimate"; the first-token time is already recorded per turn.
**K13 Memory admission and idle unload.** Issue #145. Free memory is checked before a load, but there is no release on pressure and no idle unload.
**K14 Diagnose the Gemma language drift.** Issue #71. English prompts answer in Portuguese or Spanish. Nothing in the engine touches language.
*Dependency:* K12 needs K14 or the benchmark work in #144 first.

### W7 Screen context and the MCP transport

**K15 Wire the MCP portal client.** Issue #123. `core/.../net/McpPortalClient.kt:72` exists and no app code imports it. The screen-context issue calls for the exact path with size caps, backpressure and a fail-closed fallback.
**K16 Bounded UI interaction with receipts.** Every side-effecting UI action through `app/.../tools/ConfirmationBroker.kt:70` with a `sha256_12` receipt and a single-use approval.
*Gate:* `tool_confirmation` and `screen_cloud_rule` must keep denying by default.

### W8 Device operability

**K17 A device self-check in Settings.** Issue #153. One copyable report for engines, NPU and GPU, voice, overlay, battery and memory. It is also the fastest way to diagnose #71 and #265 from the phone.
**K18 The Hub kit screen respects the system bars.** Issue #242. Close is the only way out and it sits under the status bar.
**K19 The Hub kit screen shows what it demonstrates.** Issue #243. Open states on first view, a count that reads as a count, real copy.
**K20 A landscape keyboard that fits.** Issue #96. The drawer handle is off screen in landscape.
**K21 Nano: unsupported, or the check failed.** Issue #265. Both are reported as "Not supported on this phone".
**K22 Close the Pixel E2E checklist.** Issue #162. Twenty manual cases are still unrun, and the password and privacy cases are the important ones.

### W9 New capability

**K23 Image input for on-device Gemma in Chat.** Issue #149.
**K24 An OWUI fallback URL.** Issue #156. Retry a LAN or Tailscale address once on a connection failure, never on a 401, a 403 or an Access rejection, and never send the Access token to a LAN host by accident.
**K25 An inline `//` instruction trigger.** Issue #154.
**K26 A clipboard AI chip.** Issue #155. Read the clipboard only on a tap.
**K27 Spoken-reply captions.** Issue #158.
**K28 Neural voices as a system TTS engine.** Issue #159.
**K29 Assistant role: activity fallback.** Issue #152. The voice session is the primary path: `HexCoreVoiceService` and `HexCoreAssistSession` read the front app once and open `HexCoreAssistActivity`; the reply is read aloud only when "Read replies aloud" is on.
`MainActivity` keeps `ACTION_ASSIST` as the fallback, the role `android.app.role.ASSISTANT` was granted in the API 34 AVD check, the app opens at its default Hub and Chat is one tap away. The Pixel 10 install, picker, physical gesture, focus and spoken answer are still pending.

**K35 Voice assistant route (VoiceInteractionService).** Issue #152. Built: `HexCoreVoiceService`, `HexCoreSessionService`, `HexCoreAssistSession`, `HexCoreAssistActivity` and the refusing `HexCoreRecognitionService`. The session applies the screen rules and shows the answer in text; it reads the answer aloud when "Read replies aloud" is on. Device verification is pending; there is no K15 dependency.
**K30 A LAN server for the on-device model.** Issue #160. LAN only, bearer token from the SecretStore, serialized through the coordinator, never forwarding to the cloud.
**K31 Quick-reply chips in keyboard chat.** Issue #269.

### W10 Backlog hygiene

**K32 Close the shipped issues with evidence. Done.** The shipped issues are closed with their evidence: #72, #73, #86, #124, #128, #130, #144, #146, #157. The partial issues carried a scoping comment that named the remaining work: #16, #123, #135, #145, #152, #243. #135 was closed before its label sweep was finished, so K33 is still open.
**K33 Sweep the labels.** Issue #135. Several issues carry no labels at all, so priority ordering cannot be read off the list.
**K34 Reconcile the documentation.** `docs/HANDOVER.md` records the 2026-11-30 head as history and now carries a 2026-12-13 pointer; `docs/C03RC_ENG_SPEC.md` is a draft that describes a view nobody built.

## Part 3: sequencing

**Wave 1, now.** K1, K2, K3, K5, K32, K33. These are small, they close the review findings, and they make the rest of the backlog honest. K1 and K2 shipped in #280; K3 is half done.
**Wave 2, next.** K4, K6, K7, K8, K17, K20, K21, K22, K29, K35. Correctness and operability, all on the phone.
**Wave 3.** K9, K10, K14, K16, K18, K19, K20, K34. Hardening and polish.
**Wave 4.** K11, K12, K13, K15, K24, K25, K26, K28.
**Wave 5.** K23, K27, K30, K31. The large new surfaces.

The waves are ordered by what unblocks the most. K17 and K8 unblock every device-verified card; K32 to K34 make the next plan cheaper.

## Part 4: the invariants no card may weaken

These are the rules the ontology lists as gates. A card that cannot hold one of them does not ship.

1. Gate 0 fails closed in `onStartInput` and `onStartInputView`, and every field is sensitive until the never-AI list has loaded.
2. No field is read on a sensitive field.
3. A write needs a diff and a single-use approval, minted in the apply handler.
4. The cloud is denied by default. Private mode beats everything.
5. Screen text needs a rule naming its own package. No wildcard and no global flag opens it.
6. Keyboard requests are ephemeral: no Open WebUI chat record, no server-side tool path.
7. The keyboard never gets tools.
8. No typed text is stored anywhere. The debug log records sizes, never text.
9. Tools need the confirmation broker, and with no screen visible the answer is deny.
10. A model file is verified against a pinned size and SHA-256 before it replaces the active model.

## Part 5: open questions for Chi

1. **The screen-context MCP transport.** Issue #123 names `lattice.pathofphi.com/mcp`. Wiring it means a network path from the phone to that portal. It needs the same Cloudflare Access treatment as Open WebUI, and it needs a decision about whether it may ever carry screen text.
2. **The fallback URL for Open WebUI.** Issue #156 wants a LAN or Tailscale address. Should the Cloudflare Access token be sent to it? The issue says no by default. Confirm.
3. **The LAN server.** Issue #160 exposes the on-device model to the home network. It is opt-in and token-guarded, but it is the first thing in this app that other devices can reach.
4. **The keyboard cloud switch.** K1 makes an explicit per-app rule override the global flag. That is a behaviour change for anyone who currently uses "allow everywhere" and expects a per-app switch to be cosmetic.
5. **Device verification.** No emulator is installed on the build machine. Paparazzi covers the screens it renders, with 73 committed goldens that CI checks, but it cannot run the keyboard inside another app. Every card in wave 2 needs a real Pixel 10 run, so that machine needs an emulator or a phone in the loop.
