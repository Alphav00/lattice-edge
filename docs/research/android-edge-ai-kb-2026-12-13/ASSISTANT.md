# Hexcore as the Android digital assistant

**As of:** 2026-12-14
**Scope:** `dev.lattice.edge` (Hexcore) as the holder of `android.app.role.ASSISTANT`. It has two
routes: an assist session through `VoiceInteractionService`, and the `MainActivity` activity
fallback. The session shows the answer in text and reads it aloud only when "Read replies aloud" is
on; it does not listen. This is not a Pixel 10 hardware result.

## 1. What is in the code

- The switch is the system role `android.app.role.ASSISTANT`. A role is not a runtime permission.
  The user grants it at Settings, or a test shell grants it with `cmd role`.
- `HexCoreVoiceService` (`app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt:30`) is the
  `VoiceInteractionService`. `app/src/main/AndroidManifest.xml:202` declares it exported with
  `android.permission.BIND_VOICE_INTERACTION`, the `android.service.voice.VoiceInteractionService`
  filter and the `@xml/hexcore_voice_interaction` metadata.
- `app/src/main/res/xml/hexcore_voice_interaction.xml` names `HexCoreSessionService` as the session
  service and `HexCoreRecognitionService` as the recognition service. It sets `supportsAssist=true`
  and `supportsLaunchVoiceAssistFromKeyguard=false`.
- `HexCoreSessionService` (`HexCoreAssist.kt:32`) creates `HexCoreAssistSession` (`:55`). `onShow`
  (`:63`) refuses a locked keyguard. `onHandleAssist` (`:74`) reads the focused `AssistStructure`
  once, applies `screenAsk` (redaction, never-AI list, per-app cloud rule, Private mode) and the
  "Use the screen in answers" opt-in (`:86`), then opens `HexCoreAssistActivity` (`:100`).
- `HexCoreAssistActivity` (`app/.../assist/HexCoreAssistActivity.kt:39`) shows the screen status, a
  question box, the answer, "Open in Chat" and "Close". The Ask button runs
  `graph.chat.send(q, screen = blocks)` and hands the reply to `graph.speech.sendSpoken` (`:82`).
  The reply is read aloud only when "Read replies aloud" (`ttsAutoSpeak`) is on; otherwise it stays
  text. The turn lands in Chat. A screen turn stays on-device unless the app's own cloud rule
  allows it.
- `HexCoreRecognitionService` (`HexCoreAssist.kt:40`) refuses every speech recognition request with
  `ERROR_CLIENT`. The session does not open the microphone. The spoken answer is TTS; there is no
  two-way voice conversation.
- `MainActivity` keeps `ACTION_ASSIST` + `DEFAULT`, is exported and singleTop, and handles the
  intent (`app/.../ui/MainActivity.kt:24`, `:43`). It is the activity fallback. `AppRoot` opens at
  its default Hub; Chat is one tap away.
- `AssistantService` is the separate `specialUse` foreground service that keeps the model warm and
  handles the notification reply. It is not the voice interaction service.

## 2. Settings and role path

| Step | Action | Result |
| :--- | :--- | :--- |
| 1 | **Settings → Apps → Default apps → Digital assistant app → Default digital assistant app** | The system picker of eligible assistants |
| 2 | Pick Hexcore | The system writes the role holder and the secure settings |
| 3 | Shell test only: `adb shell cmd role add-role-holder --user 0 android.app.role.ASSISTANT dev.lattice.edge` | Exit 0; no output on success |
| 4 | `adb shell cmd role get-role-holders --user 0 android.app.role.ASSISTANT` | `dev.lattice.edge` |
| 5 | `adb shell settings get secure assistant` | Expected to name the assist component. The 2026-12-13 AVD saw `[dev.lattice.edge/.ui.MainActivity]` on an APK that exposed no voice service |
| 6 | `adb shell settings get secure voice_interaction_service` | Expected `dev.lattice.edge/.assist.HexCoreVoiceService`. The 2026-12-13 AVD saw an empty value because the installed APK exposed no voice service |

The Settings path is the expected Pixel 10 path, taken from the official Google help. It was
not exercised on a phone. The shell path is a test path; it does not prove the picker works. The
current build's exact secure values are not measured.

## 3. Measured evidence

### 3.1 API 34 AVD mechanism check

Device: `emulator-5554`, AVD `api34`, Android 14 (API 34), x86_64.
APK: versionName `1.0.3`, 146,983,040 bytes, 10 x86_64 libraries.

| Check | Output |
| :--- | :--- |
| `cmd package resolve-activity --brief -a android.intent.action.ASSIST -p dev.lattice.edge` | `dev.lattice.edge/.ui.MainActivity` |
| Role holders before | empty |
| `cmd role add-role-holder ...` | exit 0 |
| Role holders after | `dev.lattice.edge` |
| `settings get secure assistant` | `[dev.lattice.edge/.ui.MainActivity]` |
| `settings get secure voice_interaction_service` | empty |
| Focus before `input keyevent 219` | `com.android.launcher3/...QuickstepLauncher` |
| Focus after `input keyevent 219` | `dev.lattice.edge/dev.lattice.edge.ui.MainActivity` |
| `topResumedActivity` | `dev.lattice.edge/.ui.MainActivity` |
| Logcat | `START u0 {act=android.intent.action.ASSIST ... cmp=dev.lattice.edge/.ui.MainActivity}` |
| Crash check | no `FATAL EXCEPTION`, no `ANR in dev.lattice.edge` |

The installed APK exposed no voice interaction service, so this run measures the activity
fallback. It says nothing about the current `HexCoreAssistSession`. The emulator lost its guest
once after the role grant, then was restarted. The package, the role and both settings persisted,
and the key event passed. A second restart reproduced the result. The detailed log is the workspace
artifact `emu/logs/assist-x86/summary.md`; it is separate from this branch.

The focus check proves that `MainActivity` came forward. It does not prove which tab was visible.
`AppRoot` starts on `TAB_HUB` (`ui/AppRoot.kt:88`); the Chat screen is only shown after a tab
change (`:151`).

### 3.2 Local Windows APK

- Repo: `C:\Users\alpha\lattice-edge`, branch `main` at `4718c23e`.
- versionName `0.1.0`, versionCode 1, 78,150,899 bytes, arm64 and x86_64 libraries.
- The packaged manifest contains the `ASSIST` + `DEFAULT` filter on `MainActivity` (checked with
  `aapt2 dump xmltree`).
- The tree was dirty when it was built: 45 status entries, mostly keyboard work, plus the
  uncommitted ASSIST filter.
- It was **not installed on a phone**.

This is not the 1.0.3 AVD artifact. Do not mix their results.

### 3.3 Pixel 10 hardware

- No install.
- No `android.app.role.ASSISTANT` grant.
- No Settings picker selection.
- No physical assist gesture.
- No assist-event focus result.
- No session, no screen read and no spoken answer.

On the last attempt, adb 37.0.0 listed no device. Windows reported
`Unknown USB Device (Port Reset Failed)` for the connected port. The user then said the phone was
not available. Every phone-side claim below is therefore unproven.

## 4. What remains unproven

- That the Pixel 10 Settings picker lists Hexcore with the declared voice service.
- That selecting Hexcore holds the role and writes `voice_interaction_service`.
- That the physical assist gesture opens `HexCoreAssistSession`, not the activity fallback.
- That the session reads the focused app and applies redaction on a real app.
- That the spoken answer plays on a phone.
- That the focus survives a locked screen, a work profile and a Google Play system update.
- That the role is not re-claimed by Google after an update, and how to recover it.
- Two-way voice. The recognizer refuses by design. There is no microphone route.

## 5. Forward trajectory

1. Ship both routes: the voice interaction session as the primary path and `MainActivity` as the
   fallback. The fallback needs no extra permission.
2. Run the Pixel 10 checklist: install, grant through the Settings picker, press the gesture by
   hand, record the two secure values, the foreground component, the session log and the spoken
   answer. Do not use the AVD result as a Pixel result.
3. Add a role status card in Settings with a deep link to the default-assistant page, so a failed
   or re-claimed role is visible.
4. Add two-way voice only when the voice contract (microphone permission, recognizer, session
   lifecycle, lock screen, privacy) is specified. Do not reuse the refusing recognition service.
5. Re-test after Google Play system updates. Record whether the role survives and the exact
   recovery steps.
6. Keep `AssistantService` as the always-on model and notification surface. Do not turn it into a
   voice service without the voice contract.

## 6. Toolchain verified locally

All tools were already present. Nothing was downloaded or installed for this pass.

| Tool | Version | Use |
| :--- | :--- | :--- |
| jadx | 1.5.7 | APK decompilation |
| Android SDK platform-tools | 37.0.0 | `adb` install, role, settings, focus |
| Android SDK build-tools | 37.0.0 | `aapt2` manifest check |
| Android SDK platforms | android-37.2 (also 34 and 36) | compile and target SDK |
| JDK | 21.0.7 (Adoptium) | Gradle build |
| Gradle wrapper | 9.9.3 | build |
| Python | 3.14.4 | ontology generator and check |

The APK decompiler is jadx. `aapt2` is the manifest and resource inspector. The Android SDK
`platform-tools` provides adb. No second decompiler is installed.

## 7. Sources

- [RoleManager](https://developer.android.com/reference/android/app/role/RoleManager) — the
  `android.app.role.ASSISTANT` role and role holders.
- [Intent.ACTION_ASSIST](https://developer.android.com/reference/android/content/Intent#ACTION_ASSIST)
  — the activity fallback.
- [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService)
  — the assist session route that is now in the code.
- [VoiceInteractionSession.AssistState](https://developer.android.com/reference/android/service/voice/VoiceInteractionSession.AssistState)
  — the focused screen snapshot the session reads once.
- [Settings.Secure](https://developer.android.com/reference/android/provider/Settings.Secure#ASSISTANT)
  — the `assistant` and `voice_interaction_service` keys.
- [Android roles](https://source.android.com/docs/core/permissions/roles) — the role holder model
  and the shell test path.
- [Change or remove your default digital assistant app](https://support.google.com/gemini/answer/16938321#change_or_remove_default_asistant)
  — the official Settings path, including the note that steps vary by device.

The AVD result is a local measurement of the fallback, not a vendor claim. The Pixel 10 result does
not exist.
