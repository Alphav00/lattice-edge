# lattice-edge · AutoDroid Studio 1.2.0 decompile (2026-12-13)

Static review of AutoDroid Studio 1.2.0 (`com.assassinshadow.aiserver`), the closest public app that runs a LiteRT-LM server on a phone.

Scope: static analysis only. No device or emulator was available, so no route, auth flow or model was executed. The APK and the decompiled tree are not committed; the hash below identifies the exact artifact.

## Why this matters for lattice-edge

- AutoDroid embeds the same LiteRT-LM JNI surface (`Engine`, `Conversation`, `sendMessageAsync`), so its engine behaviour is a useful comparison.
- It ships the Qualcomm HTP stack in `assets/qnnlibs` and stages it at runtime, instead of placing those libraries in `lib/`.
- Its HTTP layer is a separate Ktor server with a much larger API surface than the `litert-lm serve` baseline.
- It verifies SHA-256 on Hugging Face downloads.

## 1. Artifact

| Item | Value |
|---|---|
| Download | APKPure `d.apkpure.net/b/APK/com.assassinshadow.aiserver?version=latest` (XAPK) |
| XAPK size | 143,310,605 bytes |
| XAPK SHA-256 | `03371f0c030267d7de9aedc41ea3bca24077047601078985e36987e7daedb251` |
| Base APK | `com.assassinshadow.aiserver.apk`, 76,606,847 bytes |
| ABI split | `config.arm64_v8a.apk`, 66,578,421 bytes |
| minSdk / targetSdk | 32 / 36 |

The base APK was decompiled. Native libraries come from the arm64 split; QNN assets come from the base APK. jadx produced 17,938 files and 343 errors. Some methods are `Method not decompiled`, so absence of a string is not proof of absence of a feature.

## 2. Manifest

| Area | Finding |
|---|---|
| Application class | `com.pairip.application.Application` — PairIP licence wrapper; `CHECK_LICENSE` permission is declared. The wrapped entry point was not traced. |
| Activities | `MainActivity`, `GuideActivity` |
| Services | `AiServerService` (foreground, type `specialUse`, subtype `AI Inference Server`), `WhisperNpuService` (process `:whisperNpu`) |
| Receivers | `ServiceRestartReceiver`, `ReminderReceiver`, `BootReceiver` (exported, `BOOT_COMPLETED`) |
| Permissions | `INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `CHECK_LICENSE` |
| Flags | `usesCleartextTraffic="true"`, `largeHeap="true"`, `extractNativeLibs="true"` |
| Hardware | `android.hardware.npu` declared `required=false` |
| Vendor libs | 39 `<uses-native-library>` entries: `libOpenCL.so`, `libOpenCL-car.so`, `libOpenCL-pixel.so`, `libvndksupport.so`, `libGLESv3.so`, `libEGL.so`, `libadsprpc.so`, `libcdsprpc.so`, `libedgetpu_util.so`, `libedgetpu_litert.so`, plus MediaTek `libneuron_*`, `libmvpu*`, `libapuware*` |

The app declares boot restart, a battery-optimization exemption, and cleartext HTTP.

## 3. Native libraries

### 3.1 `lib/arm64-v8a` (from `config.arm64_v8a.apk`)

| Library | Size | Role |
|---|---|---|
| `liblitertlm_jni.so` | 22,155,680 | LiteRT-LM JNI. Exports `Java_com_google_ai_edge_litertlm_*` (`nativeCreateEngine`, `nativeCreateConversation`, `nativeSendMessageAsync`, …). |
| `libLiteRt.so` | — | LiteRT runtime used by LiteRT-LM and TFLite models. |
| `libLiteRtClGlAccelerator.so` | — | OpenCL/OpenGL accelerator for LiteRT. |
| `libLiteRtQnnWorker.so` | 7,624 | QNN dispatch worker; expects `libLiteRtDispatch_Qualcomm.so`. |
| `libqnngraph.so` | 80,208 | QNN graph helper. |
| `libexecutorch.so` | 9,057,072 | ExecuTorch runtime for `.pte` models. |
| `libmediapipe_tasks_jni.so`, `libmediapipe_tasks_textgenai_jni.so` | — | MediaPipe Tasks, including text generation. Bundled; no direct `LlmInference` reference in app classes, so the purpose is not confirmed. |
| `libllamashim.so`, `libllamavulkanshim.so` | ~45 MB for the Vulkan shim | llama.cpp shims. |
| `librnllama*.so` (7 variants, incl. `..._hexagon_opencl`) | — | llama.cpp backends: CPU, GPU, Vulkan, Hexagon/OpenCL. |
| `libquickjs-android-wrapper.so` | — | QuickJS scripting for workflows. |
| `libfbjni.so`, `libc++_shared.so`, `libdatastore_shared_counter.so`, `libandroidx.graphics.path.so` | — | Runtime support. |

I found no semantic LiteRT-LM version; the native library carries build paths and C++ symbols, so parity with the measured `litert-lm` 0.20.1 is unproven. The JNI surface (`nativeCreateEngine`, `nativeCreateConversation`, `nativeSendMessageAsync`) matches.

### 3.2 QNN is in assets, not in `lib/`

`assets/qnnlibs/` holds 21 files, 139.0 MB (132.6 MiB):

- `libQnnHtp.so` (2,433,400), `libQnnSystem.so` (2,445,944)
- HTP backends V68, V69, V73, V75, V79, V81 with `Skel` and `Stub` for each
- `libLiteRtDispatch_Qualcomm.so` (707,424)

When the NPU backend is selected, `LiteRtModelEngine.java:792` calls `i65.d(context)`. `i65` reads `assets/qnnlibs` (`ASSET_DIR`, line 15), stages it in `qnn_runtime` (`STAGE_DIR`, line 16; asset reads at line 27) and checks the files before use. The string "QNN libraries are not bundled" exists as a fallback, but 1.2.0 ships the directory it asks for.

`libqnn_llama_runner.so` / `libqnn_llama_runner_v15.so` (the ExecuTorch QNN runner) are not in either APK. `PteQnnModelEngine` looks for them in `ApplicationInfo.nativeLibraryDir` (`PteQnnModelEngine.java:919-924`), so that backend cannot start from this install unless another install path supplies the library.

## 4. Engines and model formats

The app package contains 340 classes. The chat engines are:

- `LiteRtModelEngine` — LiteRT-LM `Engine`/`Conversation`, NPU backend via QNN, `litert_cache`
- `GgufModelEngine`, `GgufGpuModelEngine`, `GgufVulkanModelEngine` — llama.cpp via rnllama
- `ExecuTorchModelEngine`, `PteQnnModelEngine` — `.pte`; the QNN variant runs `libqnn_llama_runner.so` as a separate process with a text protocol (`REWIND`, `FEED`), seq len 1024, ChatML template
- `ExternalModelEngine` — OpenAI-compatible upstream LLM
- `LoggingModelEngine` — decorator
- `WhisperNpuService` — separate speech-to-text process

`y2.java:19-21` defines the user-facing formats:

- `GGUF` → llama.cpp, "runs on any phone; GPU offload where available"
- `LITERTLM` (`.litertlm`, `.task`) → LiteRT, "the only one that can reach the NPU"
- `EXECUTORCH` (`.pte`) → ExecuTorch, accelerator baked in at export time
- `TFLITE` → vision/audio/embedding endpoints, not chat
- `IMAGE` (`.zip`) → Stable Diffusion catalog, QNN on Snapdragon, MNN on CPU

The format switch in `l4.java:701-707` confirms `.gguf` → GGUF, `.litertlm`/`.task` → LiteRT, `.pte` + `isExecuTorchChatModel` → ExecuTorch.

## 5. Server

| Property | Evidence |
|---|---|
| Stack | Ktor + Netty (`e2.java:4248`), inside `AiServerService` |
| Bind | `embeddedServer(Netty, port)` with no host argument (`e2.java:4248`). Ktor's default is `0.0.0.0`, so it is expected to listen on all interfaces. This is an inference from the API default, not an observed socket. |
| Port | Preference `"port"`, default `"8080"` (`AiServerService.java:561-563`, `MainActivity.java:1222-1224`) |
| Web UI | `/`, `/chat`, `/workflow`, `/workflows`, `/assets/{path...}`, `/stats`, `/guide` (`re3.java:92-101`) |
| Route table | `defpackage/re3.java` case 2: 200 registrations from `/` (92) to `/api/delete` (299), 28 more after line 299 (including the five `/api/shares` sub-routes at 343-347), plus workflow routes added at 330. Total: 228 registration statements, 231 endpoints with the four rerank aliases, plus the workflow `/{path...}` fallback (337) |

### 5.1 Route families

Representative lines in `re3.java`:

- Models: `GET /v1/models` (110); status, available, load, load/cancel, unload, context GET/POST, rename, cache/prune, gpu/rearm, upload, delete, storage (111-123); Hugging Face search/formats/device/files/download/jobs/account (124-133)
- OpenAI: `POST /v1/chat/completions` (212), `/v1/chat/context` (213), `/v1/embeddings` (214), image generations (219), image models (222), image edits (293), video generations (229), video models (231), `/v1/audio/speech` (291), `/v1/audio/voices` (292), `/v1/completions` (284), `/v1/responses` and `/{id}` (279-281)
- Anthropic: `POST /v1/messages` (282), `/v1/messages/count_tokens` (283)
- Ollama compatibility: `/api/tags`, `/api/ps`, `/api/version`, `/api/show` (106-109), `/api/chat`, `/api/generate` (209-210), `/api/embed`, `/api/embeddings`, `/api/pull`, `/api/delete` (296-299)
- MCP: `GET`, `DELETE`, `POST /mcp` (276-278)
- Tools: `/v1/tools` GET/POST (137-138) and the rest of the tool, prompt, report and tool-call routes (up to 181)
- Stats, prompts, reports, tool calls, system metrics and chat history (157-181)
- Backup (182-187), external LLMs (188-189), auth (193-196), users (197-200), DDNS/tunnel/restart (201-208)
- Engine config (241-242); benchmarks, endurance, power, share, devices and calibration (243-268)
- Stop routes: `/v1/chat/completions/stop`, `/stop`, `/api/stop`, `/v1/images/stop`, `/v1/videos/stop` (269-273)
- Health: `/health`, `/v1/health` (294-295)

Lines 300-356 add federation, face, audio, shares, logs and onboarding routes. The workflow server adds its own routes at 330 and a `/{path...}` fallback at 337; those are not enumerated here. The `/api/{...}` catch-all (274) covers other dashboard GETs.

### 5.2 CORS

`re3.java` case 1: reads `cors_allowed_origins` (`MainActivity.java:88`) and calls `allowHost` for each configured origin. Allowed headers: `Content-Type`, `Authorization`, `x-api-key`, `anthropic-version`, `MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name`, `Mcp-Session-Id`. Methods: `OPTIONS`, `GET`, `POST`, `DELETE`, `PUT`, `PATCH`. Default origins list is empty.

### 5.3 Auth

- `pu4.CHALLENGE` is `Bearer realm="AutoDroid Studio"`. I found no use of this constant outside its declaration, so I cannot say the server sends that header.
- The gate is an HMAC-SHA256 session cookie named `aiserver_gate`; token format `gate|expiry|password`, 30-day "remember" or 12-hour sitting (`pu4.f`, `pu4.h`).
- `lan_no_password` (`MainActivity.java:107`) skips the password only for private addresses: RFC1918, IPv6 ULA, IPv4/IPv6 link-local (`pu4.e`).
- `/v1/auth/status|login|logout|password` (193-196) and `/v1/users*` (197-200) exist. Status reports `password_gate`, `users_enabled`, `open` (`yr.java:678-684`).
- The decompiled calls to `pu4.b`/`pu4.e` are in `/v1/auth/status` (`yr.java:678,684`). `yr.c` (`yr.java:108`) and `e2.Z` (`e2.java:3395`) take a `PipelineCall` but are not decompiled, so they could gate other routes. API enforcement is unproven; the gate may be UI-only.
- With no password set, status reports `open: true` (`yr.java:682`).

### 5.4 Streaming

`q.java` parses `stream_options` (2551, 2793, 3014, 3262), so the request layer expects streaming, but the SSE writer `e2.g3` is not decompiled (`e2.java:4242`). The `ServerSentEventKt` import in `re3` is a colon constant used by CORS, not SSE evidence. SSE framing is unverified.

## 6. Model download integrity

- Hugging Face file metadata includes `sha256` from LFS (`d0.java:39-40`).
- The expected hash is passed into the downloader (`v2.java:473`; also `k3.java`).
- `cb4.h()` computes SHA-256 while finalising the `.part` file and, if `expected != actual`, deletes it and fails with "Checksum mismatch — the download was corrupted and has been removed." (`cb4.java:60` for the digest, `cb4.java:258` for the rejection).
- Resume uses `Range`, handles 206/416, and explains 401/403 gated-model failures.

## 7. Comparison with the measured LiteRT-LM baseline

Baseline: `litert-lm` 0.20.1 Python server, port 9379, measured separately with Qwen3-0.6B int4 on CPU (4 cores). The NPU row is capability, not measurement. Three endpoints answered; `/v1/embeddings` returned 500 and `/chat/completions` 404.

| Aspect | LiteRT-LM 0.20.1 (measured) | AutoDroid 1.2.0 (static) |
|---|---|---|
| Process | Python `litert-lm serve` | Android foreground service, Ktor/Netty in-process |
| Default port | 9379 | 8080, user-configurable |
| Bind | Local run on 127.0.0.1 | No host argument; Ktor default `0.0.0.0` (not observed) |
| Routes | 3 answering: `/v1/models`, `/v1/chat/completions`, `/v1/responses`; `/v1/embeddings` 500 and `/chat/completions` 404 | 231 explicit endpoints (228 registrations; the four rerank aliases add three) plus workflow routes |
| Streaming | Measured SSE: `text/event-stream`, role/content deltas, `finish_reason`, usage frame, `data: [DONE]` | `stream_options` parsed; SSE writer not decompiled; framing unverified |
| Core inference API | OpenAI chat + responses, SSE | Same endpoints, plus completions, embeddings, rerank, tokenize |
| Auth | None | Optional password gate and user accounts, LAN bypass option; open when neither is configured (API enforcement unproven) |
| CORS | Not measured | Per-origin allowlist, MCP and Anthropic headers allowed |
| Model format | `.litertlm` | `.litertlm`/`.task`, `.gguf`, `.pte`, `.tflite`, image `.zip` |
| NPU | Not exercised (measured run was CPU); CLI backend selectable | Full Qualcomm HTP stack in `assets/qnnlibs` (V68–V81); ExecuTorch QNN runner expected in `nativeLibraryDir` but not shipped; not exercised |
| Model lifecycle | CLI flags | Load/unload/context/rename/upload/delete/storage, HF search and download with SHA-256 |
| Error format | HTML | JSON via Ktor responders (shape not tested) |
| Extras | — | MCP server, 65 workflow task types, sites, knowledge base, benchmarks, tunnels/DDNS, backups, bots |

**Answer to the core question:** AutoDroid embeds the LiteRT-LM runtime (`liblitertlm_jni.so`, `com.google.ai.edge.litertlm` API) and reuses its engine/conversation model, but it does **not** reuse the Python server or its route layer. The HTTP API is a separate Ktor implementation that reproduces the OpenAI surface and adds Anthropic, Ollama, MCP and management APIs. The measured baseline is a small subset of this surface, not the same server with a different port.

## 8. What was not verified

- No device or emulator: no route was called, no model was loaded, no SSE stream was observed.
- Bind address `0.0.0.0` is Ktor's default, inferred from the missing host argument.
- `pu4.CHALLENGE` appears unused in the decompiled code; actual 401 behaviour is unknown.
- Gate enforcement is unproven: `yr.c` and `e2.Z` (both take a `PipelineCall`) are not decompiled, so a middleware check cannot be ruled out.
- The ExecuTorch QNN runners (`libqnn_llama_runner.so`, `_v15.so`) are absent from both APKs and are looked up in `nativeLibraryDir`, so that path cannot run as shipped.
- jadx errors and R8 obfuscation hide some call paths; `defpackage` names are not original.

## 9. Reproducibility

- Artifact: APKPure XAPK `com.assassinshadow.aiserver` 1.2.0, 143,310,605 bytes, SHA-256 `03371f0c030267d7de9aedc41ea3bca24077047601078985e36987e7daedb251`. Base APK 76,606,847 bytes; arm64 split 66,578,421 bytes.
- Toolchain: jadx 1.5.7, Temurin JRE 21, no `--deobf`. Decompile result: 17,938 files, 343 errors.
- The APK, the split APKs and the decompiled tree are not in this repository.
