# Google assistant surface: evidence-graded review

**As of:** 2026-12-14
**Scope:** the Google Android assistant surface that can be observed from this repository, and the
HexCore route that uses it. This is not a dump of the Google Assistant APK. No APK or decompiled
tree is committed.
**Evidence rule:** each claim is **Verified** or **Unverified**. A claim is not made when no
artifact or public source supports it.

## 1. What is in the repository

| Artifact | What it supports |
| :--- | :--- |
| `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt` | The voice interaction service, session and refusing recognizer |
| `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssistActivity.kt` | The assist panel and its text and speech path |
| `app/src/main/AndroidManifest.xml` | The role components, the `ASSIST` fallback and the share targets |
| `app/src/main/res/xml/hexcore_voice_interaction.xml` | The session and recognition service binding |
| `docs/research/android-edge-ai-kb-2026-12-13/ASSISTANT.md` | The role path and the API 34 AVD measurement |
| `docs/GOOGLE_DESIGN_ANALYSIS.md` | The AndroidX AppFunctions AAR analysis and its typed refusals |
| `docs/assistant-route.v1.schema.json` | The machine-checked route contract |
| `docs/assistant-route.example.json` | The current route as a concrete document |

## 2. Verified surface

| Claim | Evidence | Status |
| :--- | :--- | :--- |
| The assistant role is `android.app.role.ASSISTANT`. It is a role, not a runtime permission. | `ASSISTANT.md` section 2; `RoleManager` public docs | Verified (public doc and AVD) |
| `MainActivity` accepts `android.intent.action.ASSIST` and is the activity fallback. | `AndroidManifest.xml:59`; `ASSISTANT.md` section 3.1 | Verified (code and AVD) |
| `HexCoreVoiceService` is a `VoiceInteractionService` with `BIND_VOICE_INTERACTION`. | `AndroidManifest.xml:203`; `hexcore_voice_interaction.xml` | Verified (code) |
| `HexCoreSessionService` creates `HexCoreAssistSession`; the session reads the focused `AssistStructure` once. | `HexCoreAssist.kt:32`, `:55`, `:74` | Verified (code) |
| The session refuses a locked keyguard and waits up to 1500 ms for assist data. | `HexCoreAssist.kt:63`, `:70`, `:139` | Verified (code) |
| Screen reading is opt-in and off by default. | `SettingsRepository.kt:121`; `HexCoreAssist.kt:86` | Verified (code) |
| The assist panel answers by text. It reads the answer aloud only when "Read replies aloud" is on. | `HexCoreAssistActivity.kt:82`; `SpeechController.kt:262`, `:304`; `SettingsRepository.kt:154` | Verified (code) |
| `HexCoreRecognitionService` refuses every recognition request, so there is no microphone route. | `HexCoreAssist.kt:40` to `:45` | Verified (code) |
| The assist tree walk stops at 400 nodes and depth 64. | `AssistNodes.kt:31` to `:32`; `HexCoreAssist.kt:116` | Verified (code) |
| A side-effecting tool waits 60 s for a confirmation. | `ConfirmationBroker.kt:71` | Verified (code) |
| AppFunctions has one entry point, per-function state and typed refusals. | `GOOGLE_DESIGN_ANALYSIS.md` | Verified (analysis of the published AAR) |
| The API 34 AVD held the role, set `assistant=[dev.lattice.edge/.ui.MainActivity]`, left `voice_interaction_service` empty and focused `MainActivity` on key event 219. | `ASSISTANT.md` section 3.1 | Verified (AVD only) |
| The route is machine-checked against a Draft 2020-12 schema and a real example. | `docs/assistant-route.v1.schema.json`; `scripts/verify_assistant_route.py` | Verified (contract check) |

## 3. Unverified or omitted

| Area | Why no claim is made | Status |
| :--- | :--- | :--- |
| Google Assistant APK package names, classes, intents and settings | No Google Assistant APK, decompiled tree or class list is in this repository | Omitted |
| Hidden capabilities inside the Google Assistant app | No artifact supports a capability list | Omitted |
| Google Gemini RCS internals | No artifact is in the repository | Omitted |
| MediaPipe task graph internals | Only public API names appear in the research base | Unverified |
| Pixel 10 picker, physical gesture and voice session | The AVD is not a Pixel; no phone run exists | Unverified |
| Spoken reply on a phone | No device run; the setting is off by default | Unverified |
| The app consumes `assistant-route.example.json` at runtime | The contract exists; no parser is wired into the app | Unverified |

## 4. Hackathon map

These are projects a power user can build from the verified surface. None of them needs a private
Google APK. A row marked "Needs Pixel 10" is not claimed to work on the phone yet.

| Project | What it uses | Evidence | Status |
| :--- | :--- | :--- | :--- |
| One-key assistant swap | The `ASSISTANT` role, `HexCoreVoiceService` and the `MainActivity` fallback | Manifest; `ASSISTANT.md`; AVD check | Works on the AVD; needs Pixel 10 for the picker |
| Screen-aware ask with a receipt | `AssistStructure`, `screenAsk`, the opt-in and the debug log | `HexCoreAssist.kt:74` to `:100` | Code complete; needs a Pixel 10 run |
| No-mic spoken panel | Text answer plus `sendSpoken` when auto-speak is on; the recognizer refuses | `HexCoreAssistActivity.kt:82`; `SpeechController.kt:262` | Code complete; needs a Pixel 10 run |
| System-agent defense console | AppFunctions calls to block a host, close the cloud and stop the run | `GOOGLE_DESIGN_ANALYSIS.md`; `docs/REVERSE_RED_TEAM.md` | Works on Android 16 only; unverified on a phone |
| Intent map for power users | `ASSIST`, `PROCESS_TEXT`, `SEND`, the Quick Settings tile and the widget | `AndroidManifest.xml:59`, `:63`, `:68` | Verified in the manifest |
| Error-code playground | The six `AR-` codes and their fixed actions | `assistant-route.v1.schema.json`; `verify_assistant_route.py` | Verified by the contract check |
| Contract linter for a fork | The schema, the example and the negative cases | `scripts/verify_assistant_route.py --self-test` | Verified in CI |

The strongest demo is the first three together: the phone shows HexCore in the assistant picker,
the gesture opens the session, the panel shows what it can see, and the answer is spoken only when
the user turned speech on. The honest limit is that the phone run does not exist yet.

## 5. The route contract

`docs/assistant-route.v1.schema.json` is a JSON Schema Draft 2020-12 document. It fixes:

- the version, package and role;
- the five component names;
- the screen, speech, cloud and timing defaults, with bounds;
- six error codes and the action each one takes.

`docs/assistant-route.example.json` is the route on `main` at `e099c848`. The check is:

```sh
python3 scripts/verify_assistant_route.py --self-test
```

The check validates the schema itself, validates the example, and runs ten negative cases. The
ontology gate calls the same file, so a stale contract fails `build_ontology.py --check` too. The
app does not read the example at runtime yet. The contract makes the current route reviewable and
keeps a future reader from guessing the values.

## 6. Tooling and storage

- `jadx` 1.5.7, Android SDK platform-tools 37.0.0 and build-tools 37.0.0 are the tools recorded in
  `ASSISTANT.md` section 6. No new tool was installed for this review.
- The Google artifact analysed here is the published AndroidX AppFunctions AAR, read through the
  existing `GOOGLE_DESIGN_ANALYSIS.md`. Its bytecode is not committed.
- No APK, native library or decompiled tree is committed. No file was deleted. No destructive
  command was run.
- The AVD artifact is a local measurement, not a Pixel 10 result.

## 7. Sources

Repository evidence:

- `docs/research/android-edge-ai-kb-2026-12-13/ASSISTANT.md`
- `docs/GOOGLE_DESIGN_ANALYSIS.md`
- `docs/REVERSE_RED_TEAM.md`
- `docs/assistant-route.v1.schema.json`
- `docs/assistant-route.example.json`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/res/xml/hexcore_voice_interaction.xml`
- `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt`
- `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssistActivity.kt`

Public sources:

- [RoleManager](https://developer.android.com/reference/android/app/role/RoleManager)
- [Intent.ACTION_ASSIST](https://developer.android.com/reference/android/content/Intent#ACTION_ASSIST)
- [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService)
- [VoiceInteractionSession.AssistState](https://developer.android.com/reference/android/service/voice/VoiceInteractionSession.AssistState)
- [Settings.Secure](https://developer.android.com/reference/android/provider/Settings.Secure#ASSISTANT)

The Google Assistant APK itself is not one of these sources. No claim in this document depends on
its internals.
