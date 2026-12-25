# Lattice Edge: requirements (v1)

Background and sources: [RESEARCH.md](RESEARCH.md). Design: [DESIGN.md](DESIGN.md).

## Users and device
- One user (Chi), Google Pixel 10, Android 16+. minSdk 31, target/compile 37.

## Functional requirements
| ID | Requirement |
|---|---|
| F1 | Chat screen streams replies token by token. Each reply shows a badge naming the engine that answered, plus "fallback from X" when one was used. |
| F2 | Engines: Gemini Nano (ML Kit Prompt API), Gemma 4 E2B (LiteRT-LM), and an on-device GGUF engine (llama.cpp). No cloud AI engine is used. |
| F3 | Router order: Private and Local always stay on-device. Within the local chain: Gemma when tools are needed or Nano is unavailable, Nano for short plain chat, Gemma for larger plain chat. |
| F4 | If an engine fails before or during streaming, the next local engine answers. The reply is marked with the engine that answered. |
| F5 | One conversation history (Room) is shared by all local engines. Switching engines never drops history. |
| F6 | The model picker lists Auto, Nano, Gemma, and GGUF. |
| F7 | On-device tools run for Gemma (native `@Tool`). Tools with side effects need a confirmation: in the app dialog when a screen is visible, or in a notification from the assistant service when the app screen is not visible (notification reply and Val overlay). They are refused only when no confirmation surface exists. |
| F8 | Settings: model download (with progress and resume) or SAF import, GPU/NPU backend (CPU removed in #68), Nano download, and a link to battery-optimization settings. |
| F9 | Status screen: service on/off, which engines are available, and the last route decision with its reason. |
| F10 | Always-on: a `specialUse` foreground service, a notification with inline reply that goes through the router, a Quick Settings tile toggle, and restart after boot. If Android refuses the start, the app posts a "Tap to start Lattice Edge" notification and does not crash. |
| F11 | Digital assistant role: the app is eligible for `android.app.role.ASSISTANT`. `HexCoreVoiceService` and `HexCoreAssistSession` handle the assist gesture, read the focused screen once under the screen rules, and open `HexCoreAssistActivity` for a text answer and an optional spoken reply ("Read replies aloud"). `MainActivity` keeps `ACTION_ASSIST` as the fallback. Recognition refuses every request; two-way voice is not v1. |

## Non-functional
- Secrets are encrypted at rest with Tink AES-GCM under an Android Keystore master key. They are never logged or pre-filled, and they are excluded from backup and device transfer.
- All model runs, keyboard runs and voice runs stay on the phone. No model text leaves the device.
- Screen rules (never-AI list, deny list, sensitive-field refusal, number masking, password/sensitive node drops) are always on. There is no build flag or debug switch that turns them off.
- No model is bundled in the APK.

## Acceptance tests
| ID | Test | Pass when |
|---|---|---|
| AT1 Offline answer | Turn on airplane mode, Mode = Auto, send "hello". | The reply streams and its badge reads `via Gemini Nano`, `via Gemma 4 E2B` or `via GGUF`. Unit tests: `RouterTest.offline_routes_local_only`, `no_engines_at_all_reports_error`. |
| AT2 Engine fallback | Make the first local engine fail, then send a message. | The next local engine answers and the reply says `fallback from X`. Every message stays visible. |
| AT3 Tool confirm in app | Send "set a timer for 2 minutes" with the app open. | A dialog asks "Allow set_timer?". Deny means no timer is set and the model says so. Allow means the clock app starts the timer. |
| AT4 Tool confirm outside the app | Reply "set a timer for 2 minutes" from the notification, or ask Val while the app is closed. | A notification asks "Allow set_timer?" with Allow and Deny actions. Allow runs the tool; Deny does not. |
| AT5 Survives reboot | Turn the service on, then reboot. | The notification comes back after unlock, or the "Tap to start Lattice Edge" notification appears. The app does not crash. |
| AT6 Notification reply | Reply "what time is it" from the notification. | The answer appears in the notification and in the chat history. |
| AT7 Private | Turn on Private. | All runs stay on-device. No network tool is offered. |
| AT8 Assistant role | AVD: grant the role and send the assist key event. Pixel 10: select Hexcore in Settings → Apps → Default apps → Digital assistant app and press the gesture. | AVD: the activity fallback is focused; the installed APK exposed no voice service. The code defaults to the Hub; the visible tab was not captured. Pixel 10: pending; the voice session, picker and spoken reply are not measured. |
