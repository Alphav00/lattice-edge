# Build signing and the BLD runner (issue #32)

## Why install-overtop fails

Android refuses to update an app signed with a different certificate
(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Each `ubuntu-latest` run makes a fresh
`~/.android/debug.keystore`, so every CI APK has a new certificate.

The fix is to sign CI debug builds with the **same** keystore the BLD PC already
uses. Then CI APKs and BLD builds install over each other. No new key is needed.

## Debug key: one-time setup (Chi, on the BLD PC, PowerShell)

`gh secret set` reads the value from stdin, so the keystore never appears on screen.

```powershell
$ks = "$env:USERPROFILE\.android\debug.keystore"
Test-Path $ks
[Convert]::ToBase64String([IO.File]::ReadAllBytes($ks)) |
  gh secret set ANDROID_DEBUG_KEYSTORE_B64 -R Alphav00/lattice-edge
gh secret list -R Alphav00/lattice-edge
```

Expected output:

- `Test-Path` prints `True`. `False` means no local build has run yet: build once
  in Android Studio, or use the keystore that signed the APK now on the phone.
- `gh secret list` shows `ANDROID_DEBUG_KEYSTORE_B64`.

Failure conditions:

- `gh: command not found` or an auth error: run `gh auth login` first.
- The phone app was installed from a CI APK, not a BLD build: the next install
  still fails once. Uninstall `dev.lattice.edge` one time (back up the saved-prompt
  library first), then installs line up from then on.

The default Android debug keystore uses alias `androiddebugkey` and password
`android`, which the workflow assumes. Set `ANDROID_DEBUG_KEYSTORE_PASS`,
`ANDROID_DEBUG_KEY_ALIAS` and `ANDROID_DEBUG_KEY_PASS` only if yours differ.

## Release key (optional, when a release build is wanted)

Gradle signs `assembleRelease` only when `LATTICE_RELEASE_KEYSTORE_PATH` points at
a real file. CI sets it from four secrets; without them the release step is skipped.

| Secret | Value |
|---|---|
| `ANDROID_RELEASE_KEYSTORE_B64` | base64 of the release `.jks` |
| `ANDROID_RELEASE_KEYSTORE_PASS` | store password |
| `ANDROID_RELEASE_KEY_ALIAS` | key alias |
| `ANDROID_RELEASE_KEY_PASS` | key password |

Making the key is a credential decision, so it is Chi's step. Keep the `.jks`
outside the repo and file it in Golden Keys; a lost release key can never sign
an update again.

```powershell
keytool -genkeypair -v -keystore "$env:USERPROFILE\lattice-release.jks" `
  -alias lattice-release -keyalg RSA -keysize 4096 -validity 10000
```

On BLD, put the four `LATTICE_RELEASE_*` values in
`%USERPROFILE%\.gradle\gradle.properties` (never in this repo), then
`.\gradlew.bat assembleRelease`.

## Minified build on the phone (qa, issue #136)

Release builds run R8 (`isMinifyEnabled`, `isShrinkResources`, rules in `app/proguard-rules.pro`). To try that
exact build on the phone without losing data, build the `qa` type: the release build signed with the debug key.

    .\gradlew --no-daemon :app:assembleQa
    adb install -r app\build\outputs\apk\qa\app-qa.apk

Build it on the PC whose debug key signed the installed app; a different key makes `install -r` fail, and
the fix is never an uninstall. The qa build is not debuggable, so `adb shell run-as` does not work on it;
install the debug APK again (`install -r`) for backups that need it. The R8 mapping for each build is in
`app/build/outputs/mapping/<type>/mapping.txt`; CI keeps the release one as an artifact.

## BLD runner: evaluation

| Option | Gain | Cost |
|---|---|---|
| Keep `ubuntu-latest` (chosen) | No host exposure; same toolchain every run | APK is built off the phone's network |
| Self-hosted runner on BLD | Builds next to adb and the Pixel | A public repo's PRs could run code on BLD; needs runner hardening and a fork-PR block |
| Mirror: BLD builds locally with the same keystore | Same certificate as CI, no runner | Two build paths to keep in step |

Recommendation: stay on `ubuntu-latest` and sign with the shared debug key above.
BLD keeps building locally with the same keystore (the mirror row). A self-hosted
runner is not added: this repo is public, and a runner would let workflow code
from pull requests run on BLD.
