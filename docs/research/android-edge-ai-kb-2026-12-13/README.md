# Android Edge AI Knowledge Base

**Version:** 0.1  
**As of:** 2026-12-13  
**Scope:** Android, Google AI Edge, MediaPipe, LiteRT, LiteRT-LM, GGUF/llama.cpp, Pixel 10, on-device decisions, and the wider industry.

**Status:** Verified foundation. This is not a benchmark report and not a product decision by itself.

**Files:**

- `README.md` — the map, the main conclusions, and the recommended defaults.
- `ONTOLOGY.md` — the detailed research network: nodes, links, and capabilities.
- `ASSISTANT.md` — the Hexcore voice session and activity fallback, the role and Settings path, the AVD evidence, and the open Pixel 10 checks.
- `../google-assistant-surface-2026-12-14.md` — the evidence-graded Google assistant surface and the hackathon map.
- `VERSIONS.md` — exact libraries, versions, models, and resources.
- `SOURCES.md` — the evidence register with source IDs and dates.
- `VERIFICATION.md` — the critical review: conflicts, unknowns, harmful-content limits, and update rules.
- `PAIN_POINTS.md` — documented failures other teams hit, with links and guardrails.
- `TOPOLOGY.md` — library layers, sequential and concurrent patterns, and the phone-plus-PC design.
- `GGUF.md` — the GGUF container, llama.cpp on Android, quantization, memory, security, and the Lattice Edge GGUF lane.
- `GLOSSARY.md` — short definitions of the technical terms.
- `ontology.json` — the source of truth for the node and edge catalogs; the tables in `ONTOLOGY.md` are generated from it by `scripts/build_ontology.py`.

## 1. What this base answers

This base answers six questions:

1. What are the current layers of on-device AI on Android?
2. What is the real operational state of MediaPipe today?
3. What is LiteRT, and how does LiteRT-LM relate to it?
4. What can a Pixel 10 actually run, and where are the limits?
5. Which Google libraries and industry solutions should a new project consider?
6. Where does GGUF/llama.cpp fit, and what does it not do?

It does not claim that a model is fast on a Pixel 10 unless a Pixel 10 measurement exists. It does not treat vendor benchmarks as independent results.

## 2. Executive summary

- **Google’s stack has three layers.** Android AICore and Gemini Nano provide a system model. LiteRT and LiteRT-LM provide a custom model runtime. MediaPipe provides ready-made task APIs on top of LiteRT.
- **MediaPipe is not dead.** It is split. Vision, text, audio, retrieval, and decision tasks are active at version 1.3.0. The LLM Inference API is maintenance-only. Image Generator, Function Calling, and the RAG SDK are legacy or deprecated.
- **MediaPipe Decision Maker is the exception.** It is active, current, and directly relevant to structured agent decisions. It runs one forward pass, returns calibrated probabilities, and supports typed choice, boolean, and score questions.
- **LiteRT is now the main custom runtime.** The current Maven release is 2.4.2. The `CompiledModel` API is the recommended path. The older `Interpreter` API remains for compatibility.
- **LiteRT-LM is the LLM layer.** It is production-ready for Kotlin on Android. The current Maven release is 0.20.1. GitHub has a 0.20.2 patch that is not yet on Maven.
- **GGUF is a separate runtime lane.** GGUF is the GGML/llama.cpp model container, not a LiteRT format. llama.cpp v1.0.0 is current and MIT-licensed. On Android it is a CPU-first path, with GPU and NPU backends that are device-specific and uneven. Lattice Edge already has a CPU-only GGUF engine; it is a text fallback, not a tool-capable agent engine.
- **There are now two Google decision paths.** MediaPipe Decision Maker uses an app-bundled `.litertlm` model and runs fully in the app. ML Kit GenAI Decisions uses Gemini Nano through AICore and is alpha. They have different privacy, device, and lifecycle rules.
- **Pixel 10 is capable, but its NPU path is narrow.** It has 12 GB RAM and Tensor G5. The official LiteRT-LM NPU table lists Gemma3-1B for Tensor G5, and Gemma4-E2B for Tensor G6. Do not assume Gemma 4 E2B runs on the Pixel 10 NPU.
- **Android 17 is current.** Pixel 10 launched with Android 16. The actual OS level on a given phone must be checked at runtime.
- **No official Pixel 10 benchmark was found** for the decision model, Gemma 4 E2B, or LiteRT-LM. All latency and memory numbers in the base are vendor data from other devices or must be measured locally.
- **The strongest default for a stable, offline decision layer is MediaPipe Decision Maker 1.3.0 with EmbeddingGemma 2.** The strongest alpha alternative is ML Kit Decisions. The strongest open-ended local model path is LiteRT-LM with Gemma 4 E2B.

## 3. The three layers

| Layer | What it gives you | Who controls the model | Main constraint | Best for |
|---|---|---|---|---|
| **Android system model** | Gemini Nano through AICore and ML Kit GenAI | Google and the device | Device support, AICore version, foreground rules, quotas | Fast system-level generation and decisions with no app model download |
| **Custom runtime** | LiteRT, LiteRT-LM, custom models | The app | Model conversion, memory, NPU compatibility | App-bundled models, offline privacy, full control |
| **Task API** | MediaPipe Tasks, including Decision Maker | The app, through a model file | Task-specific inputs and model choices | Ready-made vision, audio, text, retrieval, and decision tasks |

The official Android guidance is consistent with this split:

- Use **Gemini Nano through ML Kit** for common generative tasks on supported devices.
- Use **LiteRT** for custom models and fine-tuned models.
- Use **MediaPipe** for real-time perception tasks.

Android also exposes **AppFunctions**, Remote MCP, and Computer Control for system-level agents. These are separate from in-app inference. They matter if a future companion must act across apps, not just inside one app.

## 4. Decision paths on Pixel 10

| Path | Model | Runtime | Status | Offline | Background | Best use |
|---|---|---|---|---|---|---|
| **MediaPipe Decision Maker** | EmbeddingGemma 2 270M/440M/740M; Gemma 4 E2B/E4B; Laya; GLiNER2.5 | MediaPipe `tasks-decision` 1.3.0 | Active | Yes | Yes, app-controlled | Stable app-bundled decisions, abstention, calibration |
| **ML Kit GenAI Decisions** | Gemini Nano 4 through AICore | ML Kit `genai-decision:1.0.0-alpha1` | Alpha | Yes after model download | No, foreground only | Fast system-model decisions when the device is supported |
| **LiteRT-LM** | Gemma 4 E2B/E4B, Gemma3-1B, others | LiteRT-LM 0.20.1 | Production-ready | Yes | Yes, app-controlled | Open-ended generation, reasoning, tool use |
| **MediaPipe LLM Inference** | Gemma-3, Gemma-3n | `tasks-genai` 0.10.35 | Maintenance-only | Yes | Yes | Existing apps only; do not start new work |
| **Cloud model** | Gemini or other | Network | Varies | No | Varies | Tasks beyond the device, or hybrid fallback |

### Why MediaPipe Decision Maker matters

It is a **zero-decoding** decision engine. It does not generate text and then parse it. It scores the options in one forward pass.

It supports:

- `ChoiceQuestion` — pick one of K options.
- `BooleanQuestion` — test one condition.
- `ScoreQuestion` — rate an ordered rubric.

It returns:

- the winning key or boolean value;
- a probability for each option;
- a confidence value;
- an expected score for rubrics.

The Android default is `maxNumTokens = 4096`; the quickstart uses 512. Long inputs are split into overlapping 512-token spans up to 2,048 tokens. Put key facts first; the first span carries more weight.

It also supports **fitted heads**. A small `.head` file is trained from labeled examples once, then loaded on the device. This is important for calibration. Android can load a head but cannot export one. Export is available in Python, Web, and Flutter.

The official best-practices page recommends a three-way abstention pattern with the keys `supported`, `contradicted`, and `insufficient`. That pattern is useful for agent handoffs.

### Why ML Kit Decisions matters

ML Kit Decisions is a newer API. It uses Gemini Nano 4 through AICore. It supports:

- 2 to 26 choice options;
- Boolean questions with a threshold;
- 2 to 10 score levels;
- multiple questions about the same state in one request;
- text, images, or both.

It returns calibrated probabilities and confidence. It does not require the app to ship a model. It is also **alpha**, has no SLA, and is **foreground-only**. AICore can block background calls, including from a foreground service with no visible UI.

That makes it a strong prototype path and a weak production dependency without a fallback. The Prompt API context is typically 4,000 tokens; query `getTokenLimit()` because the limit varies by device. ML Kit also has an Agent API (`genai-agent:1.0.0-alpha2`) for multi-step tool loops; it is separate from Decisions.

### Operational constraints

| Path | Model cost | Load behavior | Background | Calibration |
|---|---|---|---|---|
| MediaPipe Decision Maker | 165 MB–3.65 GB (model-dependent) | Loads on first use; keep warm for repeated calls | App-controlled | Fitted heads or auto temperature |
| ML Kit Decisions | System model | Managed by AICore | Foreground only | Built in |
| LiteRT-LM | 2.58 GB+ | Loads on first use; memory-heavy | App-controlled | Not guaranteed |

These constraints matter more than raw model quality for a companion that must answer quickly and stay private.

## 5. Current state of MediaPipe

### Active

MediaPipe currently advertises 22 tasks across five families. The active Maven line is 1.3.0:

- `tasks-vision:1.3.0`
- `tasks-text:1.3.0`
- `tasks-audio:1.3.0`
- `tasks-retrieval:1.3.0`
- `tasks-decision:1.3.0`
- `tasks-core:1.3.0`

All were published on 2026-12-03. The Android minimum is now API 28.

The active task families are:

- vision: face, hand, pose, gesture, object, image, segmentation;
- text: classification, language detection, embedding, proofreading, summarization;
- audio: classification, transcription, text-to-speech;
- retrieval: semantic retriever, universal embedder;
- decision: choice, boolean, score.

### Maintenance-only

- **MediaPipe LLM Inference** (`tasks-genai:0.10.35`, 2026-04-27).

Google explicitly says it is in maintenance-only mode and recommends LiteRT-LM for new Android work. There is no published removal date.

### Deprecated or legacy

- Image Generator (`tasks-vision-image-generator:0.10.26.1`).
- Function Calling SDK (`localagents-fc:0.1.0`).
- RAG SDK.
- MediaPipe Legacy Solutions ended in 2023.

### Version trap

GitHub has a **MediaPipe 1.4.0** source release dated 2026-12-11. Google Maven still lists **1.3.0** as the latest published Android version. Use 1.3.0 for Android dependencies. Do not assume a GitHub tag is a Maven release.

## 6. Current state of LiteRT

### LiteRT

LiteRT is the renamed TensorFlow Lite runtime. It is Google’s on-device runtime for custom models.

Current state:

- **2.4.2** on Google Maven (2026-12-10).
- **2.4.2** GitHub release (2026-12-11).
- The official Android guide still shows 2.4.1 because its table lags the release.
- The `CompiledModel` API is the recommended path.
- The `Interpreter` API remains for compatibility. The 1.x line is 1.4.2.
- Google uses “LiteRT Next” for the newer `CompiledModel` docs path; it is not a separate Maven artifact in the sources checked.
- The PyTorch converter is now **LiteRT Torch** (formerly AI Edge Torch).

Key artifacts:

```kotlin
implementation("com.google.ai.edge.litert:litert:2.4.2")
implementation("com.google.ai.edge.litert:litert-gpu:2.4.2")
implementation("com.google.ai.edge.litert:litert-support:2.4.2")
```

### LiteRT-LM

LiteRT-LM is the production-ready LLM orchestration layer on LiteRT. It handles model loading, conversations, streaming, multimodal input, embeddings, and tool use with constrained decoding.

Current state:

- **0.20.1** on Google Maven (2026-12-03).
- **0.20.2** on GitHub (2026-12-09). This is a patch for source builds and Apple Metal; Maven still resolves 0.20.1.

Artifact:

```kotlin
implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
```

Supported Android path:

- Kotlin API is stable.
- C++ and Python are stable.
- Swift and JavaScript are early preview.
- Flutter is community-supported.

`.litertlm` is a single container for the model, tokenizer, weights, and metadata. It replaces the older `.task` format for many models.

### Acceleration

| Backend | Android | Notes |
|---|---|---|
| CPU | Yes | XNNPACK; broad compatibility; slower for large LLMs |
| GPU | Yes | OpenCL/ML Drift; model-dependent |
| Google Tensor NPU | Yes, beta | Tensor G5/G6; AOT only; no on-device JIT; model must match the SoC |
| Qualcomm NPU | Yes | QAIRT/QNN; device-specific context binaries |
| MediaTek NPU | Yes | NeuroPilot; Dimensity targets |
| Samsung Exynos NPU | Yes | LiteRT path |
| Intel NPU | Desktop | OpenVINO |
| GGUF / llama.cpp | Yes, separate runtime | CPU first. OpenCL is Adreno-first; Vulkan and Hexagon are device-specific. Not a LiteRT backend. |

The Google Tensor SDK is beta. It supports Tensor G5 and G6. The official LiteRT-LM NPU table lists Gemma3-1B for Tensor G5 and Gemma4-E2B for Tensor G6. That is a model-specific support table, not a general promise.

### GGUF and llama.cpp

GGUF is the model container for GGML-based executors. It is not the same format as `.litertlm`, and LiteRT/LiteRT-LM do not load it natively. The main runtime is llama.cpp, which is MIT-licensed and has Android CPU, Vulkan, OpenCL, and Qualcomm Hexagon paths in different states.

- **Confirmed:** GGUF v3 is the current format; it supports `mmap`, metadata, and aligned tensors. [S41]
- **Confirmed:** llama.cpp v1.0.0 was released on 2026-11-13; the newest build seen on 2026-12-13 was `b13104`. [S46] [S47]
- **Confirmed:** the official Android build is `arm64-v8a`, with `GGML_NATIVE=OFF`, `GGML_OPENMP=OFF`, and optional KleidiAI. [S42]
- **Confirmed:** llama.cpp is MIT-licensed; model weights have separate licenses. [S49]
- **Unverified:** real Pixel 10 tokens/s, peak memory, and thermal behavior for a 3B to 4B GGUF model.
- **Unverified:** whether Vulkan or OpenCL works well on Tensor G5. The OpenCL docs list Adreno devices, not Tensor. [S48]

Lattice Edge's existing engine is the integration anchor. It uses one model and one context, CPU only, up to an 8,192-token window, and a mutex. It is last in the local chain and gets no tools. The full analysis is in `GGUF.md`.

## 7. Pixel 10 facts

| Fact | Value | Status |
|---|---|---|
| RAM | 12 GB | Confirmed |
| Storage | 128 GB or 256 GB | Confirmed |
| Chip | Google Tensor G5 + Titan M2 | Confirmed |
| CPU claim | Up to 34% faster on average | Vendor claim, no baseline |
| TPU claim | Up to 60% more powerful | Vendor claim, no TOPS |
| GPU / NPU TOPS | Not published by Google | Unknown |
| Launch OS | Android 16 | Confirmed |
| Current OS family | Android 17 | Confirmed as platform release; check the phone |
| Gemini Nano | Nano 4 on Pixel 10 per current ML Kit table | Confirmed, but version can vary |
| On-device model support | Nano 4, Prompt API, Decisions alpha, Agent alpha, image/text tasks | Confirmed |
| Background AICore | Most GenAI APIs are foreground-only | Confirmed |

The Pixel 10 is a strong device for this stack because it has 12 GB RAM and a current Tensor chip. It is not a generic “NPU runs everything” device. Model support is narrow and must be checked per model and per SoC.

## 8. Industry position

| Stack | Owner | Strength | Weakness | Android fit |
|---|---|---|---|---|
| **Google AI Edge** | Google | Integrated model, runtime, tasks, Pixel hardware | Version churn; NPU fragmentation; docs lag | Best native fit |
| **Apple Foundation Models** | Apple | Deep OS integration; guided generation; private cloud | Apple platforms only | Not applicable to Android |
| **Qualcomm QAIRT/QNN** | Qualcomm | Strong Snapdragon NPU access; production tooling | Vendor-specific; not open | Strong on Snapdragon |
| **MediaTek NeuroPilot** | MediaTek | Dimensity NPU access; LiteRT integration | Thin public docs; access-gated | Strong on Dimensity |
| **ONNX Runtime Mobile** | Microsoft/community | Broad model coverage; QNN execution provider | GenAI path is preview; NNAPI is deprecated | Niche, Snapdragon-heavy |
| **ExecuTorch** | PyTorch | Native PyTorch path; Android bindings; NPU backends | Backend maturity varies | Strong for PyTorch teams |
| **llama.cpp** | Community | Broad GGUF support; fast prototyping; CPU/GPU | Experimental NPU; not a vendor SDK | Good for local prototypes |

Google’s main advantage is the full vertical stack: AICore for system models, LiteRT for custom models, MediaPipe for tasks, and Pixel hardware for a reference device. The main weakness is that the stack changes quickly and the documentation does not always match the published artifacts.

## 9. Pain points others hit

The full evidence is in `PAIN_POINTS.md`. The short list:

- **GPU delegates are not uniform.** MediaPipe and LiteRT models can crash, hang, or fall back to slow CPU on one phone and work on another.
- **The legacy MediaPipe LLM path is crash-prone.** Release builds with R8, vendor GPUs, and model close have native crash reports. Use LiteRT-LM for new work.
- **Long LiteRT-LM sessions can leak memory.** Reports show growth per turn, especially with OpenCL, MTP, and conversation cloning. The base Pixel 10 has less free RAM than the spec suggests.
- **NPU paths can regress in a patch.** One Tensor G3 report showed decode falling from about 11 to 0.15 tokens/s after an upgrade.
- **ML Kit GenAI is not easy to test.** AICore did not run on the emulators one developer tried. A physical supported device is required.
- **AICore is foreground-first and quota-limited.** Background calls can be blocked. Rapid calls can return `BUSY`.
- **Feature availability is fragile.** Device tables, AICore builds, and internal feature IDs change. A phone that looks supported can return `FEATURE_NOT_FOUND`.
- **16 KB page size still bites.** Older MediaPipe and LiteRT native libraries failed Play’s rule. Check the final APK.
- **Decision Maker is young.** Early web reports show broken model URLs and version-specific token limits. Android can load a fitted head but cannot export one.
- **Docs lag the artifacts.** GitHub tags, Maven versions, and device tables often disagree. Pin and verify.

The pattern is integration failure, not model failure. The model can be good and still fail on a delegate, a driver, a memory budget, or a quota.

## 10. Library topology and orchestration

Google gives strong parts, but no conductor. The app must own the orchestrator.

- **MediaPipe Tasks** is composed in app code. Each task has its own model, delegate, and lifecycle. Use **MediaPipe Framework** only when a custom multi-stream graph is required.
- **LiteRT** runs one compiled model. Keep one single-thread owner per model. Do not share one model across parallel workers.
- **LiteRT-LM** runs one engine with shared weights. Multiple conversations can exist, but decode must be serialized per engine. Use separate processes for true parallel generation.
- **ML Kit GenAI** is a system service. It is foreground-first, quota-limited, and Android-only. It cannot be the PC path.
- **One accelerator lane.** A phone has one GPU and one NPU. Run one GPU or NPU job at a time unless a vendor documents safe sharing.
- **Phone first.** The phone owns capture, fast perception, fast decisions, and action. The PC owns heavy generation, large embeddings, batch work, and model operations.
- **Local fallback.** The phone must work when the PC is offline, slow, or gone.
- **Bounded queues.** Camera frames are latest-wins. Decisions, generations, and PC jobs have fixed limits.

The full design, diagrams, scheduler rules, request contract, and test checklist are in `TOPOLOGY.md`.

## 11. Recommended defaults for our projects

1. **For a stable app-bundled decision layer:** use MediaPipe Decision Maker 1.3.0 with EmbeddingGemma 2. Start with the 270M text model for speed, then test 740M if quality needs it.
2. **For a system-model prototype:** test ML Kit Decisions 1.0.0-alpha1 on the Pixel 10. Keep MediaPipe Decision Maker as the fallback. Do not make the alpha API the only path.
3. **For open-ended generation:** use LiteRT-LM 0.20.1 with Gemma 4 E2B. Use CPU or GPU first. Treat NPU as an experiment.
4. **For custom non-LLM models:** use LiteRT 2.4.2 with `CompiledModel`.
5. **For vision, audio, or text tasks:** use MediaPipe Tasks 1.3.0.
6. **For new LLM work:** do not use MediaPipe LLM Inference or `tasks-genai`.
7. **For a model that is only available as GGUF:** use llama.cpp on the CPU first, with a Q4_K_M or Q5_K_M file that fits the memory budget. Keep it as a fallback, not the main agent engine. Measure before adding a GPU backend.
8. **Pin versions.** Do not use `latest.release` in a project that must be reproducible.
9. **Prefer Maven metadata over GitHub tags.** A tag is not a published artifact.
10. **Measure on the Pixel 10.** Do not copy vendor benchmark numbers from other phones.

## 12. Confidence and limits

This base uses five labels:

- **Confirmed** — stated by an official Google page, Maven metadata, or official release note.
- **Likely** — supported by multiple official signals, but not stated in one place.
- **Unverified** — not checked, or only from a secondary source.
- **Conflict** — official sources disagree.
- **Deprecated / maintenance** — explicit official status.

The most important unknowns are:

- real Pixel 10 latency, memory, heat, and battery for the 740M decision model and Gemma 4 E2B;
- Tensor G5 TOPS and GPU details;
- Gemini Nano 4 parameter count, size, and quantization;
- whether MediaPipe 1.4.0 and LiteRT-LM 0.20.2 will be published to Maven;
- whether Gemma 4 E2B will get Tensor G5 NPU support;
- real Pixel 10 speed, memory, and heat for GGUF models;
- whether Vulkan or OpenCL is usable on Tensor G5;
- model licenses for each model you ship.

Read `VERIFICATION.md` before using this base for a product decision.

## 13. Reading order

1. `README.md` — this page.
2. `PAIN_POINTS.md` — what failed for other teams, and how to avoid it.
3. `TOPOLOGY.md` — how to arrange sequential and concurrent work on Android and the PC.
4. `GGUF.md` — the separate GGUF/llama.cpp lane, and how it fits Lattice Edge.
5. `ONTOLOGY.md` — the full network and capability matrix.
6. `VERSIONS.md` — the exact artifacts and models.
7. `VERIFICATION.md` — conflicts, unknowns, and safety limits.
8. `SOURCES.md` — the evidence.
9. `GLOSSARY.md` — term definitions.
10. `ontology.json` — the source of truth for the generated node and edge catalogs.
