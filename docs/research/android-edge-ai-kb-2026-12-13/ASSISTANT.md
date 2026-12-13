# Hexcore as the Android digital assistant

**As of:** 2026-12-13
**Scope:** `dev.lattice.edge` (Hexcore) as the holder of `android.app.role.ASSISTANT`, using the
activity-only route. This is not a Pixel 10 hardware result.

## 1. What is in the code

- `app/src/main/AndroidManifest.xml`: `.ui.MainActivity` declares
  `android.intent.action.ASSIST` with `android.intent.category.DEFAULT`. The activity is
  `android:exported="true"` and `android:launchMode="singleTop"`.
- `app/src/main/kotlin/dev/lattice/edge/ui/MainActivity.kt:24`: `onCreate` calls
  `handleIntent(intent)` and renders `AppRoot` at its default Hub tab; Chat is one tap away.
  `onNewIntent` at `:43` does the same when the singleTop activity is already running.
- No `VoiceInteractionService` and no `VoiceInteractionSession`. The assistant is an activity,
  so it is foreground-only. `AssistantService` is the separate `specialUse` foreground service
  that keeps the model warm and handles the notification reply. It is not a voice-interaction
  service.
- The switch is the system role `android.app.role.ASSISTANT`. A role is not a runtime
  permission. The app cannot grant it to itself. The user grants it in Settings, or a test
  shell grants it with `cmd role`.

## 2. Settings and role path

| Step | Action | Result |
| :--- | :--- | :--- |
| 1 | **Settings → Apps → Default apps → Digital assistant app → Default digital assistant app** | The system picker of eligible assistants |
| 2 | Pick Hexcore | The system writes the role holder and the secure setting |
| 3 | Shell test only: `adb shell cmd role add-role-holder --user 0 android.app.role.ASSISTANT dev.lattice.edge` | Exit 0; no output on success |
| 4 | `adb shell cmd role get-role-holders --user 0 android.app.role.ASSISTANT` | `dev.lattice.edge` |
| 5 | `adb shell settings get secure assistant` | `dev.lattice.edge/.ui.MainActivity` |
| 6 | `adb shell settings get secure voice_interaction_service` | empty, as expected for the activity-only route |

The Settings path is the expected Pixel 10 path, taken from the official Google help. It was
not exercised on a phone. The shell path is a test path; it does not prove the picker works.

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

The emulator lost its guest once after the role grant, then was restarted. The package, the
role and both settings persisted, and the key event passed. A second restart reproduced the
result. The detailed log is the workspace artifact `emu/logs/assist-x86/summary.md`; it is
separate from this branch.

The focus check proves that `MainActivity` came forward. It does not prove which tab was
visible. `AppRoot` starts on `TAB_HUB` (`ui/AppRoot.kt:88`); the Chat screen is only shown
after a tab change (`:151`).

### 3.2 Local Windows APK

- Repo: `C:\Users\alpha\lattice-edge`, branch `main` at `4718c23e`.
- versionName `0.1.0`, versionCode 1, 78,150,899 bytes, arm64 and x86_64 libraries.
- The packaged manifest contains the `ASSIST` + `DEFAULT` filter on `MainActivity` (checked
  with `aapt2 dump xmltree`).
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

On the last attempt, adb 37.0.0 listed no device. Windows reported
`Unknown USB Device (Port Reset Failed)` for the connected port. The user then said the phone
was not available. Every phone-side claim below is therefore unproven.

## 4. What remains unproven

- That the Pixel 10 Settings picker lists Hexcore after install and role eligibility.
- That selecting Hexcore in the picker holds the role and writes the setting.
- That the physical power-button gesture opens `MainActivity`.
- Which tab appears after a fresh assist. The code defaults to the Hub; this was not observed
  on a phone.
- That the focus survives a locked screen, a work profile, and a Google Play system update.
- That the role is not re-claimed by Google after an update, and how to recover it.
- Voice conversation. There is no `VoiceInteractionService`, no session, and no voice UI.

## 5. Forward trajectory

1. Ship the activity-only route. It is the smallest route that can hold the role and receive
   `ACTION_ASSIST`, and it keeps `AssistantService` unchanged.
2. Run the Pixel 10 checklist: install, grant through the Settings picker, press the gesture by
   hand, record the focused component. Do not use the AVD result as a Pixel result.
3. Add a role status card in Settings with a deep link to the default-assistant page, so a
   failed or re-claimed role is visible.
4. Add a `VoiceInteractionService` and a session only when the voice contract (audio, session
   lifecycle, lock screen, privacy) is specified. Keep the activity route as the fallback.
5. Re-test after Google Play system updates. Record whether the role survives and the exact
   recovery steps.
6. Keep `AssistantService` as the always-on model and notification surface. Do not turn it into
   a voice service without the voice contract.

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
  — the assist intent.
- [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService)
  — the voice route that is not built.
- [Settings.Secure](https://developer.android.com/reference/android/provider/Settings.Secure#ASSISTANT)
  — the `assistant` and `voice_interaction_service` keys.
- [Android roles](https://source.android.com/docs/core/permissions/roles) — the role holder
  model and the shell test path.
- [Change or remove your default digital assistant app](https://support.google.com/gemini/answer/16938321#change_or_remove_default_asistant)
  — the official Settings path, including the note that steps vary by device.

The AVD result is a local measurement, not a vendor claim. The Pixel 10 result does not exist.
