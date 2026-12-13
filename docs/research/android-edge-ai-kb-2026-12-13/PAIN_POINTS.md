# Pain Points Others Hit

**As of:** 2026-12-13

**How to read this:** These are public reports from GitHub, Stack Overflow, Google’s documentation, and device reviews. They are not my tests. One report shows that one team hit a problem. It does not prove that every device has the problem. I name the path and the version where the report gives them.

The goal is simple: we should know the common failure modes before we design the next project.

## 1. Top risks

| Risk | Where it shows up | Why it hurts | Guardrail |
|---|---|---|---|
| GPU works on one device, fails on another | MediaPipe, LiteRT, LiteRT-LM | The same model can crash, hang, or fall back to slow CPU | Test on the target phone; keep a CPU path; never promise a frame rate from a web demo |
| Native crash in a release build | MediaPipe LLM Inference | Debug works, release crashes after R8 shrinking | Test the minified release build; keep JNI rules; prefer LiteRT-LM |
| Memory grows over a long session | LiteRT-LM | A companion app gets killed after many turns | Run a 100+ turn soak test; watch native and graphics memory |
| NPU regresses between patch versions | LiteRT-LM | A small upgrade can make decode 75× slower | Pin the runtime; benchmark before and after every upgrade |
| “Feature not available” | ML Kit GenAI | A supported-looking phone cannot run the API | Call `checkStatus()` at runtime; keep a local fallback |
| No emulator support | ML Kit GenAI / AICore | The team cannot test in CI or on a laptop | Buy or reserve physical devices; put the API behind an interface |
| Foreground and quota limits | ML Kit GenAI | Background jobs fail; rapid tests hit `BUSY` | Do not use it for background work; rate-limit; handle `BUSY` |
| 16 KB page-size failure | MediaPipe, LiteRT | Play Console rejects the APK | Check every native library; use a current AAR |
| Decision Maker API is young | MediaPipe Decision Maker | Docs, model URLs, and package versions do not match | Pin 1.3.0; test Android, not only web; own the model asset |
| Pixel 10 RAM is partly reserved | Pixel 10 | The base phone has less RAM for our app than the spec says | Budget for about 8.5–9 GB, not 12 GB |

## 2. MediaPipe pain points

### 2.1 GPU delegate is not uniform

One team tested selfie segmentation on a Pixel 9 with Android 15. GPU inference failed, became very slow, or crashed on some devices. CPU inference was 90+ ms. The same model on the web with GPU was under 3 ms. This is the classic trap: the model is fine, but the Android delegate is not.

A second report showed a GPU-only batch mismatch: “expected 1 but got 8” during image segmentation. The model and delegate disagreed about batch size.

**Guardrail:** test GPU on each target model and phone. Keep a CPU fallback. Do not use a browser demo as proof of Android latency.

### 2.2 The old LLM path has native crashes

MediaPipe LLM Inference (`tasks-genai`) is maintenance-only. The public reports show why that matters:

- A release build with R8 enabled crashed in `libllm_inference_engine_jni.so`. Debug builds worked.
- A Pixel 6 Pro crashed with SIGSEGV on the first `generateResponse()` after a successful load.
- An Exynos phone crashed because the library tried to use a Qualcomm-only OpenCL symbol.
- Closing a large model took minutes, or crashed.

These are reports against 0.10.x. They are one more reason not to start new work on `tasks-genai`.

**Guardrail:** use LiteRT-LM for new LLM work. If we must touch an old app, test the minified release build, test model close, and test on every vendor GPU we support.

### 2.3 16 KB page size broke older AARs

Android 15 introduced 16 KB memory page support. Older MediaPipe native libraries were built for 4 KB pages. Teams saw Play Console errors and failures on 16 KB devices. Google fixed this in the 0.10.26.1 and 0.10.29 line.

The current 1.3.0 AAR should be checked, not assumed. Old tutorials often use 0.10.x or the misleading `0.20230731` version.

**Guardrail:** inspect the APK with the Android 16 KB tool, or let Play Console check it. Use 1.3.0. Do not copy an old dependency from a blog post.

### 2.4 Maven has a misleading legacy version

MediaPipe’s Maven page lists `0.20230731` next to the `0.10.x` line. The date-like version looks newer to a human and to some IDE inspectors. It is an old legacy artifact.

**Guardrail:** use `1.3.0`. Ignore `0.20230731`. Check the version against the release notes, not the visual order in the repository.

### 2.5 Decision Maker is new, and the edges are rough

Early public reports on the web package show:

- a documented model URL that returned 404;
- no EmbeddingGemma decision model in the public bucket at that time;
- package 1.1.1 failing above 2,048 tokens, while a later release worked at 4,096;
- `delegate: "CPU"` failing for an EmbeddingGemma 2 container on the web;
- `normalizePrior` being ignored by the web runtime.

These are web-package reports, not Android reports. They still show the maturity level: the API is new, and the docs can be ahead of the assets.

Android has its own limits:

- it can load a fitted head, but it cannot export one;
- fitted heads do not support `ScoreQuestion`, image choices, or audio choices;
- long inputs are split into at most four spans;
- the head must use the same model that created it.

**Guardrail:** pin 1.3.0. Export heads in Python. Test the exact Android artifact. Do not assume a web example will behave the same. Keep the fallback path.

### 2.6 Accuracy is not the same as calibration

MediaPipe says Decision Maker returns calibrated probabilities. That does not mean the answer is correct. One early independent browser test reported 75% accuracy, below a Gemini Nano comparison. The sample was small and the test was not on Android. Treat it as a warning, not a verdict.

**Guardrail:** build our own labeled set. Measure accuracy and calibration on the Pixel 10. Do not ship on vendor claims alone.

## 3. LiteRT pain points

### 3.1 The GPU API changed under `Interpreter`

LiteRT Maven V2 changed the GPU path. The official migration guide says GPU acceleration with the `Interpreter` API is exclusive to the V1 packages. If we use Maven V2, we must move to `CompiledModel` for GPU.

Teams that mixed old `org.tensorflow` artifacts with new `com.google.ai.edge.litert` artifacts hit missing classes such as `GpuDelegateFactory$Options`.

**Guardrail:** choose one stack. For new code, use `com.google.ai.edge.litert:litert:2.4.2` with `CompiledModel`. Remove old TensorFlow Lite GPU artifacts. Check the dependency tree.

### 3.2 GPU failures are model- and device-specific

Public LiteRT reports include:

- a GPU delegate that hard-crashed a Pixel 8a and rebooted it on a specific attention model;
- a GPU hang after the first frame on an Adreno 650 device;
- an OpenCL kernel build failure on a Pixel 5;
- a GPU accelerator that failed to register at all;
- YOLO models that failed on the GPU delegate because of unsupported ops or missing classes.

These are not all Pixel 10 reports. They show the shape of the problem: a GPU delegate is a model compiler, and model ops, drivers, and memory all matter.

**Guardrail:** build a device matrix. Catch delegate creation failure. Fall back to CPU. Do not deploy a model that has only run on one phone.

### 3.3 16 KB packaging still needs a check

LiteRT Support 1.4.0 shipped `libimage_processing_util_jni.so` with 4 KB alignment. Play Console rejected it under the 16 KB rule. The other LiteRT libraries were aligned.

That is an old package. The lesson is current: native helper libraries can lag the main runtime.

**Guardrail:** inspect the final APK, not only the main dependency. Check every `.so` file. Use 2.4.2 and recheck.

### 3.4 Source builds are a separate project

Reports show GPU delegate builds failing on macOS because the linker tried to use CoreFoundation, and CMake builds failing because GPU code needed Android API 26 while the library claimed a lower minimum.

**Guardrail:** use the prebuilt Maven artifacts. If we must build from source, use Linux CI and pin the NDK, CMake, and API level.

### 3.5 NNAPI is not a guarantee

One team saw NNAPI initialize on a Samsung tablet, then silently fall back to CPU. The app was much slower than on an older device.

**Guardrail:** treat NNAPI as a legacy path. Measure the actual delegate. Do not infer acceleration from a log line.

## 4. LiteRT-LM pain points

### 4.1 GPU load can freeze the UI

One team loaded a model with `Backend.GPU()` on a background thread. The app still missed about 68 frames and froze for about 580 ms. The load took 2.4–5.9 seconds. The guide told them to use a background thread; that was not enough.

Another team found that a GPU init failure had no automatic CPU fallback. The app showed an error to the user.

**Guardrail:** show a real loading state. Preload before the user asks. Catch init failure. Offer CPU or a smaller model. Do not assume “background thread” means “no jank.”

### 4.2 Long sessions leak memory

Several reports show memory growth:

- repeated `conversation.close()` and `createConversation()` grew Private Other memory over 250 turns;
- with MTP and `Conversation.clone()`, native memory grew about 30 MB per request; Gemma 4 E4B exhausted a 12 GB phone after about 35 requests;
- the OpenCL GPU path grew about 110 MB per turn and was OOM-killed on a 6 GB device;
- deleting a GPU engine on an older release left about 2 GB of graphics memory, and the second engine was killed.

These are version-specific reports. They are also exactly the workload a companion app creates: many turns, repeated conversations, long life.

**Guardrail:** run a soak test. Watch native heap, graphics memory, and PSS. Avoid MTP plus clone until it is fixed in the version we use. Close engines when idle. Set a hard memory budget.

### 4.3 NPU can regress between patch versions

On a Tensor G3 phone, LiteRT-LM 0.20.0 and 0.20.1 decoded at about 0.15 tokens/s. Version 0.19.1 did about 11 tokens/s. The NPU power-cycled on every decode step. The report is not a Pixel 10 report, but it shows the risk: an NPU path can pass a smoke test and fail a sustained test.

Another report showed the NPU executor failing to open weights stored in a `TFLiteWeights` section. The CPU and GPU paths could read the same file.

**Guardrail:** pin LiteRT-LM. Benchmark prefill and decode before and after every upgrade. Test the exact model file, not only the model family. Keep CPU and GPU fallbacks.

### 4.4 Model conversion is not a one-click step

Public reports show:

- a Gemma 3n export that loaded but produced only `<pad>` tokens;
- a custom Gemma 4 export that was larger and missing modalities compared with the official prebuilt;
- AOT tools that accepted only TFLite, not `.litertlm`;
- NPU conversion failing with QNN context errors and unresolved custom ops.

The official prebuilt models are the reliable path. Self-conversion is a project with its own test plan.

**Guardrail:** use official `.litertlm` files first. If we need a fine-tune, budget engineering time for export, parity tests, quantization, and on-device validation.

### 4.5 Version churn is real

Maven has 0.20.1. GitHub has 0.20.2. The patch is for source builds and Apple Metal. Android apps still resolve 0.20.1. A team that reads the GitHub release may think it is on the Maven version when it is not.

**Guardrail:** pin the Maven version. Read the release notes. Do not mix a source build with a Maven runtime.

## 5. ML Kit GenAI and AICore pain points

### 5.1 “Supported” is not simple

ML Kit GenAI depends on AICore, the device, the AICore version, and a feature ID. Public reports include:

- `FEATURE_NOT_FOUND` for feature 636 on a Pixel 8 Pro;
- a beta that requested feature 648, which no shipping AICore provided, while beta 2 worked on the same Pixel 10;
- a Lenovo tablet that failed to fetch its AICore manifest and returned `FEATURE_NOT_FOUND` for every feature.

Google’s device table can change between updates. The table is not a stable API.

**Guardrail:** call `checkStatus()` at runtime. Do not infer support from the phone name, the Android version, or a blog post. Keep a local rule or MediaPipe fallback. Treat the model as something that may be missing.

### 5.2 There is no emulator path

A Stack Overflow answer is blunt: after trying Pixel 8 Pro and Pixel 9 Pro emulators with APIs 34, 35, and 36, the developer found no way to run Gemini Nano / AICore on an emulator. They bought a physical Pixel 8a.

Google’s device support list is a list of physical devices. It does not offer an emulator workflow for AICore.

**Guardrail:** budget physical devices. Put the GenAI call behind an interface so unit tests can use a fake. Use a device farm for release checks.

### 5.3 Foreground-only and quota limits

Google’s docs say most GenAI APIs are for foreground, user-facing work. Calls from the background, including a foreground service with no visible UI, may be blocked with `BACKGROUND_USE_BLOCKED`.

One developer measured a rolling per-app quota: after about 36–41 rapid Prompt API calls, every request failed with `BUSY` for a while. The exact limit is not published. The AICore Developer Preview app can bypass quota for testing, but that is not a production path.

**Guardrail:** do not use AICore for background decisions. Rate-limit. Handle `BUSY` with a queue or fallback. Test the quota behavior on the target device.

### 5.4 Model download and storage are product states

One Pixel 10 report showed the Prompt API stuck in “Downloading” after a low-storage error. `checkStatus()` kept reporting Downloading, so the app could not cleanly retry.

The first use may need a network connection. The APK can bundle 0 MB of model weights, but the model still has to arrive.

**Guardrail:** check free storage before download. Show Downloadable, Downloading, Available, and Failed states. Give the user a retry path. Do not block the first screen on a model download.

### 5.5 Alpha APIs break

ML Kit Decisions is alpha. Google says it has no SLA and no deprecation policy, and that changes may break backward compatibility. The Prompt API had a source-breaking change when it moved to GA.

**Guardrail:** pin the version. Wrap the SDK. Run a canary build. Do not put an alpha API on the only decision path.

### 5.6 The Decisions API has narrow shape

The alpha supports text and images, 2–26 choices, Boolean questions, and 2–10 score levels. It is foreground-only. It can ask several questions about one state, but independent states need separate calls. It has no batch API for independent states.

**Guardrail:** design around one state per call. Validate option counts and labels. Keep a MediaPipe Decision Maker path for offline, background, or unsupported devices.

## 6. Pixel 10 pain points

### 6.1 About 3 GB of RAM is reserved for AI

Android Authority reported that the base Pixel 10 reserves about 3 GB of its 12 GB for AICore and the Tensor TPU. Other outlets reported 3.4–3.5 GB. That leaves about 8.5–9 GB for apps and games.

This is a report, not an official Google spec. It still changes the design math. A 2.58 GB Gemma 4 E2B model plus the app, the KV cache, and the Android runtime is a large share of the usable memory.

**Guardrail:** target the base 12 GB phone. Do not assume 12 GB is all ours. Prefer the 270M or 440M decision model for a always-warm path. Unload the large model when not in use.

### 6.2 Heat and throttling are real

A stress test measured the Pixel 10 at 46.1°C, hotter than the previous model. Another review found the phone lost less than 20% of its speed to thermal throttling, which is better than some rivals but still a loss. Reviews disagree on how much this matters in daily use.

**Guardrail:** test a 20–30 minute session, not one prompt. Measure tokens per second over time, surface temperature, and battery. Put a cool-down or smaller model path in the design.

### 6.3 Battery life is mixed

Reviews report mixed battery results. Some light tasks improved; heavy CPU tasks and camera use were worse than the previous model. On-device AI is not free.

**Guardrail:** measure the battery cost of a warm model and of repeated decisions. Do not keep a 3.65 GB model resident all day without a reason.

### 6.4 The NPU is not a general speed button

The official LiteRT-LM NPU table lists Gemma3-1B for Tensor G5 and Gemma4-E2B for Tensor G6. The Pixel 10 has Tensor G5. There is no official Pixel 10 benchmark for Gemma 4 E2B on the NPU.

Independent Geekbench AI results show the base 12 GB Pixel 10 losing to phones with more RAM. That is a benchmark, not an app result, but it shows memory matters.

**Guardrail:** start on CPU or GPU. Treat NPU as an experiment with a model that Google lists for G5. Measure before we promise it.

### 6.5 Android and AICore versions move under the app

The Pixel 10 launched with Android 16. Android 17 is current. AICore updates independently through Google system services. The Gemini Nano generation can change with the device, the OS, and the AICore build.

**Guardrail:** query the runtime. Do not hard-code a model version or a feature ID. Log the AICore version with every failure report.

## 7. Cross-cutting pain points

### 7.1 Docs lag the artifacts

- MediaPipe 1.4.0 is on GitHub; Maven has 1.3.0.
- LiteRT 2.4.2 is on Maven; the Android guide table shows 2.4.1.
- LiteRT-LM 0.20.2 is on GitHub; Maven has 0.20.1.
- ML Kit feature IDs and device tables change between pages.

**Guardrail:** check Maven metadata and release notes. Pin. Put the resolved version in the build log.

### 7.2 Vendor benchmarks are not our benchmark

Google’s speed and energy claims for ML Kit Decisions are vendor claims. There is no independent Pixel 10 measurement for Decision Maker or Gemma 4 E2B. The official LiteRT-LM NPU table is a support table, not a performance table.

**Guardrail:** build a small, repeatable benchmark. Use our model, our prompt, our phone, and our release build.

### 7.3 Background work is restricted

AICore blocks most GenAI calls in the background. Android also limits background execution. A decision that “runs anywhere” may fail when the screen is off.

**Guardrail:** make the decision path foreground-first. If we need background work, use a local model or a scheduled job with a clear fallback.

### 7.4 Model licenses are not all the same

“Open weights” does not always mean “open source” or “free for commercial use.” The licenses differ by model and by family.

**Guardrail:** check the license before we ship. Put the license and attribution in the app.

## 8. What to test before we build

| Test | What it catches | Pass condition |
|---|---|---|
| Minified release build | R8/JNI crashes | 100 runs, no native crash |
| 100-turn soak | Memory growth | Stable PSS and native heap; no OOM |
| 30-minute thermal run | Throttling and heat | Known tokens/s curve; no shutdown |
| GPU and CPU on 3 devices | Delegate fragmentation | Graceful fallback on every device |
| 16 KB APK check | Play rejection | Every `.so` aligned |
| AICore unavailable | Device and feature gaps | Clear fallback, no crash |
| AICore quota burst | `BUSY` handling | Queue or fallback works |
| Low-storage download | Stuck download | Retry and error state work |
| 200 labeled decisions | Accuracy and calibration | Meets our threshold, not a vendor claim |

## 9. Evidence links

These links support the reports above. A GitHub issue is one team’s report, not a controlled study. A vendor page is a specification or a claim, not an independent test.

### MediaPipe

- [MediaPipe #5954: Selfie Segmentation slow inference, GPU not working](https://github.com/google-ai-edge/mediapipe/issues/5954) — 2025-04-24.
- [MediaPipe #5987: GPU batch mismatch on selfie multiclass](https://github.com/google-ai-edge/mediapipe/issues/5987) — 2025-05-29.
- [MediaPipe #6110: R8 release build crash in `libllm_inference_engine_jni.so`](https://github.com/google-ai-edge/mediapipe/issues/6110) — 2025-10-03.
- [MediaPipe #6289: SIGSEGV on first generate, Pixel 6 Pro, `tasks-genai` 0.10.35](https://github.com/google-ai-edge/mediapipe/issues/6289) — 2026-05-05.
- [MediaPipe #6248: SIGSEGV on Exynos from a Qualcomm-only OpenCL symbol](https://github.com/google-ai-edge/mediapipe/issues/6248) — 2026-03-04.
- [MediaPipe #5740: `close()` does not stop a large model promptly](https://github.com/google-ai-edge/mediapipe/issues/5740) — 2024-11-19.
- [MediaPipe #6028: Android 16 KB alignment warning](https://github.com/google-ai-edge/mediapipe/issues/6028) — 2025-07-01.
- [MediaPipe #6101: 16 KB support added in 0.10.26.1 and 0.10.29](https://github.com/google-ai-edge/mediapipe/issues/6101) — 2025-09-25.
- [MediaPipe #5588: misleading legacy Maven version 0.20230731](https://github.com/google-ai-edge/mediapipe/issues/5588) — 2024-08-27.
- [MediaPipe #6384: Decision Maker web model URL 404 and token-limit mismatch](https://github.com/google-ai-edge/mediapipe/issues/6384) — 2026-10-19.
- [MediaPipe #6383: web CPU delegate fails for EmbeddingGemma 2](https://github.com/google-ai-edge/mediapipe/issues/6383) — 2026-10-19.
- [MediaPipe #6398: web `normalizePrior` is ignored](https://github.com/google-ai-edge/mediapipe/issues/6398) — 2026-11-06.
- [Independent browser test of Decision Maker](https://madewithjev.com/builds/mediapipe-decision-maker-test) — 2026-10-12. Small sample; not Android.
- [Decision Maker Android guide: load a fitted head, no export](https://developers.google.com/edge/mediapipe/solutions/decision/decision_maker/android).
- [Decision Maker overview: head limits, four spans, supported models](https://developers.google.com/edge/mediapipe/solutions/decision/decision_maker).

### LiteRT

- [LiteRT migration guide: GPU with `Interpreter` is V1-only](https://developers.google.com/edge/litert/migration).
- [LiteRT #6972: `GpuDelegateFactory$Options` missing after mixing packages](https://github.com/google-ai-edge/LiteRT/issues/6972) — 2026-04-18.
- [LiteRT #8620: GPU attention model hard-crashes and reboots a Pixel 8a](https://github.com/google-ai-edge/LiteRT/issues/8620) — 2026-07-10.
- [LiteRT #7238: GPU delegate hangs after the first frame on Adreno 650](https://github.com/google-ai-edge/LiteRT/issues/7238) — 2026-05-05.
- [LiteRT #8459: OpenCL kernel build failure on Pixel 5](https://github.com/google-ai-edge/LiteRT/issues/8459) — 2026-07-02.
- [TensorFlow #101991: LiteRT Support 1.4.0 4 KB native library fails Play’s 16 KB rule](https://github.com/tensorflow/tensorflow/issues/101991) — 2025-10-09.
- [LiteRT #57: GPU delegate source build fails on macOS](https://github.com/google-ai-edge/LiteRT/issues/57) — 2024-11-27.
- [LiteRT #164: CMake GPU build needs Android API 26](https://github.com/google-ai-edge/LiteRT/issues/164) — 2024-11-28.
- [LiteRT #149: NNAPI falls back to CPU on a Snapdragon tablet](https://github.com/google-ai-edge/LiteRT/issues/149) — 2024-11-28.
- [LiteRT #2395: GPU accelerator fails to register](https://github.com/google-ai-edge/LiteRT/issues/2395) — 2025-06-04.

### LiteRT-LM

- [LiteRT-LM #4315: GPU load freezes the UI for about 580 ms](https://github.com/google-ai-edge/LiteRT-LM/issues/4315) — 2026-10-30.
- [LiteRT-LM #4567: memory growth across conversation close/create](https://github.com/google-ai-edge/LiteRT-LM/issues/4567) — 2026-11-12.
- [LiteRT-LM #4641: about 30 MB per request with MTP plus clone](https://github.com/google-ai-edge/LiteRT-LM/issues/4641) — 2026-11-17.
- [LiteRT-LM #2699: OpenCL conversation memory grows about 110 MB per turn](https://github.com/google-ai-edge/LiteRT-LM/issues/2699) — 2026-06-30.
- [LiteRT-LM #3862: about 2 GB of graphics memory retained after engine delete](https://github.com/google-ai-edge/LiteRT-LM/issues/3862) — 2026-10-06.
- [LiteRT-LM #4961: Tensor G3 NPU decode drops from about 11 to 0.15 tokens/s](https://github.com/google-ai-edge/LiteRT-LM/issues/4961) — 2026-12-05.
- [LiteRT-LM #4860: NPU cannot open weights in a `TFLiteWeights` section](https://github.com/google-ai-edge/LiteRT-LM/issues/4860) — 2026-12-01.
- [LiteRT-LM #2114: GPU init fails on Exynos with no CPU fallback](https://github.com/google-ai-edge/LiteRT-LM/issues/2114) — 2026-04-29.
- [LiteRT-LM #994: Gemma 3n export produces only `<pad>` tokens](https://github.com/google-ai-edge/litert-torch/issues/994) — 2026-04-03.
- [LiteRT-LM #998: custom Gemma 4 export is larger and missing modalities](https://github.com/google-ai-edge/litert-torch/issues/998) — 2026-04-13.
- [LiteRT #7005: AOT tool accepts TFLite but not `.litertlm`](https://github.com/google-ai-edge/LiteRT/issues/7005) — 2026-04-22.

### ML Kit GenAI and AICore

- [ML Kit GenAI overview: device support and background limits](https://developers.google.com/ml-kit/genai).
- [ML Kit Decisions: alpha, Gemini Nano 4, foreground, first-use download](https://developers.google.com/ml-kit/genai/decision/android).
- [ML Kit known issues: AICore and GenAI failures](https://developers.google.com/ml-kit/known-issues).
- [googlesamples/mlkit #1061: beta 3 requests feature 648, no shipping AICore serves it](https://github.com/googlesamples/mlkit/issues/1061) — 2026-07-16.
- [googlesamples/mlkit #985: feature 636 not available on Pixel 8 Pro](https://github.com/googlesamples/mlkit/issues/985) — 2025-11-07.
- [googlesamples/mlkit #1081: Lenovo tablet returns `FEATURE_NOT_FOUND` for every feature](https://github.com/googlesamples/mlkit/issues/1081) — 2026-10-19.
- [googlesamples/mlkit #1070: about 36–41 rapid calls then `BUSY`](https://github.com/googlesamples/mlkit/issues/1070) — 2026-08-09.
- [googlesamples/mlkit #1080: download stuck after low-storage error on Pixel 10](https://github.com/googlesamples/mlkit/issues/1080) — 2026-10-12.
- [Stack Overflow: no Android emulator supports AICore for Gemini Nano](https://stackoverflow.com/questions/79540811/which-android-emulator-supports-android-aicore-for-gemini-nano) — 2025-03-28.
- [Android Developers blog: Decisions alpha constraints](https://developer.android.com/blog/posts/fast-calibrated-on-device-decisions-ml-kit-decisions-api) — 2026-12-08.
- [ML Kit release notes: Prompt API GA and source-breaking changes](https://developers.google.com/ml-kit/release-notes) — 2026-12-08.

### Pixel 10 and packaging

- [Android Authority: Pixel 10 reserves about 3 GB of RAM for AI](https://www.androidauthority.com/pixel-10-ai-ram-use-3591327) — 2025-08-27.
- [Android Police: about 3.5 GB reserved, effective 8.5 GB](https://www.androidpolice.com/google-pixel-10-3-5-gb-ai-only-ram-partition) — 2025-08-28.
- [Android Authority: Tensor G5 stress test reaches 46.1°C](https://www.androidauthority.com/google-tensor-g5-benchmarks-3590355) — 2025-08-27.
- [Ars Technica: Pixel 10 loses less than 20% of speed to thermal throttling](https://arstechnica.com/gadgets/2025/08/google-pixel-10-series-review-dont-call-it-an-android) — 2025-08-29.
- [Android Authority: Pixel 10 battery life is mixed](https://www.androidauthority.com/pixel-10-battery-life-tested-3596994) — 2025-09-21.
- [Android Central: Tensor G5 Geekbench AI results are memory-limited](https://www.androidcentral.com/phones/google-pixel/google-tensor-g5) — 2025-09-03.
- [Android Developers: support 16 KB page sizes](https://developer.android.com/guide/practices/page-sizes).
- [LiteRT-LM NPU support table](https://ai.google.dev/edge/litert/next/npu).

## 10. Bottom line

The common failures are not “the model is bad.” They are integration failures:

- a delegate works on one GPU and not another;
- a native library crashes only in release;
- memory grows only after many turns;
- an NPU path regresses in a patch;
- a system API is missing on a phone that looks supported;
- a model asset or doc link is stale;
- the base phone has less free RAM than the spec suggests.

We should design for these from the start. Keep a fallback. Pin versions. Measure on the phone. Test the release build. Run the long session.
