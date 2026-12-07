# Putting a new Lattice Edge on the Pixel (without losing your stuff)

*A field guide. Run on 2026-12-07 to move the Pixel 10 from build 210 to build 224.*

```mermaid
flowchart LR
  A["1. adb sees phone"] -- "serial + 'device'" --> B["2. read version"]
  B -- "versionCode on phone" --> C["3. back up app data"]
  C -- "two .tar files, listed" --> D["4. get main's APK"]
  D -- "cert digest matches PC key" --> E{"5. install over"}
  E -- "Success" --> G["7. smoke test"]
  E -- "UPDATE_INCOMPATIBLE" --> F["6. uninstall, install, restore"]
  F -- "files back in place" --> G
  G -- "errors with evidence" --> H["8. GitHub issues"]
```

**Legend:** boxes are steps; arrow labels are what one step hands the next; the diamond is the only fork.
**ELI5:** the phone only lets an app be replaced by one wearing the same name tag (signing key). If the tag differs, you must take the old app off, which empties its drawers, so we photocopy the drawers first and put everything back after.

| Step | Takes | Can lose data? |
|---|---|---|
| 1-2 connect, read version | 1 min | no |
| 3 back up | 3 min (2.5 GB model) | no |
| 4 get APK, check signer | 2 min | no |
| 5 install over | 1 min | no |
| 6 uninstall + restore | 3 min | **yes, without step 3** |
| 7 smoke test | 5 min | no |

All blocks are **Command Prompt (cmd.exe)** on the BLD PC unless marked. Do not use PowerShell `>` for binary files: it corrupts them.

## 1. Connect

```bat
cd /d C:\Users\alpha\Android\Sdk\platform-tools
adb devices -l
```

- **Expected:** one line ending in `device ... model:Pixel_10`.
- **Fails if:** the list is empty (cable, or USB debugging off) or the line says `unauthorized` (accept the prompt on the phone).

## 2. Read the installed version

```bat
adb shell "dumpsys package dev.lattice.edge | grep -E 'versionName|versionCode|firstInstallTime|lastUpdateTime'"
```

- **Expected:** `versionCode=<number>`. For CI builds this is the `android` workflow's run number; match it to a commit under the repo's Actions tab.
- **Fails if:** no output (app not installed).

## 3. Back up (app data first, model second)

```bat
adb shell am force-stop dev.lattice.edge
adb shell "run-as dev.lattice.edge ls -la ."
adb exec-out run-as dev.lattice.edge tar cf - databases files/datastore shared_prefs no_backup > "%USERPROFILE%\Desktop\lattice-edge-data.tar"
tar tf "%USERPROFILE%\Desktop\lattice-edge-data.tar"
adb exec-out run-as dev.lattice.edge tar cf - files/models > "%USERPROFILE%\Desktop\lattice-edge-models.tar"
tar tvf "%USERPROFILE%\Desktop\lattice-edge-models.tar"
```

- **Expected:** `tar tf` lists `databases/lattice-edge.db` (chats) and `files/datastore/settings.preferences_pb` (settings). If you have saved prompts it also lists `databases/lattice_ime.db`. The models listing shows each model at its full size.
- **Fails if:** `tar tf` errors or lists nothing: the file holds an error message, not an archive. Do not go on.
- **Look at the `ls -la` output first** and add any folder you see that is not in the tar command. The 2026-12-07 run copied only `databases`, `files/datastore` and `files/models`.
- Keep a second copy of the data tar somewhere else before step 6.

## 4. Get main's APK and check who signed it

PowerShell (needs `gh auth status` to say logged in):

```powershell
gh run list -R Alphav00/lattice-edge --workflow android --branch main --limit 1
gh run download -R Alphav00/lattice-edge -n lattice-edge-debug-apk -D "$env:USERPROFILE\Downloads\lattice-edge-apk"
$bt = Get-ChildItem C:\Users\alpha\Android\Sdk\build-tools -Directory | Sort-Object Name | Select-Object -Last 1
& "$($bt.FullName)\apksigner.bat" verify --print-certs "$env:USERPROFILE\Downloads\lattice-edge-apk\app-debug.apk"
```

- **Expected:** `V2 Signer: certificate SHA-256 digest: 892bb2ac...f919e0`. That is the BLD PC debug key, which CI uses since the `ANDROID_DEBUG_KEYSTORE_B64` secret was set (see `docs/build-signing.md`).
- **Fails if:** `gh` says `HTTP 401: Bad credentials`: run `gh auth login -h github.com -p https -w`. A different digest means CI fell back to a throwaway key; check that the secret still exists.

## 5. Install over the top

```bat
adb install -r "%USERPROFILE%\Downloads\lattice-edge-apk\app-debug.apk"
```

- **Expected:** `Success`. Go to step 7.
- **Fails if:** `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: the app on the phone was signed with another key. Go to step 6. `INSTALL_FAILED_VERSION_DOWNGRADE`: the phone has a higher versionCode; pick a newer run.

## 6. One-time reinstall and restore

Only with a verified backup from step 3 and Chi's explicit yes.

```bat
adb uninstall dev.lattice.edge
adb install "%USERPROFILE%\Downloads\lattice-edge-apk\app-debug.apk"
adb shell am force-stop dev.lattice.edge
adb push "%USERPROFILE%\Desktop\lattice-edge-data.tar" /data/local/tmp/le-data.tar
adb shell "cat /data/local/tmp/le-data.tar | run-as dev.lattice.edge tar xf - ; echo tar-rc=$?"
adb shell "run-as dev.lattice.edge ls -l databases files/datastore"
adb shell rm -f /data/local/tmp/le-data.tar
```

Repeat the last four lines with `lattice-edge-models.tar` and `ls -l files/models`.

- **Expected:** `tar-rc=0`, then the same file names and sizes as before the uninstall.
- **Fails if:** you restore with `adb exec-in run-as dev.lattice.edge tar xf - < file`. On this PC (adb 37.0.0, Windows) that command returned without error and wrote nothing. Use the push-and-pipe form above.
- Do not open the app between install and restore. The keyboard must be switched on again afterwards in Android settings.

## 7. Smoke test

```bat
adb logcat -c
adb shell am start -n dev.lattice.edge/.ui.MainActivity
adb shell pidof dev.lattice.edge
adb logcat -d -v time *:W | findstr /i "lattice FATAL AndroidRuntime"
```

Then, in the app: Settings, pick a runtime, load the model, send one short prompt in Chat, open the Lattice keyboard in any text field.

- **Expected:** a pid, no `FATAL` lines, engine state `Ready`, a reply in the chat row.
- **Fails if:** the pid changes during a reply (the app was killed) or logcat shows `FATAL EXCEPTION`. Save the logcat lines for the issue.

| 2026-12-07 result, build 224 | Outcome |
|---|---|
| Launch | pass |
| GGUF load (3292 MB model) | pass, `Ready` within 7 s |
| GGUF reply | answers, but ends with a stray `<` (issue #47) |
| Keyboard window opens | pass; refine and macro keys not pressed |
| Gemma (LiteRT-LM) reply | not run: no `.litertlm` model on the phone at test time |

## 8. Log every error

One GitHub issue per error: what was done, what was seen, what was expected, the evidence (command output or logcat), and what is still unknown. Fix one issue per pull request.
