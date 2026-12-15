# Lattice Edge: requirements (v1)

Background and sources: [RESEARCH.md](RESEARCH.md). Design: [DESIGN.md](DESIGN.md).

## Users and device
- One user (Chi), Google Pixel 10, Android 16+. minSdk 31, target/compile 37.

## Functional requirements
| ID | Requirement |
|---|---|
| F1 | Chat screen streams replies token by token. Each reply shows a badge naming the engine that answered, plus "fallback from X" when one was used. |
| F2 | Engines: Gemini Nano (ML Kit Prompt API), Gemma 4 E2B (LiteRT-LM), OWUI (`/api/chat/completions`, SSE). |
| F3 | Router order: Private (always on-device) > user override (Auto/Local/Remote) > offline or failed OWUI health check (on-device) > long context or picked cloud model (OWUI) > on-device. Within on-device: Gemma when tools are needed or Nano is unavailable, Nano for short plain chat. |
| F4 | If an engine fails before or during streaming, the next engine answers. The reply is marked with the engine that answered. |
| F5 | One conversation history (Room) is shared by all engines. Switching engines or modes never drops history. |
| F6 | The model picker lists Auto, Nano, Gemma, and every model from OWUI `/api/models`, including workspace agents and long ids that contain `:` and `/`. |
| F7 | On-device tools run for both Gemma (native `@Tool`) and OWUI (OpenAI function schema). Tools with side effects need an in-app confirmation. They are refused when no app screen is open. |
| F8 | Settings: OWUI URL, CF id and secret, OWUI key (encrypted), a connection test that shows the HTTP status, model download (with progress and resume) or SAF import, GPU/NPU backend (CPU removed in #68), Nano download, and a link to battery-optimization settings. |
| F9 | Status screen: service on/off, which engines are available, and the last route decision with its reason. |
| F10 | Always-on: a `specialUse` foreground service, a notification with inline reply that goes through the router, a Quick Settings tile toggle, and restart after boot. If Android refuses the start, the app posts a "Tap to start Lattice Edge" notification and does not crash. |
| F11 | Digital assistant role: the app is eligible for `android.app.role.ASSISTANT`. `HexCoreVoiceService` and `HexCoreAssistSession` handle the assist gesture, read the focused screen once under the screen rules, and open `HexCoreAssistActivity` for a text answer and an optional spoken reply ("Read replies aloud"). `MainActivity` keeps `ACTION_ASSIST` as the fallback. Recognition refuses every request; two-way voice is not v1. |

## Non-functional
- Secrets are encrypted at rest with Tink AES-GCM under an Android Keystore master key. They are never logged or pre-filled, and they are excluded from backup and device transfer.
- OWUI is reached only through Cloudflare Access: every request carries both `CF-Access-Client-*` headers and the OWUI bearer key. Redirects are not followed, so an Access 302 reads as "Access rejected: check service token".
- No model is bundled in the APK.

## Acceptance tests
| ID | Test | Pass when |
|---|---|---|
| AT1 Offline answer | Turn on airplane mode, Mode = Auto, send "hello". | The reply streams and its badge reads `via Gemini Nano` or `via Gemma 4 E2B`. Status shows reason `offline`. Unit tests: `RouterTest.offline_routes_local_only`, `no_engines_at_all_reports_error`. |
| AT2 Online via OWUI through Access | Online, pick an OWUI model, send "hello". | The badge reads `via Open WebUI`. Test connection shows `HTTP 200: OK`. Unit tests: `OwuiEngineTest.chat_request_carries_access_and_bearer_headers_and_streams`, `health_check_uses_models_endpoint_with_headers`, `access_redirect_is_reported_as_access_rejection_not_parse_error`. |
| AT3 Switch without losing chat | Send in Remote, switch to Local, then ask "what did I just ask?". | The local model answers using the earlier turns. Every message stays visible. |
| AT4 Mid-stream fallback | Start a long OWUI reply, then cut the network. | The reply restarts on an on-device engine. The badge reads `via Gemma 4 E2B (fallback from Open WebUI)` (or Nano). Unit test: `RouterTest.remote_failure_mid_stream_falls_back_and_marks_engine`. |
| AT5 Survives reboot | Turn the service on, then reboot. | The notification comes back after unlock, or the "Tap to start Lattice Edge" notification appears. The app does not crash. |
| AT6 Tool confirm | Send "set a timer for 2 minutes". | A dialog asks "Allow set_timer?". Deny means no timer is set and the model says so. Allow means the clock app starts the timer. Unit tests: `RouterTest.tools_needed_routes_gemma_first_with_tools`, `OwuiEngineTest.tool_call_round_trip_runs_on_device_tool`. |
| AT7 Private | Turn on Private, pick an OWUI model, Mode = Remote. | The badge is on-device and no OWUI request is made. Unit test: `RouterTest.private_stays_local_even_with_remote_override_and_cloud_model`. |
| AT8 Notification reply | Reply "what time is it" from the notification. | The answer appears in the notification and in the chat history. |
| AT9 Assistant role | AVD: grant the role and send the assist key event. Pixel 10: select Hexcore in Settings → Apps → Default apps → Digital assistant app and press the gesture. | AVD: the activity fallback is focused; the installed APK exposed no voice service. The code defaults to the Hub; the visible tab was not captured. Pixel 10: pending; the voice session, picker and spoken reply are not measured. |
