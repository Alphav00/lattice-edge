# End-to-end test on every Pixel connect

*One command checks a Lattice Edge build on the real phone, from "adb sees it" to "the keyboard opens", and writes a report. A watcher can start it each time the Pixel is plugged in.*

```mermaid
flowchart LR
  A["0 Pixel authorized"] --> B["1 read version"] --> C["2 back up data"] --> D["3 get APK"]
  D --> E{"4 signer + version ok?"}
  E -- yes --> F["5 install -r"] --> G["6 androidTest"] --> H["7 launch"] --> I["8 keyboard"] --> J["9 log scan"] --> K["10 manual K-cases"] --> R["report.md"]
  E -- no --> S["stop: phone untouched"]
  A -. fail .-> S
  B -. unsure .-> S
  C -. fail .-> S
  D -. fail .-> S
```

**Legend:** boxes 0 to 5 are gates (dotted lines: those stops too): a failure there stops the run before anything that could lose data. From 6 on, a failure is recorded and the run goes on.
**ELI5:** it photocopies the app's drawers, checks the new app wears the same name tag, swaps it in, opens it, opens the keyboard, reads the crash log, then asks you about the things only a person can judge.

## Where it runs

On the computer the Pixel is plugged into (the BLD PC), because it needs `adb` and, for `-Source Build`, Gradle. Cloud sandboxes cannot run Gradle. The scripts work in Windows PowerShell 5.1 and PowerShell 7 on Windows, macOS and Linux.

Needs: Android SDK platform-tools and build-tools (found on PATH, `ANDROID_HOME`, `~/Android/Sdk` or `%LOCALAPPDATA%\Android\Sdk`), Windows `tar` (built into Windows 10 and 11), and `gh` logged in for `-Source Ci`. `-Source Build` also needs JDK 21 (the version CI uses): set `JAVA_HOME` to it, for example the JDK that comes with Android Studio. With another JDK Gradle fails and the run stops at stage 3, before anything is installed.

## Run it once

From the repo folder, in PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e.ps1
```

| Option | Default | What it does |
|---|---|---|
| `-Source Ci` | yes | Downloads `lattice-edge-debug-apk` from the latest green `android` run on `main`. |
| `-Branch <name>` | `main` | With `-Source Ci`: use the latest green CI build of that branch instead. This is how to test an unmerged change on the phone: CI builds a branch while it has an open pull request, and its run number always installs over main's earlier builds (decision 2026-12-09). A PR build that changes the database version moves the phone's chat database forward. Main's builds cannot open it until that change is merged; the stage 2 backup in the run folder is the way back. Until main builds again, `-Source Ci` stops at stage 4 because the phone's build is newer. |
| `-Source Build` | | Runs host unit tests (a failure stops the run), builds the app and the androidTest APK from this checkout. For a fresh or spare test phone only: see "Instrumented tests on the main phone" below. |
| `-Source Apk -Apk <file> [-TestApk <file>]` | | Installs an APK you already have. |
| `-Source Installed` | | Tests what is on the phone now; installs nothing. |
| `-SwitchIme` | off | Stage 8 switches to the Lattice keyboard, taps a text field, checks it opens, then switches back to your keyboard. |
| `-Interactive` | off | Stage 10 asks pass / fail / skip for each manual case and saves your notes. |
| `-BackupModels` | off | Also copies `files/models` (about 2.5 GB, 3 minutes). |
| `-SkipBackup` | off | Skips stage 2. Use only when the phone has nothing to keep. |
| `-SkipTtft` | off | Skips stage 8c (first-token timing). |
| `-TtftEngines <list>` | `NANO,GEMMA,GGUF,AUTO` | Which engines stage 8c times. Each is pinned with fallback off; `AUTO` is one normal routed turn. |
| `-TtftRuns <n>` | 3 | Runs per engine; the first includes the model load. |
| `-TtftTimeoutSec <s>` | 120 | Longest wait for one run to finish. |
| `-NoDesktopCopy` | off | Don't copy screenshots, `report.md` and `ttft.md` to `Desktop\Lattice Edge E2E <run>`. |
| `-Serial <id>` | auto | Needed only when more than one Pixel is connected. |
| `-OutRoot <folder>` | `~/lattice-edge-e2e-runs` | Where run folders go. Kept outside the repo because logcat can hold personal text. |
| `-ExpectedCertDigest <64 hex>` | | Full signer digest to compare. Without it, the known start `892bb2ac` and end `f919e0` of the BLD PC debug key are checked. |

**Expected:** the last line reads `Verdict: PASS (n passed, 0 failed)` and names `report.md`. Exit code 0 = no failures, 1 = something failed, 2 = stopped at a gate.

### Instrumented tests on the main phone

A local build has `versionCode` 1 (`app/build.gradle.kts` takes the CI run number, else `LATTICE_VERSION_CODE`, else 1). The phone runs a CI build (460 or later), so `-Source Build` against it always stops at stage 4 ("No downgrade"). That stop is on purpose: the script never installs with `-d`. Use `-Source Build` only on a fresh or spare test phone that holds nothing to keep. To try an unmerged change on the main phone, use `-Branch <name>` (CI's build of that branch) instead.

To run the androidTest APK against the app already on the main phone, build only the test APK, from the same commit as the phone's build, and pass it to `-Source Installed`:

```powershell
.\gradlew.bat assembleDebugAndroidTest
powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e.ps1 -Source Installed -TestApk app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
```

- **Expected:** stage 6 reads `OK (n tests)`. Nothing of the app is reinstalled; only the separate test package `dev.lattice.edge.test` is installed.
- The tests run inside the app's own data folder. New androidTests must use their own database names or in-memory databases, and must never clear or delete the app's databases.
- The app has one settings file (DataStore), which tests cannot rename. A test that writes settings through `SettingsRepository` must call `assumeOffDevice()` (`app/src/sharedTest/kotlin/dev/lattice/edge/data/schema/OffDevice.kt`) first in `@Before`: it runs under Robolectric in CI and is skipped on the phone. `ChatReactionsTest` and `ChatRepositoryMemoryTest` do this; on the phone they would otherwise change the current chat, the "memories in chat" switch and the reactions seed flag.

## Run it on every connect

The watcher polls `adb devices -l` every 5 seconds. When a Pixel turns up as `device` (authorized), it runs the test once. Unplug and plug back in for another run; a reconnect within 10 minutes of the last run is ignored so a loose cable does not start a second one.

Try it in a window first:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e-watch.ps1 -Source Ci
```

Then start it at every logon (one time, PowerShell, from the repo folder):

```powershell
$repo = (Get-Location).Path
$act = New-ScheduledTaskAction -Execute 'powershell.exe' `
  -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Minimized -File `"$repo\scripts\pixel-e2e-watch.ps1`" -Source Ci"
$trg = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
Register-ScheduledTask -TaskName 'Lattice Edge Pixel E2E' -Action $act -Trigger $trg -Description 'Runs scripts\pixel-e2e.ps1 when the Pixel connects'
Start-ScheduledTask -TaskName 'Lattice Edge Pixel E2E'
```

- **Expected:** `Get-ScheduledTask 'Lattice Edge Pixel E2E'` shows `Running`, and plugging in the phone creates a new folder under `~/lattice-edge-e2e-runs`.
- **To stop it:** `Unregister-ScheduledTask 'Lattice Edge Pixel E2E' -Confirm:$false`.
- The watcher takes the same options as `pixel-e2e.ps1` (except `-Serial` and `-Interactive`) and passes them on, plus `-PollSeconds` and `-MinGapMinutes` for itself. The 10-minute gap counts from when the last run finished.
- The watcher never passes `-Interactive`. Run the manual cases by hand with `-Source Installed -Interactive` when you have the phone in hand.

## What each stage checks

| Stage | Check | Pass means | On fail |
|---|---|---|---|
| 0 | One authorized Pixel | model, Android version, battery and free space recorded | stop |
| 1 | Installed version | `versionCode` read; `pm path` agrees with `dumpsys` (a missing app is a warning only when both say so) | stop if they disagree or adb fails |
| 2 | Back up app data | `run-as tar` of every data folder except caches and `files/models` gives a readable archive that lists every folder asked for, including `databases/lattice-edge.db` and `files/datastore` | stop |
| 3 | Get APK | APK from CI, a local build (host unit tests must pass), or your file | stop |
| 4 | Signer and version | `apksigner verify` passes and the signer is the BLD PC debug key; APK `versionCode` not lower than the phone's | stop |
| 5 | Install over | `adb install -r` says `Success`; every database from the backup is still there | stop |
| 6 | Instrumented tests | `am instrument` on the androidTest APK prints `OK (n tests)` with n above 0 | record |
| 7 | Launch | cold start time, pid stable for 8 s, app window in the UI dump, screenshot | record |
| 8 | Keyboard | IME registered and enabled; with `-SwitchIme`, it is shown on a text field and nothing crashed (K1, automated part) | record |
| 8b | Companion overlay | `overlay.ValGuardService` is registered; the "Display over other apps" grant is read and recorded (info only) | record |
| 8c | First token | the debug build's `bench.TtftBenchActivity` (started with `am start`, no taps) runs fixed short prompts through the real router, each engine pinned with fallback off, plus `AUTO`; a screenshot after each run; `ttft.md` and `ttft.json` | PASS when every run of an engine gives a first token, WARN when some do, FAIL when none do |
| 9 | Log scan | from stage 6 on (logcat is cleared once, at the start of stage 6): no `FATAL EXCEPTION`, `ANR`, native `Fatal signal` or tombstone header for `dev.lattice.edge` (libc logs it as `ev.lattice.edge`, the 15-character process name) | record |
| 10 | Manual cases | M1 model loads, M2 chat reply, K1 to K18 from `docs/KEYBOARD_SPEC.md` 8.2, V1 to V3 for the companion overlay (`docs/VAL_OVERLAY.md`), and the cases for changes merged after build 460 (table below) | asked or listed |

### Manual cases for changes after build 460

Build 460 (main 914f1dc) was the last full phone run. These cases cover the phone-visible changes merged since, up to main bd62b8b, plus #197 and #198 from this branch. Each case's exact steps and pass rule are in `$ManualCases` in `scripts/pixel-e2e.ps1`.

Rows that name Open WebUI or Chatterbox describe builds from before both were removed.

| Ids | Area | Pull requests |
|---|---|---|
| K21 to K24 | Private mode on the keyboard, macro key icons, Library prompt on Open WebUI, Current Sentence on an unpunctuated last sentence | #191, #192, #167, #165 |
| V4 | Quick-macro chips in Val's panel | #117 |
| M3 | Any `.litertlm` model in the LiteRT-LM engine | #118 |
| C1, C2 | Long chats trimmed to the 8192-token window; Gemma conversation reused across turns | #194 (#143, #142) |
| C3 to C7 | Gemma loads the 8192 window (4096 retry on the same backend), 8000-character rewrite on Gemma, GGUF, Nano (skipped) and Open WebUI | PR 249 |
| MS1 to MS4 | Memory Store screens, slide-to-purge, memories in chat, identity line | #178, #190, #186, #189 |
| R1 to R5 | Reactions on replies, first-use meaning sheet, lexicon screen, Retry, reaction lines sent to the model | #196 |
| SP1 to SP3 | Scratch pad notes, Pin a reply, private notes kept off Open WebUI | #208 |
| WK1 to WK3 | Wiki pages and links, Use in chat, Promote to wiki | #208 |
| RX1, RX2 | Explain and Propose memory reaction effects | #208 |
| U1 to U6 | Status tabs, Settings tabs, Hub tab and Aero theme, link-open message, Tactile Instrument theme, Chat settings sheet | #187 #248, #188 #248, #193, #180, #169 #179 #185, #248 |
| T1 to T6 | TTS engine picker, Chatterbox first piece and fallback, Speak in Chat and Val, Chatterbox settings and Status, bad Chatterbox values, neural voice loads with a locale | #184 (#127), #129, #120, #122, #137 #163, #248 |
| O1 | Home server down reported as an HTTP status, not an Access rejection | #138 |
| N1 | Gemma on NPU at temperature 0.3; NPU failure remembered | #184 (#146) |
| D1 to D4 | Decision model download, import and Try it; the decide tool from Gemma; the Decide switch in Chat | #253 |
| D5 to D9 | Decide screen: tabs and bars, threshold slider and saved inputs, photo from camera and gallery, entry from Chat and back, Reset | #270, Decide reset PR |
| V5 to V7 | Val screen context: off by default, kept on the phone even with cloud allowed, refused on sensitive fields, deny-listed apps and without the screen guard | #197 |
| U7, U8 | Hub telemetry panel with real numbers and smooth motion; reduced motion and TalkBack | #198 |
| U9 | Hub UI kit header, Close and end of list clear the status/navigation bars and cutout; Back closes the kit; portrait and landscape | #242 |

#164 (fallback when an engine throws a `java.lang.Error`) and #65 (ZP-01 word boundaries) have no phone case: their unit tests cover them and a phone cannot trigger them on demand.

The first install of a build that includes #196 (main 08d9ed8 or later) on a phone that last ran build 460 migrates the chat database from version 3 through 4 (Memory Store, #140) to 5 (`message_reactions`). A build with #208 (main bd62b8b or later) goes on to version 6 (scratch pad columns on `notes`: source, private, source message, derived from, updated, deleted). Stage 5 still checks that every database from the backup is there after the install; the stage 2 backup is the way back to an older build.

## What it never does

- Install over the app without a verified backup from stage 2, unless you pass `-SkipBackup`.
- Uninstall the app. `INSTALL_FAILED_UPDATE_INCOMPATIBLE` stops the run and points to `docs/device-update.md` step 6, which needs Chi's yes.
- Run Gradle's `connectedDebugAndroidTest`. That task uninstalls the app after the tests, which wipes its data. Stage 6 installs the test APK and calls `am instrument` instead.
- Leave a different keyboard selected. Stage 8 restores the previous keyboard in a `finally` block, even when the check fails.
- Write anything into the repo. Every output goes to the run folder; screenshots, `report.md` and `ttft.md` are also copied to the Desktop (never the tar or logcat).

## Reading the result

Each run folder (`~/lattice-edge-e2e-runs/<UTC time>/`) holds:

| File | Contents |
|---|---|
| `report.md` | verdict, device facts and one row per check |
| `results.json` | the same, for scripts |
| `run.log` | everything printed during the run |
| `lattice-edge-data.tar` (+ `.list.txt`) | the stage 2 backup; restore with `docs/device-update.md` step 6 |
| `ttft.md`, `ttft.json`, `ttft-*.png` | first-token table per run, raw bench output, one screenshot per run |
| `launch.png`, `keyboard.png`, `*.xml` | screenshots and UI dumps |
| `logcat.txt`, `logcat-crash.txt`, `crash-lines.txt` | full logs and the matched crash lines |
| `instrumented.txt`, `gradle.log`, `meminfo.txt`, `input_method.txt` | raw output of those stages |

**Run folders stay on this PC.** They hold personal data: the tar has the chat database and settings, `logcat.txt` can hold typed text, and `report.md` records the device serial, build fingerprint and PC name. The repo is public, so never attach a run folder, the tar or the logs to a GitHub issue.

For every FAIL, open one GitHub issue with what was done, what was seen and what was expected (`docs/device-update.md` step 8). Read `report.md` and `crash-lines.txt` first, then paste only the summary lines that matter (the verdict line and the FAIL rows, plus crash lines with no personal text in them). Each run keeps a data backup, so delete old run folders now and then.

## Verified on the phone, and limits

- First real run, 2026-12-08, on the BLD PC with the Pixel 10 (Android 17) and build 460: stages 0 to 9 passed, 16 passed and 0 failed. That run found and fixed the Windows `adb`, `tar` and `gh` lookups, and `.gitattributes` plus a test timing fix made the host unit tests pass on Windows.
- On Android 17, `dumpsys input_method` prints `mCurImeId`, not `mCurMethodId`; stage 8 accepts either. Field names there differ between Android versions, so a new Android release may need the same kind of fix. Stage 8 reads `mInputShown=true` or `mIsInputViewShown=true` for "shown".
- The checks added after that run (stage 1 `pm path` cross-check, stage 2 required paths, stage 3 unit-test gate) have not run on the phone yet.
- Stage 8 taps the first text field on the app's opening screen. If that screen has none, the check fails with "no text field found".
- K2 to K18 need a person, or debug fakes the spec calls for (counting engines, forced Nano error) that the app does not have yet. Automating them is the next step: one UiAutomator test per case in `app/src/androidTest`, which stage 6 then runs with no change to these scripts.
- CI does not publish an androidTest APK, so stage 6 runs only with `-Source Build` or `-TestApk`.
