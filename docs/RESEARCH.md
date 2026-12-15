# lattice-edge · Research brief (2026-11-30)

Target phone: Google Pixel 10. Scope v1: chat + router + always-on + tools/agents.

## 1. On-device: Gemini Nano via ML Kit GenAI Prompt API (AICore)
- ML Kit GenAI APIs run Gemini Nano through AICore, an Android system service for on-device GenAI. Features include Prompt (custom text or multimodal prompts). — https://developers.google.com/ml-kit/genai
- Prompt API "currently performs best on the Pixel 10 device series, which runs the latest version of Gemini Nano (nano-v3)". — https://android-developers.googleblog.com/2025/10/ml-kit-genai-prompt-api-alpha-release.html
- Dependency `com.google.mlkit:genai-prompt`; `GenerativeModel`, `GenerateContentRequest` (multi-turn via `List<Content>`, USER/MODEL roles). API is **beta**, no SLA; may break. Background-service use and token limits are **not documented** (unverified). — https://developers.google.com/ml-kit/genai/prompt/android
- Pixel 10 family is on the GenAI supported-device list. — https://developers.google.com/ml-kit/genai

## 2. On-device: Gemma via LiteRT-LM (Google AI Edge)
- LiteRT-LM is the production orchestration layer for LLMs on LiteRT; CPU/GPU/NPU; function calling with constrained decoding; Gemma, Llama, Phi-4, Qwen. Featured Gemma-4-E2B, 2.58 GB. — https://developers.google.com/edge/litert-lm/overview
- Android dep `com.google.ai.edge.litertlm:litertlm-android` (docs use `latest.release`). `Engine(EngineConfig(modelPath, backend = Backend.GPU()))`, `engine.initialize()` (up to ~10 s, off main thread), `createConversation(ConversationConfig(tools = …))`, `sendMessageAsync(...)` Flow. Tools: `ToolSet` + `@Tool`/`@ToolParam`; automatic tool calling by default. GPU needs `<uses-native-library>` libvndksupport.so + libOpenCL.so. — https://developers.google.com/edge/litert-lm/android
- Gemma 4 "can be run as system-service via Android AICore" for more performance. — https://developers.googleblog.com/en/blazing-fast-on-device-genai-with-litert-lm/

## 3. Remote: Open WebUI over Cloudflare Tunnel + Access
- Service token auth: send `CF-Access-Client-Id` and `CF-Access-Client-Secret` on every request; app needs a Service Auth (non_identity) policy. — https://developers.cloudflare.com/cloudflare-one/access-controls/service-credentials/service-tokens/
- Both old and new (2026-08) secret formats use the same headers. — https://developers.cloudflare.com/changelog/post/2026-08-26-service-token-secret-format/
- OWUI OpenAI-compatible: `GET /api/models`, `POST /api/chat/completions` with `Authorization: Bearer <OWUI API key>` (OWUI docs; verified live for /api/models below).

## 4. Always-on on Android 15+
- `dataSync`/`mediaProcessing` FGS limited to 6 h per 24 h when backgrounded; `onTimeout` then stop. → use `specialUse` with a declared subtype. — https://developer.android.com/develop/background-work/services/fgs/timeout
- Android 15 forbids starting some FGS types (camera, mediaPlayback, mediaProjection, phoneCall, …) from BOOT_COMPLETED. — https://developer.android.com/about/versions/15/changes/foreground-service-types · `specialUse` from boot: **unverified**, test on device.

## 5. Live environment (verified 2026-11-30, not assumed)
| Item | Result |
|---|---|
| Public host | `webui.pathofphi.com` → 302 to `phi-agents.cloudflareaccess.com` (Access enforced) |
| Access app | "Open WebUI (webui.pathofphi.com)", session 24h; policies: Allow Chi (email) + non_identity service-token policy (4 tokens) |
| Tunnel | `cloudflared.service` (tunnel "mcp", token mode) on bld-golden |
| OWUI | v0.13.5, loopback 127.0.0.1:23002, `/health` 200, `/api/models` → 27 models incl. workspace agents |
| Build host | Windows bld: JDK 17, no Android SDK → build in GitHub Actions |
| Pending (needs Chi) | mint `lattice-edge-pixel` service token → Golden Keys → add to non_identity policy |

## 6. Digital assistant role (2026-12-13)
- The activity fallback is in place: `MainActivity` carries `ACTION_ASSIST` + `DEFAULT`, is
  exported and singleTop. The system can hand an assist request to the app and it opens at its
  default Hub; Chat is one tap away. **Measured on an API 34 AVD.** The AVD focus check proves
  the activity, not the visible tab.
- The role is `android.app.role.ASSISTANT`, not a runtime permission. The shell grant
  (`cmd role add-role-holder --user 0 android.app.role.ASSISTANT dev.lattice.edge`) exited 0;
  the holders were `dev.lattice.edge`; `assistant` was
  `[dev.lattice.edge/.ui.MainActivity]`; `voice_interaction_service` was empty.
- `input keyevent 219` moved focus from `QuickstepLauncher` to
  `dev.lattice.edge/.ui.MainActivity`. Logcat showed `START ... act=android.intent.action.ASSIST`.
- The Pixel 10 Settings picker, role grant, physical gesture and focus were **never**
  exercised. The AVD is not a Pixel. The AVD artifact is versionName `1.0.3`; the local
  Windows APK is `0.1.0` and was not installed on a phone.
- The voice route is in the code: `HexCoreVoiceService` and `HexCoreAssistSession` read the
  focused app once, apply the screen rules and open `HexCoreAssistActivity`. The panel answers
  by text and reads the reply aloud only when "Read replies aloud" is on.
  `HexCoreRecognitionService` refuses, so there is no microphone route. **Not measured on a
  device.** The AVD run above used an APK that exposed no voice service, so it measures the
  fallback only.
- Full record and the forward trajectory: [ASSISTANT.md](research/android-edge-ai-kb-2026-12-13/ASSISTANT.md).
- The evidence-graded Google surface review and hackathon map: [google-assistant-surface-2026-12-14.md](research/google-assistant-surface-2026-12-14.md).

## 7. Hex roam (2026-12-13)
- PR #333 adds the opt-in "Roam on screen" switch. `core/.../avatar/Roam.kt` holds the pure rules: a safe box inside the system bars and display cutout, a target at least 25% of the safe width and 96 dp away, a 40-80 dp/s ease-in-out move of 0.9-6 s, and a 2-6 s rest.
- `AvatarOverlay.restartRoam` runs one job at 30 Hz. It stops when the panel is open, the bubble is hidden, the screen is off, Battery Saver is on, or Remove animations is set. A touch holds it for 30 s. The saved dock spot changes only on a drag; Roam-off returns to it.
- The follow-up slice stores the eight newest targets as safe-box fractions in `SettingsRepository`. `Roam.nextTarget` avoids the two newest by 96 dp; `RoamTrail` drops the oldest and clamps after inset, rotation or cutout changes. Roam-off clears the trail and glides back to the saved dock; **Forget trail** clears it without turning Roam off. `RoamTrailTest` and `SettingsRepositoryTest` cover the cap, avoidance, restart persistence, clamping and the home target.
- The switch is off by default in the Status Companion panel. No new permission and no screen text. The next step is a Pixel 10 run of the touch, cutout, rotation and Battery Saver cases.

## 8. Forward trajectory (2026-12-13)
- Now: the roam trail and return-to-dock slice is on `feat/hex-roam-memory`, updated with `main`; K37 is in review. The unit and Robolectric tests are local evidence, not a phone run.
- Next: install the build on the Pixel 10 and run touch, cutout, rotation, inset and Battery Saver cases. Check that the return reaches the saved dock after a restart.
- Then: the atlas renderer and image assets are a separate follow-up PR. APK dissection, assistant replacement and system constants are outside this slice.

## Open risks
- ML Kit Prompt API is beta; background/limits undocumented.
- Gemma 4 E2B 2.58 GB download + RAM pressure alongside Nano.
- GitHub via Lattice MCP timing out (push path).
