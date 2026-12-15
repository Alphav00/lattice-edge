# Lattice Edge

Always-on personal AI for one person on a Google Pixel 10. It answers from on-device models when it can and from your home Open WebUI (OWUI) when it should, and keeps one shared chat history.

- **On-device:** Gemini Nano (ML Kit GenAI Prompt API, via AICore) and Gemma 4 E2B (LiteRT-LM, with native tool calling).
- **Remote:** OWUI through Cloudflare Tunnel, protected by Cloudflare Access with a service token.
- **Tools:** `get_time`, `battery_status`, `set_timer`, `open_url`, `remember`, `recall`, `decide`. They run on the phone for both Gemma and OWUI models. Tools with side effects (`set_timer`, `open_url`, `remember`) need an in-app confirmation first.
- **Home-screen widget:** a Glance widget that shows whether the assistant is on, with an **Ask** button that opens Chat.
- **Always-on:** a `specialUse` foreground service keeps Gemma loaded. Its notification has an inline reply box, there is a Quick Settings tile, and the service restarts after reboot.
- **Digital assistant:** HexCore holds the `ASSISTANT` role. The voice interaction session reads the focused screen once under the privacy rules and opens a panel; `MainActivity` stays the `ACTION_ASSIST` fallback. The reply is read aloud only when "Read replies aloud" is on. The API 34 AVD check passed for the role and the fallback; the Pixel 10 picker, gesture and session are still unverified. See [ASSISTANT.md](docs/research/android-edge-ai-kb-2026-12-13/ASSISTANT.md).
- **On-device GGUF:** a llama.cpp engine (`app/src/main/cpp/lattice_gguf.cpp`) runs GGUF models on the CPU as another local engine behind the same router.
- **Keyboard:** an input method with refine pills (Tighten, Polish, Deconstruct), Tone and Translate views, a 12-key macro pad, a Prompt Library drawer and a diff view before any text is replaced. On-device by default; Open WebUI only when you pick it and cloud is allowed (a per-app rule or Allow cloud everywhere). See [docs/KEYBOARD_SPEC.md](docs/KEYBOARD_SPEC.md).
- **Val:** an opt-in avatar that floats over every app and answers through the same chat path (off by default). Its "Roam on screen" switch lets the bubble move inside the safe area by itself. See [docs/VAL_OVERLAY.md](docs/VAL_OVERLAY.md) and [docs/avatar-roam.md](docs/avatar-roam.md).
- **Voice:** replies can be spoken in Chat and Val with the system text-to-speech engine, the on-device neural voice or a Chatterbox server. Chatterbox is never used in private mode, offline or for a reply built on screen text or an image, and the neural voice, then the system voice, take over when it is slow, down or blocked.
- **Memory Store:** Settings > Memory lists, adds, edits, deletes and restores saved memories behind a validation gate, with backup and import.
- **Decision model:** MediaPipe Decision Maker with EmbeddingGemma 2 740M (about 485 MB, downloaded or imported in Settings > Models) picks the best of several options or checks one yes or no condition, on the phone, in a single pass. Agents reach it with the `decide` tool; Chat has a Decide switch that adds a decision-helper instruction. See [docs/DECISION.md](docs/DECISION.md).

Docs: [docs/SPEC.md](docs/SPEC.md) (requirements and acceptance tests) · [docs/DESIGN.md](docs/DESIGN.md) (components, routing, threat model) · [docs/SLM_HARNESS.md](docs/SLM_HARNESS.md) (offline behaviour harness) · [docs/RESEARCH.md](docs/RESEARCH.md) (sources and live checks) · [assistant route contract](docs/assistant-route.v1.schema.json) (machine-checked) · [Google assistant surface](docs/research/google-assistant-surface-2026-12-14.md) (evidence-graded) · [Android Edge AI knowledge base](docs/research/android-edge-ai-kb-2026-12-13/README.md) (versions, sources, and GGUF notes).

## Setup

### 1. Cloudflare Access service token

1. In Zero Trust go to **Access controls > Service credentials > Service Tokens > Create Service Token**. Name it `lattice-edge-pixel`.
2. Copy the **Client ID** and **Client Secret** right away (the secret is shown only once). Store them in your key vault.
3. Open the Access application for the OWUI host (`webui.pathofphi.com`). Add the token to a policy whose action is **Service Auth** (decision `non_identity`). The existing service-token policy works; add the new token to its Include rule.
4. Check it from a shell. You should get HTTP 200 with JSON. A 302 to `*.cloudflareaccess.com` means Access rejected the token.
   ```sh
   curl -s -o /dev/null -w '%{http_code}\n' \
     -H "CF-Access-Client-Id: $CF_ID" -H "CF-Access-Client-Secret: $CF_SECRET" \
     -H "Authorization: Bearer $OWUI_KEY" https://webui.pathofphi.com/api/models
   ```

### 2. OWUI API key

In OWUI go to **Settings > Account > API keys** and create a key. An admin may need to turn on API keys under **Admin > Settings > General**.

### 3. Enter the values in the app

Open **Settings** in the app:

- **Base URL** is pre-filled with `https://webui.pathofphi.com`.
- Fill in **CF-Access-Client-Id**, **CF-Access-Client-Secret** and **OWUI API key**, then tap **Save**. Secret fields are never shown again. They read "saved".
- Tap **Test connection**. It shows the HTTP status:
  - `200 OK` means it works.
  - `Access rejected: check service token` means Access redirected the request to its login page.
  - `401` means the OWUI key is wrong.
- In **Chat**, open the model menu and pick an OWUI model. This sets the default remote model. Workspace agents such as `rex-casino` are listed too.

### 4. Gemma 4 E2B model (~2.58 GB, never bundled)

You can load the model either way:

- **Download:** paste the https link to the Gemma 4 E2B `.litertlm` file (linked from the [LiteRT-LM overview](https://developers.google.com/edge/litert-lm/overview)) and tap **Download**. The download runs in WorkManager with progress and resumes after interruptions.
- **Import:** if the file is gated (for example, Hugging Face needs you to sign in), download it in a browser and tap **Import file**.

Then pick a backend: **GPU** (default) or **NPU** (gets a longer first-reply wait, 60 s). CPU is no longer offered; a stored CPU setting reads as GPU.

### 5. Gemini Nano

In Settings, under Gemini Nano, tap **Download / update Gemini Nano** if the status is `DOWNLOADABLE`. AICore manages the model.

### 6. Always-on

1. On **Status**, turn on **Always-on service** and allow notifications.
2. Add the **Lattice Edge** Quick Settings tile.
3. In Settings, tap **Open battery optimization settings** and set Lattice Edge to "Unrestricted". The app links you there but does not force it.

## Build and install

You need JDK 21 to run Gradle (the Paparazzi plugin requires it; the code still compiles to Java 17) and the Android SDK (platform 37). CI builds without any local SDK.

```sh
./gradlew :core:test testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Expected result: `BUILD SUCCESSFUL`, and `adb` prints `Success`. Common failures:

- `SDK location not found`: set `ANDROID_HOME` or create `local.properties` with `sdk.dir=...`.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: a build signed with a different key is installed. Run `adb uninstall dev.lattice.edge` first. This also deletes the chat history and secrets.

Without an Android SDK you can still run the router and OWUI tests:

```sh
./gradlew -PcoreOnly=true :core:test
```

CI (`.github/workflows/android.yml`) runs tests and `assembleDebug` on every push and PR, then uploads the debug APK as the `lattice-edge-debug-apk` artifact.

### Room schemas and migration tests

Both Room databases (`AppDatabase`, `ImeDatabase`) export their schema to `app/schemas/<database class>/<version>.json`, and those files are committed. KSP rewrites them on every build, and CI uploads them as the `room-schemas` artifact. The "Room schema guard" step fails when the build output differs from git (a version bump without its new JSON, or an entity change without a version bump), and `scripts/check-room-schemas.py` fails when a database does not export its schema, has no JSON for its current version, has a version step without a registered `Migration`, or uses `fallbackToDestructiveMigration`. To add a schema version: bump `version`, add the `Migration` to `ALL_MIGRATIONS` (or `IME_MIGRATIONS`), push, download `room-schemas` from the failed run's artifacts and commit only the new `N.json` exactly as generated (never edit an older one). The migration tests live in `app/src/sharedTest/kotlin/dev/lattice/edge/data/schema/` and run in CI on Robolectric with `./gradlew :app:testDebugUnitTest -ProomMigrationTests` (a plain `testDebugUnitTest` skips them, so they never share a JVM with the Paparazzi tests); the same classes are compiled into `androidTest` and run on the Pixel through `am instrument`. There they run inside the app's own process and `MigrationTestHelper` deletes any database file with the test's name, so a test database must never be named `lattice-edge.db` or `lattice_ime.db`: that would wipe the chat history or the saved prompts and macros. Each test class refuses those names before touching any file.

## Pinned versions (checked 2026-11-30)

| Component | Version | How it was checked |
|---|---|---|
| LiteRT-LM `com.google.ai.edge.litertlm:litertlm-android` | 0.20.0 | Google Maven `maven-metadata.xml` `<release>`; API checked with `javap` on the AAR |
| MediaPipe `com.google.mediapipe:tasks-audio` (+ `tasks-core`) | 1.3.0 | Google Maven; Text-to-Speech API (`TextToSpeech`, `TtsStream`, `TextToSpeechOptions`, `BaseOptions`, `Delegate`) checked with `javap` on both AARs (#125). Size cost: two arm64-v8a native libraries, `libmediapipe_tasks_audio_jni.so` (16.5 MB) and `libmediapipe_tasks_jni.so` (16.6 MB) uncompressed, about 7.8 + 7.6 MB deflated in the APK (legacy JNI packaging, extracted on install), read from the AARs |
| ML Kit `com.google.mlkit:genai-prompt` | 1.0.0 | Google Maven metadata; API checked with `javap` (also `genai-common` 1.0.0); moved from 1.0.0-beta5 with the embedding library, public API additions only |
| ML Kit `com.google.mlkit:genai-embedding` | 1.0.0-alpha2 | Google Maven metadata; API checked with `javap` on the AAR (needs `genai-common` 1.0.0). Memory search, see `docs/MEMORY_SEARCH.md` |
| Android Gradle Plugin | 9.5.3 | Google Maven, newest non-alpha/beta/rc |
| Kotlin (compose and serialization plugins, KGP aligned) | 2.4.21 | Maven Central, newest stable. LiteRT-LM needs a Kotlin 2.4 stdlib. |
| KSP | 2.3.15 | Maven Central `<release>` (Dependabot bump, 2026-12-09) |
| Gradle wrapper | 9.9.3 (+ SHA-256) | services.gradle.org `versions/current` and `.sha256` |
| Compose BOM | 2026.12.00 | Google Maven (Dependabot bump, 2026-12-09) |
| activity-compose 1.13.0 · core-ktx 1.19.1 · lifecycle 2.11.1 · room 2.8.5 · datastore 1.3.0 · work 2.12.0 | | Google Maven, newest stable |
| Tink Android | 1.24.0 | Maven Central; `AndroidKeysetManager` API checked with `javap` |
| OkHttp / mockwebserver3 | 5.5.1 | Maven Central |
| kotlinx-serialization-json 1.13.0 · coroutines 1.11.0 · JUnit 4.13.2 | | Maven Central |
| compileSdk / targetSdk | 37.2 (`release(37) { minorApiLevel = 2 }`) / 37 | SDK repository `android-37.2` is on the stable channel. Compose 1.13 requires compiling against 37.1 or later. DSL from [Set up the Android 16 QPR2 SDK](https://developer.android.com/about/versions/16/qpr2/setup-sdk) |
| Glance AppWidget | 1.2.0 | Google Maven, newest stable; API checked with `javap` |

GitHub Actions tags (`checkout@v4`, `setup-java@v4`, `gradle/actions/setup-gradle@v4`, `upload-artifact@v4`) are long-lived major tags. Their latest releases could not be checked here because the GitHub API was not reachable from the build sandbox.

## Build status (honest)

- `:core` (router, OWUI client, tool schemas): compiled locally and all unit tests pass, including the 36-scenario offline harness in [docs/SLM_HARNESS.md](docs/SLM_HARNESS.md).
- `:app` (Android): compiled locally and the JVM unit tests pass. Device behaviour, native model loading and the Pixel 10 checks are still unverified. See "Unverified" in [docs/DESIGN.md](docs/DESIGN.md#unverified).

## Design tokens and fonts

The theme follows Chi's "Obsidian GamePad & Plaza Hub" tokens v1.1.0 ([docs/design-tokens.json](docs/design-tokens.json)). Dark mode uses Obsidian, light mode uses Plaza Hub, and **Settings > Theme** can force either one, or pick Horus Lighthouse, light or dark (square corners, signal blue). The code is in `app/src/main/kotlin/dev/lattice/edge/ui/theme/`.

| Font | File | Source | SHA-256 |
|---|---|---|---|
| Plus Jakarta Sans (variable, wght 200–800) | `res/font/plus_jakarta_sans.ttf` | `google/fonts` main, `ofl/plusjakartasans/PlusJakartaSans[wght].ttf` | `89b3fb38aa0d275d7a731d0d817a4f1622b316b4d7fbdedcf02ee9099ff68bc8` |
| JetBrains Mono (variable, wght 100–800) | `res/font/jetbrains_mono.ttf` | `google/fonts` main, `ofl/jetbrainsmono/JetBrainsMono[wght].ttf` | `48715a42ec242c21e9f02692891e147d022299a52e48d5e413e1a942193ffeda` |

Both fonts are under the SIL Open Font License 1.1. The license files are in `app/src/main/assets/licenses/`. Each font's weight axis stops at 800, so the token weight "black" (900) renders at 800.
