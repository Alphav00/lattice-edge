# Library and Model Register

**As of:** 2026-12-13  
**Rule:** Use the published Maven version, not the newest GitHub tag, unless you build from source.

## 1. MediaPipe

| Artifact | Latest Maven | Published | Status | Notes |
|---|---:|---|---|---|
| `com.google.mediapipe:tasks-vision` | **1.3.0** | 2026-12-03 | Active | Vision tasks |
| `com.google.mediapipe:tasks-text` | **1.3.0** | 2026-12-03 | Active | Text tasks |
| `com.google.mediapipe:tasks-audio` | **1.3.0** | 2026-12-03 | Active | Audio tasks |
| `com.google.mediapipe:tasks-retrieval` | **1.3.0** | 2026-12-03 | Active | Retrieval and embeddings |
| `com.google.mediapipe:tasks-decision` | **1.3.0** | 2026-12-03 | Active | Choice, boolean, score |
| `com.google.mediapipe:tasks-core` | **1.3.0** | 2026-12-03 | Active | Shared core |
| `com.google.mediapipe:tasks-genai` | **0.10.35** | 2026-04-27 | Maintenance | LLM Inference only |
| `com.google.mediapipe:tasks-vision-image-generator` | **0.10.26.1** | 2025-07-15 | Deprecated | Do not start new work |
| `com.google.ai.edge.localagents:localagents-fc` | **0.1.0** | 2025-05-20 | Deprecated | Function Calling SDK |

**MediaPipe 1.4.0:** GitHub source release on 2026-12-11. No Maven publication was found. Use 1.3.0 for Android.

**Minimum Android:** API 28 for MediaPipe 1.3.0.

## 2. LiteRT

| Artifact | Latest Maven | Published | Status | Notes |
|---|---:|---|---|---|
| `com.google.ai.edge.litert:litert` | **2.4.2** | 2026-12-10 | Active | Runtime |
| `com.google.ai.edge.litert:litert-gpu` | **2.4.2** | 2026-12-10 | Active | GPU delegate |
| `com.google.ai.edge.litert:litert-support` | **2.4.2** | 2026-12-10 | Active | Support library |
| `com.google.ai.edge.litert:litert` (1.x line) | **1.4.2** | 2026-03-16 | Legacy | Interpreter line |
| `com.google.ai.edge.litertlm:litertlm-android` | **0.20.1** | 2026-12-03 | Active | Kotlin/Java LLM runtime |
| `com.google.ai.edge.litertlm:litertlm-jvm` | **0.20.1** | 2026-12-03 | Active | JVM/desktop |
| `com.google.ai.edge.litertlm:litertlm` | **0.0.0-alpha05** | 2025-10-24 | Stale | Do not use |

**LiteRT-LM 0.20.2:** GitHub patch on 2026-12-09. Maven still resolves 0.20.1. The patch fixes OSS Bazel builds and Apple Silicon Metal for Gemma 4.

**Play services LiteRT:** `com.google.android.gms:play-services-litert:17.0.0` was reported on 2026-10-28 and embeds LiteRT **2.3.2**. This was not independently rechecked in this pass. Prefer standalone 2.4.2 when you need the newest runtime.

## 3. ML Kit GenAI

| Artifact | Latest | Date | Status | Notes |
|---|---:|---|---|---|
| `com.google.mlkit:genai-prompt` | **1.0.0** | 2026-12-08 | Stable | Text/multimodal generation |
| `com.google.mlkit:genai-schema` | **1.0.0** | 2026-12-08 | Stable | Schema helper |
| `com.google.mlkit:genai-schema-compiler` | **1.0.0** | 2026-12-08 | Stable | Schema compiler |
| `com.google.mlkit:genai-image-description` | **1.0.0-beta2** | 2026-12-08 | Beta | Image description |
| `com.google.mlkit:genai-speech-recognition` | **1.0.0-beta1** | 2026-12-08 | Beta | Speech recognition |
| `com.google.mlkit:genai-proofreading` | **1.0.0-beta1** | 2025-05-14 | Beta | Proofreading |
| `com.google.mlkit:genai-rewriting` | **1.0.0-beta1** | 2025-05-14 | Beta | Rewriting |
| `com.google.mlkit:genai-summarization` | **1.0.0-beta1** | 2025-05-14 | Beta | Summarization |
| `com.google.mlkit:genai-agent` | **1.0.0-alpha2** | 2026-12-08 | Alpha | Multi-step tool loop |
| `com.google.mlkit:genai-decision` | **1.0.0-alpha1** | 2026-12-08 | Alpha | Boolean, choice, score |
| `com.google.mlkit:genai-embedding` | **1.0.0-alpha2** | 2026-12-08 | Alpha | Text/image embeddings |
| `com.google.mlkit:genai-speech-translation` | **1.0.0-alpha1** | 2026-10-26 | Alpha | Speech translation |
| `com.google.mlkit:genai-text-to-speech` | **1.0.0-alpha2** | 2026-12-08 | Alpha | TTS |

**Device support:** Pixel 10 is listed under Gemini Nano 4. Query `getBaseModelName()` at runtime.

**Background rule:** Most GenAI APIs are foreground-only. Embeddings support background work.

## 4. Models

| Model | Size | Modalities | Where it runs | Notes |
|---|---:|---|---|---|
| EmbeddingGemma 2 270M | 165 MB | Text | Decision Maker; LiteRT-LM embeddings | Fastest decision model |
| EmbeddingGemma 2 440M | 388 MB | Text, image | Decision Maker | Vision decisions |
| EmbeddingGemma 2 740M | 485 MB | Text, image, audio | Decision Maker | Full multimodal decision model |
| Gemma 4 E2B | 2.58 GB | Text | LiteRT-LM; Decision Maker | 2B generative model |
| Gemma 4 E4B | 3.65 GB | Text | LiteRT-LM; Decision Maker | 4B generative model |
| Gemma3-1B | ~1.0 GB | Text | LiteRT-LM | NPU-supported on Tensor G5 |
| Gemma-3n E2B/E4B | 2.97 / 4.24 GB | Text, image, audio | LiteRT-LM / older MediaPipe | Older family |
| FunctionGemma 270M | 289 MB | Text | LiteRT-LM | Tool/function model |
| Phi-4-mini | 3.91 GB | Text | LiteRT-LM | Third-party model |
| Qwen2.5-1.5B | 1.60 GB | Text | LiteRT-LM | Third-party model |
| MedGemma 2 E4B | Not verified | Text, medical images, audio | LiteRT-LM | High-stakes; not for diagnosis |
| Laya 149M | Not verified | Text | Decision Maker | Cross-encoder |
| GLiNER2.5-Decide 166M | Not verified | Text | Decision Maker | Cross-encoder |

Model file size is not peak memory. Add tokenizer, KV cache, runtime, and app memory.

## 5. Tools and resources

| Resource | Use | Status | Link |
|---|---|---|---|
| Google AI Edge Gallery | Model playground, benchmarks, custom model import | Active alpha | `github.com/google-ai-edge/gallery` |
| LiteRT samples | Android/C++ examples | Active | `github.com/google-ai-edge/litert-samples` |
| MediaPipe samples | Android/Web examples | Active | `github.com/google-ai-edge/mediapipe-samples` |
| LiteRT Torch | PyTorch to LiteRT | Active, 0.11.1 | `github.com/google-ai-edge/litert-torch` |
| Model Explorer | Inspect model graphs | Active | `github.com/google-ai-edge/model-explorer` |
| LiteRT CLI | Convert, inspect, run models | Active | `developers.google.com/edge/litert/cli` |
| Google Tensor SDK | Tensor NPU access | Beta, sign-up | `developers.google.com/edge/tensor-sdk` |
| Hugging Face `litert-community` | Official model catalog | Active | `huggingface.co/litert-community` |

## 6. Use / avoid

| Need | Use | Avoid |
|---|---|---|
| Stable app-bundled decision | `tasks-decision:1.3.0` + EmbeddingGemma 2 | `tasks-genai` |
| Portable local LLM | llama.cpp + GGUF (CPU first) | Treating GGUF as a LiteRT format |
| System-model decision prototype | `genai-decision:1.0.0-alpha1` | Making alpha the only path |
| Open-ended local LLM | `litertlm-android:0.20.1` + Gemma 4 E2B | MediaPipe LLM Inference |
| Custom non-LLM | `litert:2.4.2` + `CompiledModel` | Old `play-services-tflite-*` |
| Vision/audio/text task | MediaPipe Tasks 1.3.0 | MediaPipe Legacy Solutions |
| PyTorch conversion | LiteRT Torch 0.11.1 | Old AI Edge Torch tags |

## 7. Version conflicts

1. MediaPipe 1.4.0 exists on GitHub, not on Maven.
2. LiteRT 2.4.2 exists on Maven; the Android guide table still shows 2.4.1.
3. LiteRT-LM 0.20.2 exists on GitHub; Maven still shows 0.20.1.
4. ML Kit Prompt is GA at 1.0.0; one concept page still says beta.
5. MediaPipe LLM guide pins `tasks-genai:0.10.27`; Maven has 0.10.35.
6. Pixel 10 is listed under Nano 4; 2025 material said nano-v3.
7. Android 17 is current; Pixel 10 launched with Android 16.
8. MediaPipe Decision Maker Android exposes CPU/GPU; a blog describes GPU/NPU via LiteRT. The Android API table is the safer source for delegate options.
9. Gemma 4 E2B NPU is listed for Tensor G6, not G5.
10. Play services LiteRT 17.0.0 is reported to embed 2.3.2; verify before relying on it.
11. llama.cpp releases are builds (`b13015`, `b13104`), not a Maven line. Pin the tag and the commit SHA.
12. GGUF is a container, not a runtime. A `.gguf` file needs a GGUF executor such as llama.cpp.

## 8. Pin examples

```kotlin
// MediaPipe decision
implementation("com.google.mediapipe:tasks-decision:1.3.0")

// LiteRT runtime
implementation("com.google.ai.edge.litert:litert:2.4.2")
implementation("com.google.ai.edge.litert:litert-gpu:2.4.2")

// LiteRT-LM
implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")

// ML Kit decisions (alpha)
implementation("com.google.mlkit:genai-decision:1.0.0-alpha1")
```

Do not use `latest.release` in a project that needs a reproducible build.

## 9. GGUF and llama.cpp

| Item | Value | Date | Status | Notes |
|---|---:|---|---|---|
| llama.cpp release | **v1.0.0** | 2026-11-13 | Active | Removed deprecated API; ggml 1.0.0. [S46] |
| llama.cpp build seen | **b13104** | 2026-12-09 | Active | Newest build checked in this pass. [S47] |
| Lattice Edge pin | **b13015** | Pinned in CMake | Active | Commit SHA `db7654fe6d7538b54dd2fb055e362281edd88da4`. |
| GGUF format | **v3** | Current spec | Active | v3 adds big-endian support. [S41] |
| llama.cpp license | **MIT** | 2023–2026 | Active | Keep the notice. [S49] |
| Android ABI | **arm64-v8a** | Current docs | Active | x86_64 is optional for the emulator. |
| Android NDK flags | `GGML_NATIVE=OFF`, `GGML_OPENMP=OFF`, `GGML_LLAMAFILE=OFF`, `LLAMA_OPENSSL=OFF` | Current docs | Active | KleidiAI is optional. [S42] |
| 16 KB pages | `-Wl,-z,max-page-size=16384` | Current Android rule | Required | Native libraries must be aligned. [S50] |
| Quantization default | **Q4_K_M** | Current docs | Recommended start | Q5_K_M or Q6_K if memory allows; Q8_0 as a reference. [S44] |

**Model size is not peak memory.** Add the KV cache, compute buffers, and runtime. At 8,192 context, the KV cache is significant.

**GGUF model licenses are separate.** llama.cpp is MIT; Gemma, Llama, and other weights carry their own terms. Check each model card.

### 9.1 Pin example (CMake)

```cmake
set(LATTICE_LLAMA_TAG "b13015")
set(LATTICE_LLAMA_SHA "db7654fe6d7538b54dd2fb055e362281edd88da4")
```

Do not use a moving branch. A tag plus a SHA check is the minimum.
