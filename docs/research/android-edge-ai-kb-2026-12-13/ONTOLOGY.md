# Ontology Network

**Version:** 0.1  
**As of:** 2026-12-13

This file organizes the domain as a network. Each node is a product, layer, device, model, or constraint. Each edge is a relationship. Facts carry a status and a source ID.

## 1. Status labels

| Label | Meaning |
|---|---|
| **Confirmed** | Stated by an official Google page, Maven metadata, or official release note. |
| **Likely** | Supported by multiple official signals, but not stated in one place. |
| **Unverified** | Not checked, or only a secondary source. |
| **Conflict** | Official sources disagree. |
| **Deprecated** | Explicitly retired or replaced. |
| **Maintenance** | Still works, but no new features. |
| **Implemented** | In the code and measured on at least one emulator; not necessarily on hardware. |
| **Not implemented** | Planned or requested, not in the code. |

## 2. Network map

```mermaid
flowchart TB
  subgraph Platform["Android platform"]
    Android["Android 16 / 17"]
    AICore["AICore system service"]
    Nano["Gemini Nano 4"]
    MLKit["ML Kit GenAI"]
    Prompt["Prompt API 1.0.0"]
    Decisions["Decisions API alpha1"]
    Agent["Agent API alpha2"]
    AppFunctions["AppFunctions / system agents"]
  end

  subgraph Edge["Google AI Edge"]
    MP["MediaPipe 1.3.0"]
    MPTasks["Tasks: vision, text, audio, retrieval, decision"]
    MPDecision["Decision Maker"]
    MPLLM["LLM Inference (maintenance)"]
    MPLegacy["Image Gen / Function Calling / RAG (legacy)"]
    LiteRT["LiteRT 2.4.2"]
    LiteRTLM["LiteRT-LM 0.20.1"]
    LiteRTTorch["LiteRT Torch 0.11.1"]
    TensorSDK["Google Tensor SDK beta"]
  end

  subgraph Device["Pixel 10"]
    Pixel["Pixel 10, 12 GB"]
    G5["Tensor G5"]
    G6["Tensor G6 (newer devices)"]
  end

  subgraph Assistant["Lattice Edge assistant route"]
    Hexcore["Hexcore (dev.lattice.edge)"]
    MainAct["MainActivity (ACTION_ASSIST)"]
    AppRoot["AppRoot (default Hub)"]
    RoleMgr["Android role manager"]
    Picker["Digital assistant settings"]
    Chat["Chat + Memory Store"]
    VoiceSvc["VoiceInteractionService (assist session)"]
  end

  subgraph Industry["Industry"]
    Apple["Apple Foundation Models"]
    Qualcomm["Qualcomm QAIRT / QNN"]
    MediaTek["MediaTek NeuroPilot"]
    ORT["ONNX Runtime Mobile"]
    ExecuTorch["ExecuTorch"]
    LlamaCpp["llama.cpp"]
    GGUF["GGUF v3 container"]
  end

  Android --> AICore
  AICore --> Nano
  MLKit --> AICore
  MLKit --> Prompt
  MLKit --> Decisions
  MLKit --> Agent
  Android --> AppFunctions
  MP --> MPTasks
  MPTasks --> MPDecision
  MP --> MPLLM
  MP --> MPLegacy
  MPTasks --> LiteRT
  LiteRT --> LiteRTLM
  LiteRTTorch --> LiteRT
  LiteRTLM --> TensorSDK
  Pixel --> G5
  G5 --> TensorSDK
  G6 --> TensorSDK
  Pixel --> Nano
  Pixel --> Decisions
  Apple -. "not Android" .-> Industry
  Qualcomm --> LiteRT
  MediaTek --> LiteRT
  ORT -. "alternative" .-> LiteRT
  ExecuTorch -. "alternative" .-> LiteRT
  LlamaCpp -. "alternative" .-> LiteRTLM
  LlamaCpp --> GGUF
  GGUF -. "alternative" .-> LiteRTLM
  Pixel --> Picker
  Picker --> RoleMgr
  RoleMgr --> Hexcore
  Hexcore --> MainAct
  MainAct --> AppRoot
  AppRoot -. "Chat tab" .-> Chat
  VoiceSvc -- "assist session" --> Hexcore
```

> The node and edge catalogs in sections 3 and 4 are generated from `ontology.json` by
> `scripts/build_ontology.py`. Edit the JSON, not the tables. The narrative sections stay
> curated.

## 3. Node catalog
| Node | Type | Role | Status | Key sources |
|---|---|---|---|---|
| Android | Platform | Host OS, APIs, app lifecycle | Confirmed | S21, S25 |
| AICore | System service | Runs and updates Gemini Nano; enforces privacy and quotas | Confirmed | S18, S22 |
| Gemini Nano 4 | System model | On-device foundation model; Nano 4 on Pixel 10 | Confirmed | S18 |
| ML Kit GenAI | SDK layer | Prompt, decisions, agents, speech, image tasks | Confirmed | S18 |
| Prompt API | API | Text and multimodal generation; `genai-prompt:1.0.0` | Stable | S18, S20 |
| Decisions API | API | Boolean, choice, score decisions; `genai-decision:1.0.0-alpha1` | Alpha | S19 |
| Agent API | API | Multi-step tool loop; `genai-agent:1.0.0-alpha2` | Alpha | S18, S20 |
| AppFunctions | Platform API | Expose app actions to system agents | Confirmed | S21 |
| MediaPipe | SDK family | Cross-platform task APIs | Active | S03, S05 |
| MediaPipe Tasks | Task layer | 22 tasks in five families | Active | S03, S05 |
| Decision Maker | Task | Zero-decoding choice, boolean, score | Active | S01 |
| LLM Inference | Task | Older LLM API | Maintenance | S02 |
| MediaPipe GenAI legacy | Tasks | Image Generator, Function Calling, RAG | Deprecated | S02 |
| LiteRT | Runtime | Custom model inference; `CompiledModel` | Active | S08, S09, S13 |
| LiteRT-LM | LLM runtime | LLM orchestration, tool use, embeddings | Active | S10, S11, S15 |
| LiteRT Torch | Converter | PyTorch to LiteRT | Active | S27 |
| Google Tensor SDK | SDK | Tensor NPU access; G5/G6 | Beta | S12 |
| Pixel 10 | Device | 12 GB RAM, Tensor G5 | Confirmed | S23, S24 |
| Tensor G5 | SoC | Pixel 10 TPU; NPU model support is narrow | Confirmed | S12, S23 |
| Tensor G6 | SoC | Newer Tensor; Gemma 4 E2B NPU listed | Confirmed | S11, S12 |
| EmbeddingGemma 2 270M | Model | Text decision model, 165 MB | Confirmed | S01, S10 |
| EmbeddingGemma 2 440M | Model | Text + vision, 388 MB | Confirmed | S01, S10 |
| EmbeddingGemma 2 740M | Model | Text + vision + audio, 485 MB | Confirmed | S01, S10 |
| Gemma 4 E2B | Model | 2B generative model, 2.58 GB | Confirmed | S10 |
| Gemma 4 E4B | Model | 4B generative model, 3.65 GB | Confirmed | S10 |
| Gemma3-1B | Model | 1B chat model, ~1 GB | Confirmed | S10, S11 |
| AI Edge Gallery | App | Official model playground | Active | S26, S29 |
| Apple Foundation Models | Industry | Apple-only on-device model API | Active | S30 |
| Qualcomm QAIRT/QNN | Industry | Snapdragon NPU SDK | Active | S31 |
| MediaTek NeuroPilot | Industry | Dimensity NPU SDK | Active | S32 |
| ONNX Runtime Mobile | Industry | Cross-platform runtime; GenAI preview | Active | S33 |
| ExecuTorch | Industry | PyTorch on-device runtime | Active | S34 |
| llama.cpp | Industry | GGUF inference engine | Active | S35, S46, S47, S49 |
| GGUF v3 | Model format | GGML model container; metadata, tensors, tokenizer | Active | S41, S45 |
| App-level orchestration topology | Architecture | App-level orchestration across the phone and a designated PC. | Proposal |  |
| Designated PC node | Deployment | A designated PC that can run heavy local models. | Proposal |  |
| Hexcore assistant | App | `dev.lattice.edge`; VoiceInteractionService assist session with an activity fallback | Implemented (AVD activity); voice session in code; Pixel 10 unverified | S51, S52, S56 |
| Android role manager | System service | Owns `android.app.role.ASSISTANT`; user or shell grants it | Confirmed | S51, S55 |
| ACTION_ASSIST | Intent action | System entry for an assist request | Confirmed | S52 |
| MainActivity | Activity | Exported, singleTop; carries ASSIST + DEFAULT | Implemented (AVD) | S56 |
| AppRoot | Compose root | Renders the default Hub tab; Chat is a tab | Implemented (AVD) | S56 |
| Digital assistant settings | Settings UI | Apps → Default apps → Digital assistant app | Unverified (Pixel 10 path not exercised) | S57 |
| Chat + Memory Store | App surface | Foreground chat and the persistent Memory Store | Implemented | S56 |
| VoiceInteractionService | Service | Assist session over the focused AssistStructure; reads the answer aloud when "Read replies aloud" is on, no microphone | Implemented (code); device run pending | S53, S56 |

## 4. Edge catalog
| From | Relation | To | Meaning | Status |
|---|---|---|---|---|
| ML Kit GenAI | depends on | AICore | All GenAI APIs run through AICore | Confirmed |
| AICore | runs | Gemini Nano 4 |  | Confirmed |
| Decisions API | part of | ML Kit GenAI | Typed decisions on Nano | Confirmed |
| Prompt API | part of | ML Kit GenAI | Free-form generation on Nano | Confirmed |
| Agent API | part of | ML Kit GenAI | Tool loop on Nano | Confirmed |
| AppFunctions | extends | Android | System-agent surface | Confirmed |
| MediaPipe Tasks | part of | MediaPipe |  | Confirmed |
| Decision Maker | part of | MediaPipe Tasks | One of the five current task families | Confirmed |
| LLM Inference | part of | MediaPipe | Older LLM path | Maintenance |
| MediaPipe GenAI legacy | part of | MediaPipe |  | Deprecated |
| MediaPipe Tasks | built on | LiteRT | Task APIs use LiteRT for inference | Confirmed |
| Decision Maker | supports | EmbeddingGemma 2 270M |  | Confirmed |
| Decision Maker | supports | EmbeddingGemma 2 440M |  | Confirmed |
| Decision Maker | supports | EmbeddingGemma 2 740M |  | Confirmed |
| Decision Maker | supports | Gemma 4 E2B |  | Confirmed |
| Decision Maker | supports | Gemma 4 E4B |  | Confirmed |
| LiteRT-LM | built on | LiteRT | LLM layer uses LiteRT runtime | Confirmed |
| LiteRT-LM | supports | Gemma 4 E2B |  | Confirmed |
| LiteRT-LM | supports | Gemma 4 E4B |  | Confirmed |
| LiteRT-LM | supports | Gemma3-1B | Official model table | Confirmed |
| LiteRT-LM | accelerates on | Tensor G5 | NPU table lists Gemma3-1B only | Confirmed |
| LiteRT-LM | accelerates on | Tensor G6 | NPU table lists Gemma4-E2B | Confirmed |
| Google Tensor SDK | targets | Tensor G5 |  | Beta |
| Google Tensor SDK | targets | Tensor G6 |  | Beta |
| Pixel 10 | has | Tensor G5 | Device spec | Confirmed |
| Pixel 10 | runs | Gemini Nano 4 | ML Kit device table | Confirmed |
| Pixel 10 | supports | Decisions API |  | Alpha |
| LiteRT Torch | converts to | LiteRT | PyTorch conversion path | Confirmed |
| Qualcomm QAIRT/QNN | integrates with | LiteRT |  | Confirmed |
| MediaTek NeuroPilot | integrates with | LiteRT | NPU dispatch path | Confirmed |
| ONNX Runtime Mobile | alternative to | LiteRT |  | Likely |
| ExecuTorch | alternative to | LiteRT | Different runtime | Likely |
| llama.cpp | alternative to | LiteRT-LM | Different LLM runtime | Likely |
| llama.cpp | reads | GGUF v3 |  | Confirmed |
| GGUF v3 | alternative to | LiteRT-LM |  | Likely |
| llama.cpp | runs on | Android | Official NDK and Android build path | Confirmed |
| llama.cpp | runs on | Designated PC node |  | Proposed |
| Apple Foundation Models | not available on | Android | Apple-only | Confirmed |
| AI Edge Gallery | uses | LiteRT-LM |  | Confirmed |
| App-level orchestration topology | coordinates | MediaPipe Tasks |  | Proposed |
| App-level orchestration topology | coordinates | LiteRT |  | Proposed |
| App-level orchestration topology | coordinates | LiteRT-LM |  | Proposed |
| App-level orchestration topology | coordinates | ML Kit GenAI |  | Proposed |
| App-level orchestration topology | includes | Android |  | Proposed |
| App-level orchestration topology | includes | Designated PC node |  | Proposed |
| Designated PC node | runs | LiteRT |  | Proposed |
| Designated PC node | runs | LiteRT-LM |  | Proposed |
| Designated PC node | runs | MediaPipe Tasks |  | Proposed |
| Pixel 10 | shows | Digital assistant settings | The picker UI on the device. | Unverified |
| Digital assistant settings | writes role holder to | Android role manager | The picker selects the assistant; the role manager records it. | Unverified (Pixel 10 path not exercised) |
| Android role manager | binds | Hexcore assistant | Holds android.app.role.ASSISTANT. | Implemented (AVD) |
| ACTION_ASSIST | delivered to | MainActivity | The activity route | Implemented (AVD) |
| Hexcore assistant | handles | MainActivity | The activity that receives the assist intent | Implemented (AVD) |
| MainActivity | opens | AppRoot | The Compose root at its default Hub | Implemented (AVD) |
| AppRoot | shows | Chat + Memory Store | Chat tab; one tap away. | Implemented |
| VoiceInteractionService | part of | Hexcore assistant | The assist session the app declares | Implemented (code) |

## 5. Capability matrix

### 5.1 Layer comparison

| Capability | AICore / Nano | LiteRT / LiteRT-LM | MediaPipe Tasks |
|---|---|---|---|
| App ships model | No | Yes | Yes |
| Offline | Yes, after model download | Yes | Yes |
| Custom model | No | Yes | Some tasks |
| System-managed updates | Yes | No | No |
| Background use | Mostly no | Yes | Yes |
| NPU access | System-managed | Yes, vendor-specific | Task-dependent |
| Privacy boundary | Private Compute Core | App process | App process |
| Best for | Common generation on supported devices | Custom and fine-tuned models | Ready-made perception and decisions |

### 5.2 Decision API comparison

| Feature | MediaPipe Decision Maker | ML Kit Decisions | LiteRT-LM prompting |
|---|---|---|---|
| Model | App-bundled EG2 / Gemma 4 / Laya / GLiNER | Gemini Nano 4 | App-bundled Gemma 4 / others |
| Question types | Choice, boolean, score | Choice, boolean, score | Free text / JSON prompt |
| Choice count | 2–12 in the app wrapper; model-dependent | 2–26 | Prompt-defined |
| Probabilities | Yes | Yes | No guaranteed probabilities |
| Fitted heads | Yes | No | No |
| Multimodal | Text; image/audio with EG2 440M/740M | Text + image | Text, image, audio |
| Background | Yes | No | Yes |
| Status | Active / stable | Alpha | Production-ready |
| Best for | Stable offline decisions | Fast system-model prototypes | Complex reasoning |

### 5.3 Pixel 10 NPU support

| Model | Tensor G5 | Tensor G6 | Notes |
|---|---|---|---|
| Gemma3-1B | Yes | Yes | Official LiteRT-LM NPU table |
| Gemma4-E2B | Not listed | Yes | Do not assume G5 support |
| Gemma4-E4B | Not listed | Not listed | CPU/GPU only in current table |
| EmbeddingGemma 2 740M | Not listed as NPU | Not listed as NPU | Decision Maker Android uses CPU/GPU |
| EmbeddingGemma 2 440M | Not listed as NPU | Not listed as NPU | Decision Maker Android uses CPU/GPU |
| EmbeddingGemma 2 270M | Not listed as NPU | Not listed as NPU | Decision Maker Android uses CPU/GPU |

This table is about the official NPU path, not about whether a model can run on CPU or GPU. A model can run on CPU even when it is absent from the NPU table.

### 5.4 GGUF lane

| Question | Answer |
|---|---|
| What is GGUF? | A GGML model container with metadata, tokenizer data, tensor descriptions, and weights. |
| Is it a LiteRT format? | No. LiteRT uses LiteRT models; LiteRT-LM uses `.litertlm`. |
| What runtime reads it? | llama.cpp and other GGML-based executors. |
| Where does it run? | Android CPU first; desktop CPU/GPU; some Android GPU and Hexagon paths. |
| Does Lattice Edge have it? | Yes, as a CPU-only local engine, last in the chain, with no tools or image input. |
| Main risk | Memory and speed on a 12 GB phone; no Pixel 10 benchmark. |

### 5.5 Model sizes

| Model | Size | Modalities | Notes |
|---|---:|---|---|
| EmbeddingGemma 2 270M | 165 MB | Text | Fastest decision model |
| EmbeddingGemma 2 440M | 388 MB | Text, image | Vision decisions |
| EmbeddingGemma 2 740M | 485 MB | Text, image, audio | Full multimodal decision model |
| Gemma 4 E2B | 2.58 GB | Text | 2B generative model |
| Gemma 4 E4B | 3.65 GB | Text | 4B generative model |
| Gemma3-1B | ~1.0 GB | Text | NPU-supported on Tensor G5 |
| FunctionGemma 270M | 289 MB | Text | Tool/function model |

Model size is file size, not peak memory. Peak memory is higher and must be measured.

## 6. Facts by domain

### 6.1 Android platform

- AICore is a system service introduced with Android 14. It manages Gemini Nano, updates, hardware acceleration, and privacy. **Confirmed.**
- ML Kit GenAI APIs run on AICore and share the system model. Apps do not bundle the model. **Confirmed.**
- Prompt API is GA at `1.0.0`. **Confirmed.**
- Decisions API is alpha at `1.0.0-alpha1`. **Confirmed.**
- Agent API is alpha at `1.0.0-alpha2`. **Confirmed.**
- Most GenAI APIs are foreground-only. Embeddings support background work. **Confirmed.**
- AICore enforces per-app quotas. **Confirmed.**
- Android 17 is the current platform release. Pixel 10 launched with Android 16. **Confirmed.**
- AppFunctions exposes app actions to system agents. **Confirmed.**

### 6.2 MediaPipe

- Current active version is 1.3.0 (2026-12-03). **Confirmed.**
- Android minimum is API 28. **Confirmed.**
- Five current task families: vision, text, audio, retrieval, decision. **Confirmed.**
- LLM Inference is maintenance-only. **Confirmed.**
- Image Generator, Function Calling, and RAG are legacy/deprecated. **Confirmed.**
- Decision Maker is active and uses zero-decoding inference. **Confirmed.**
- Decision Maker Android supports CPU and GPU delegates. NPU is not in the Android option table. **Confirmed.**
- Decision Maker supports fitted heads. Android can load but not export. **Confirmed.**
- Decision Maker's official best practices recommend a three-way abstention pattern. **Confirmed.**
- MediaPipe 1.4.0 exists on GitHub but not in Maven. **Conflict / confirmed absence.**

### 6.3 LiteRT

- LiteRT 2.4.2 is on Maven. **Confirmed.**
- `CompiledModel` is the recommended API. **Confirmed.**
- `Interpreter` remains for compatibility. **Confirmed.**
- LiteRT-LM 0.20.1 is on Maven; 0.20.2 is on GitHub. **Confirmed.**
- LiteRT-LM Kotlin is stable. **Confirmed.**
- `.litertlm` is the model container. **Confirmed.**
- CPU and GPU are supported on Android. **Confirmed.**
- NPU is vendor-specific and model-specific. **Confirmed.**
- Google Tensor SDK is beta and AOT-only. **Confirmed.**
- LiteRT Torch 0.11.1 is the current converter release. **Confirmed.**

### 6.4 Pixel 10

- 12 GB RAM, Tensor G5, Titan M2. **Confirmed.**
- Tensor G5 TPU claim: up to 60% more powerful; CPU up to 34% faster. **Vendor claim.**
- No official TOPS, GPU model, or clock figures. **Confirmed absence.**
- Gemini Nano 4 on Pixel 10 per ML Kit table. **Confirmed.**
- Earlier 2025 material said nano-v3. **Conflict.**
- ML Kit Decisions supported on Nano 4. **Confirmed.**
- Gemma3-1B is the only Google Tensor G5 NPU model in the LiteRT-LM table. **Confirmed.**
- Gemma4-E2B NPU is listed for Tensor G6, not G5. **Confirmed.**

### 6.5 Lattice Edge assistant (2026-12-13)

- `MainActivity` carries `android.intent.action.ASSIST` + `android.intent.category.DEFAULT`,
  is exported and singleTop. It renders `AppRoot` at the default Hub; Chat is one tap away.
  The activity fallback is foreground-only. **Implemented (AVD).** The AVD check proves focus on
  `MainActivity`, not the visible tab.
- `HexCoreVoiceService` + `HexCoreAssistSession` are the primary route in code. The session reads
  the focused app once, applies the screen rules, and opens `HexCoreAssistActivity` for a text
  answer, read aloud when "Read replies aloud" is on. **Implemented (code); not device-verified.**
- The role `android.app.role.ASSISTANT` was granted on the API 34 AVD with `cmd role`. That run
  used an APK that exposed no voice service: `assistant=[dev.lattice.edge/.ui.MainActivity]` and an
  empty `voice_interaction_service`. **Measured on the AVD, fallback only.** A current build
  should set `voice_interaction_service`; that is **unverified**.
- `input keyevent 219` focused `dev.lattice.edge/.ui.MainActivity` and logcat showed
  `START ... act=android.intent.action.ASSIST`. **Measured on the AVD.**
- The Pixel 10 Settings picker, the physical gesture and the focus were never exercised.
  **Unverified.**
- The AVD artifact is versionName `1.0.3`. The local Windows APK is versionName `0.1.0` and
  was never installed on a phone. The two must not be mixed.
- The voice interaction service is in the code, not on a device. **Implemented (code); device run
  pending.** The recognizer refuses, so there is no microphone route.
- Full record: `ASSISTANT.md`.

### 6.6 Industry

- Apple Foundation Models is Apple-only. **Confirmed.**
- Qualcomm QAIRT/QNN is the Snapdragon NPU path. **Confirmed.**
- MediaTek NeuroPilot is the Dimensity NPU path. **Confirmed.**
- ONNX Runtime Mobile is cross-platform; its GenAI path is preview. **Confirmed.**
- ExecuTorch 1.6.0 is current; backend maturity varies. **Confirmed.**
- llama.cpp 1.0.0 is current; its Hexagon NPU path is experimental. **Confirmed.**
- GGUF v3 is the current container; it supports `mmap` and aligned tensor data. **Confirmed.**
- llama.cpp is MIT-licensed. **Confirmed.**
- No independent, like-for-like Pixel 10 benchmark was found. **Confirmed absence.**

## 7. Lineage

- TensorFlow Lite became **LiteRT**. The `Interpreter` API remains for compatibility; `CompiledModel` is the new path. **Confirmed.**
- MediaPipe Legacy Solutions ended in 2023. The current path is **MediaPipe Tasks**. **Confirmed.**
- MediaPipe **LLM Inference** is maintenance-only. **LiteRT-LM** is the successor for new LLM work. **Confirmed.**
- Pixel 10 launched in August 2025 with Android 16 and Tensor G5. Android 17 is the current platform generation in 2026. **Confirmed.**
- In 2026, structured decisions became a first-class Google path: MediaPipe Decision Maker on the app side, and ML Kit Decisions on the AICore side. **Confirmed.**

This lineage matters because old tutorials mix the generations. A 2024 TensorFlow Lite example, a 2025 MediaPipe LLM example, and a 2026 LiteRT-LM example can look similar but use different APIs.

## 8. Unknowns

1. Real Pixel 10 latency and memory for Decision Maker 740M.
2. Real Pixel 10 latency and memory for Gemma 4 E2B on CPU, GPU, and NPU.
3. Co-residency of Gemma 4 E2B and the 740M decision model.
4. Tensor G5 TOPS, GPU model, and thermal limits.
5. Gemini Nano 4 parameter count, size, and quantization.
6. Whether MediaPipe 1.4.0 will publish to Maven.
7. Whether LiteRT-LM 0.20.2 will publish to Maven.
8. Whether Gemma 4 E2B will get Tensor G5 NPU support.
9. Exact model licenses for each model we ship.
10. Exact Android 17 rollout state on the user’s Pixel 10.
11. Real Pixel 10 decode speed and peak memory for a 3B to 4B GGUF model.
12. Whether Vulkan or OpenCL is usable on Tensor G5 for llama.cpp.
13. Whether the Lattice Edge GGUF lane beats Gemma 4 E2B on any real task.
14. Whether the Pixel 10 Settings picker lists Hexcore after install and role eligibility.
15. Whether the physical assist gesture opens `MainActivity` on a locked or unlocked Pixel 10.
16. Whether a Google Play system update re-claims the ASSISTANT role, and how to recover it.
17. Whether a work profile changes the ASSIST route.

These unknowns are not small. They decide whether a model is usable in a product.
