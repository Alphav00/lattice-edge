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
  OWUI["OwuiEngine<br/>OkHttp + SSE"]
  TOOLS["AndroidToolRunner"]
  CONF["ConfirmationBroker<br/>(in-app dialog)"]
  SEC[("SecretStore<br/>DataStore + Tink + Keystore")]
  CF["Cloudflare Access<br/>+ Tunnel"]
  SRV["Open WebUI<br/>(home server)"]

  UI -- "send(text)" --> CHAT
  NOTIF -- "RemoteInput text" --> SVC
  SVC -- "send(text)" --> CHAT
  SVC -- "warmUp()" --> GEMMA
  CHAT -- "store / read history" --> DB
  CHAT -- "RouteRequest" --> R
  R -- "short plain chat" --> NANO
  R -- "tools needed / Nano missing" --> GEMMA
  R -- "long context / cloud model / Remote" --> OWUI
  GEMMA -- "@Tool call" --> TOOLS
  OWUI -- "tool_calls" --> TOOLS
  TOOLS -- "side effect? ask" --> CONF
  CONF -- "Allow / Deny" --> UI
  TOOLS -- "remember / recall" --> DB
  OWUI -- "reads CF id, secret, OWUI key" --> SEC
  OWUI -- "HTTPS + CF-Access-* + Bearer" --> CF
  CF -- "tunnel" --> SRV
```

**Legend:** rectangles are Kotlin components, cylinders are on-device storage, the diamond is the routing decision. Arrow labels name what flows across. Everything left of `Cloudflare Access` runs on the phone.

**ELI5:** your message goes to a traffic cop (the Router). The cop sends it to the small phone brain, the bigger phone brain, or the home computer, and if one of them gets stuck, the next one finishes the answer.

Code map: `core/` holds the pure-Kotlin parts (models, `ChatEngine`, `Router`, `OwuiEngine`, tool schemas) and its tests. `app/` holds the Android parts (Nano and Gemma engines, tools, Room, secrets, service, UI).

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

Steps are checked from top to bottom. "Local chain" means the on-device engines that are ready, in the order listed.

| # | Condition | Order tried | Reason shown |
|---|---|---|---|
| 1 | Private on | local chain only | `private: on-device only` |
| 2 | Mode Local, or a local model picked | local chain only | `user override: Local` |
| 3 | Mode Remote, online, OWUI healthy | OWUI > local chain | `user override: Remote` |
| 3b | Mode Remote, but offline or health fails | local chain | `Remote picked but ...` |
| 4 | Auto, offline | local chain | `offline` |
| 5 | Auto, cloud model picked or ~tokens > 3000 | OWUI > local chain (if healthy), else local | `cloud model picked` / `long context` |
| 6 | Auto, otherwise | local chain > OWUI | `short plain chat` / `tools needed: Gemma` |
| 7 | Nothing local ready, online, OWUI healthy, not private; never in Mode Local or with a local model picked | OWUI | `no on-device engine ready` |

Local chain order:

- Tools needed (keyword heuristic and tools enabled): Gemma > Nano.
- Plain chat at or under ~1200 tokens: Nano > Gemma.
- Larger plain chat: Gemma > Nano.

Nano never gets tools. OWUI gets the tool schemas whenever tools are enabled. The OWUI health check is `GET /api/models`, cached for 30 s.

Private beats the Remote override on purpose. With Private on, nothing leaves the phone.

## Threat model

| Asset or threat | Control |
|---|---|
| CF service token and OWUI key at rest | Tink AES256-GCM, with the record name as associated data. The keyset is wrapped by an Android Keystore key (`android-keystore://lattice_edge_master_key`). Values are stored in a separate DataStore. Backup and device transfer are excluded (`allowBackup=false`, `data_extraction_rules.xml`). |
| Secrets in logs or UI | The app never logs secrets. `OwuiConfig.toString()` is redacted. Secret fields are never pre-filled and show only "saved". |
| Secrets in the repo | No real values anywhere. Tests use dummy strings. `.gitignore` blocks keystores and `.env` files. |
| OWUI exposure | OWUI is reachable only through Cloudflare Access. Every request carries `CF-Access-Client-Id` and `CF-Access-Client-Secret` plus `Authorization: Bearer`. Only `https://` base URLs are accepted. Redirects are not followed, so an Access login redirect is treated as a rejection, never followed to a login page. |
| A model triggering real-world actions | Side-effect tools (`set_timer`, `open_url`, `remember`) need an in-app Allow. They are refused with an explanation when no screen is visible or after a 60 s timeout. `open_url` accepts only http(s). The timer is limited to 1 to 86400 s. |
| Private conversations | The Private toggle forces on-device engines, whatever the override. |
| Lost phone | The keyset is bound to the Keystore, and app data is in app-specific storage. Revoke the service token in Zero Trust and the OWUI key in OWUI. |

## Unverified

- `:app` has not been compiled. The sandbox had no Android SDK, so CI is the first compile.
- LiteRT-LM named constructor parameters (`systemInstruction`, `initialMessages`, `tools`, `modelPath`, `backend`, `cacheDir`, `nativeLibraryDir`) were inferred from `javap` getters. The parameter names themselves are not in bytecode.
- Whether streamed chunks are deltas or cumulative text: Gemma is assumed to send deltas (the docs print each chunk). Nano handles both.
- Whether `Backend.NPU` works on the Pixel 10 Tensor G5 is unverified. LiteRT-LM 0.20.0 also has a `Backend.GOOGLE_TENSOR` class, which this app does not use yet.
- Whether a `specialUse` FGS can start from `BOOT_COMPLETED` on Android 15+ is unverified. There is a fallback notification.
- Whether a TileService can start an FGS directly is unverified. If not, the tile opens the app, which starts the service.
- ML Kit Prompt API is beta. Its behaviour from a background service is undocumented.
