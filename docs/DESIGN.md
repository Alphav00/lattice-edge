# Lattice Edge: design

## Components

```mermaid
flowchart LR
  UI["Chat / Settings / Status<br/>(Compose)"]
  NOTIF["Notification inline reply<br/>+ QS tile"]
  SVC["AssistantService<br/>(FGS specialUse)"]
  CHAT["ChatRepository"]
  DB[("Room<br/>messages + notes")]
  R{"Router"}
  NANO["NanoEngine<br/>ML Kit / AICore"]
  GEMMA["GemmaEngine<br/>LiteRT-LM"]
  GGUF["GgufEngine<br/>llama.cpp"]
  TOOLS["AndroidToolRunner"]
  CONF["ConfirmationBroker<br/>(app dialog or notification)"]
  SEC[("SecretStore<br/>DataStore + Tink + Keystore")]

  UI -- "send(text)" --> CHAT
  NOTIF -- "RemoteInput text" --> SVC
  SVC -- "send(text)" --> CHAT
  SVC -- "warmUp()" --> GEMMA
  CHAT -- "store / read history" --> DB
  CHAT -- "RouteRequest" --> R
  R -- "short plain chat" --> NANO
  R -- "tools needed / Nano missing / larger chat" --> GEMMA
  R -- "GGUF model picked" --> GGUF
  GEMMA -- "@Tool call" --> TOOLS
  GGUF -- "@Tool call" --> TOOLS
  TOOLS -- "side effect? ask" --> CONF
  CONF -- "Allow / Deny in app" --> UI
  CONF -- "Allow / Deny notification" --> SVC
  TOOLS -- "remember / recall" --> DB
  UI -- "secrets" --> SEC
  SVC -- "secrets" --> SEC
```

**Legend:** rectangles are Kotlin components, cylinders are on-device storage, the diamond is the routing decision. Everything runs on the phone.

**ELI5:** your message goes to a traffic cop (the Router). The cop sends it to a small phone brain or a bigger phone brain on the phone, and if one gets stuck, the next one finishes the answer.

Code map: `core/` holds the pure-Kotlin parts (models, `ChatEngine`, `Router`, tool schemas) and its tests. `app/` holds the Android parts (Nano, Gemma and GGUF engines, tools, Room, secrets, service, UI).

## Digital assistant entry point

`HexCoreVoiceService` is the assistant session. The manifest declares it with
`BIND_VOICE_INTERACTION`, the `@xml/hexcore_voice_interaction` metadata and
`supportsAssist=true`. `HexCoreAssistSession` reads the focused app once, applies the screen
rules, and opens `HexCoreAssistActivity`. The panel answers by text and reads the reply aloud only
when "Read replies aloud" is on; the recognition service refuses, so there is no microphone route. `MainActivity` keeps
`android.intent.action.ASSIST` with `CATEGORY_DEFAULT` as the activity fallback, is exported and
`singleTop`, and opens at its default Hub. `AssistantService` remains the always-on foreground
service; it is not a voice-interaction service.

The switch is the system role `android.app.role.ASSISTANT`, not an app permission. The user
grants it at **Settings > Apps > Default apps > Digital assistant app** (the Pixel path; it
was not exercised on a phone). A test shell can grant it with
`cmd role add-role-holder --user 0 android.app.role.ASSISTANT dev.lattice.edge`.

Measured on an API 34 AVD: role holders `dev.lattice.edge`,
`assistant=[dev.lattice.edge/.ui.MainActivity]`, an empty `voice_interaction_service`, and
`input keyevent 219` focused `MainActivity`. The installed APK exposed no voice interaction service,
so this measures the activity fallback. The focus check proves the activity, not the visible tab;
`AppRoot` starts on the Hub. Pixel 10 hardware and the voice session are unverified. See
[ASSISTANT.md](research/android-edge-ai-kb-2026-12-13/ASSISTANT.md).

## Routing table

Steps are checked from top to bottom. "Local chain" means the on-device engines that are ready, in the order listed. No cloud engine exists.

| # | Condition | Order tried | Reason shown |
|---|---|---|---|
| 1 | Private on | local chain only | `private: on-device only` |
| 2 | Mode Local, or a local model picked | local chain only | `user override: Local` |
| 3 | Tools needed (keyword heuristic and tools enabled) | Gemma > Nano | `tools needed: Gemma` |
| 4 | Plain chat at or under ~1200 tokens | Nano > Gemma | `short plain chat` |
| 5 | Larger plain chat | Gemma > Nano | `long context` |
| 6 | No local engine ready | none | `no on-device engine ready` |

Nano never gets tools. When Private is on, web tools are not offered.

## Threat model

| Asset or threat | Control |
|---|---|
| Secrets (MCP tokens and other stored keys) at rest | Tink AES256-GCM, with the record name as associated data. The keyset is wrapped by an Android Keystore key (`android-keystore://lattice_edge_master_key`). Values are stored in a separate DataStore. Backup and device transfer are excluded (`allowBackup=false`, `data_extraction_rules.xml`). |
| Secrets in logs or UI | The app never logs secrets. Secret fields are never pre-filled and show only "saved". |
| Secrets in the repo | No real values anywhere. Tests use dummy strings. `.gitignore` blocks keystores and `.env` files. |
| Screen text and sensitive fields | Never-AI list, deny list and sensitive-field refusal; password and sensitive nodes are dropped; card, ID and one-time codes are masked. These rules are always on; there is no lab build or debug switch. Screen text goes only to the on-device model. |
| A model triggering real-world actions | Side-effect tools (`set_timer`, `open_url`, `remember`, MCP writes) need an Allow in the app dialog, or in a notification when the app screen is not visible. Without either surface, or after a 60 s timeout, the tool is refused. `open_url` accepts only http(s). The timer is limited to 1 to 86400 s. |
| Private conversations | The Private toggle keeps every run on-device and removes web tools. |
| Lost phone | The keyset is bound to the Keystore, and app data is in app-specific storage. No cloud server or cloud key exists to revoke. |

## Unverified

- `:app` has not been compiled in this review environment (no Android SDK). Changes need CI or a local build.
- LiteRT-LM named constructor parameters (`systemInstruction`, `initialMessages`, `tools`, `modelPath`, `backend`, `cacheDir`, `nativeLibraryDir`) were inferred from `javap` getters. The parameter names themselves are not in bytecode.
- Whether streamed chunks are deltas or cumulative text: Gemma is assumed to send deltas (the docs print each chunk). Nano handles both.
- Whether `Backend.NPU` works on the Pixel 10 Tensor G5 is unverified. LiteRT-LM 0.20.0 also has a `Backend.GOOGLE_TENSOR` class, which this app does not use yet.
- Whether a `specialUse` FGS can start from `BOOT_COMPLETED` on Android 15+ is unverified. There is a fallback notification.
- Whether a TileService can start an FGS directly is unverified. If not, the tile opens the app, which starts the service.
- ML Kit Prompt API is beta. Its behaviour from a background service is undocumented.
