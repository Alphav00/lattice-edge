# GGUF and llama.cpp on Android

**As of:** 2026-12-13  
**Scope:** GGUF as a model container, llama.cpp as its main runtime, Android and Pixel 10 constraints, and the existing Lattice Edge GGUF engine.  
**Status:** Research note. Format and build facts are from official GGUF and llama.cpp sources. Pixel 10 behavior is marked separately.

**Historical note:** Open WebUI and Chatterbox were later removed. Mentions of them below are history; Lattice Edge has no remote chat path.

## 1. Bottom line

- **GGUF is a container, not a runtime.** It stores model metadata, tokenizer data, tensor descriptions, and quantized weights. llama.cpp and other GGML-based executors load it.
- **GGUF is not a LiteRT format.** LiteRT uses LiteRT models through `CompiledModel`; LiteRT-LM uses `.litertlm`. No native GGUF loader was found in either Google path.
- **llama.cpp is the practical GGUF runtime.** It is MIT-licensed, supports Android `arm64-v8a`, and has CPU, Vulkan, OpenCL, and Qualcomm Hexagon backends in various states.
- **The phone path is CPU-first.** Lattice Edge already builds llama.cpp for CPU only, with one model and one context at a time. That is the correct first shape. Do not add a GPU or NPU backend until a Pixel 10 test proves a gain.
- **GGUF is a fallback lane, not the main agent brain.** In Lattice Edge it is text-only, it gets no tools, it is last in the local chain, and it cannot read images. It is useful when Gemma and Nano are unavailable or when a specific GGUF model is wanted.
- **The main risks are memory and integration, not the file format.** A 3.3 GB file plus an 8K KV cache competes with Gemma 4 E2B, Android, and AICore on a 12 GB phone.
- **One Pixel 10 data point exists.** A 3,292 MB GGUF model loaded in about 7 seconds on the test phone. The same smoke test saw a stray `<` at the end of a reply. There is no tokens-per-second, memory, thermal, or quality benchmark.

## 2. What GGUF is

GGUF is the current model format for GGML-based inference. It replaced GGML, GGMF, and GGJT. It is designed to be a single-file, extensible container that can be loaded with `mmap` and without extra files. [S41]

### 2.1 File layout

A GGUF v3 file has these parts, in order:

1. **Header**
   - magic bytes `GGUF` (`0x47 0x47 0x55 0x46`);
   - format version (`uint32`; current spec is 3);
   - tensor count (`uint64`);
   - metadata key-value count (`uint64`).
2. **Metadata**
   - typed key-value pairs;
   - keys are ASCII, hierarchical, lower snake case, dot-separated;
   - values can be integers, floats, booleans, strings, or arrays.
3. **Tensor table**
   - name, number of dimensions, dimensions, GGML type, and offset for each tensor.
4. **Padding**
   - to the next multiple of `general.alignment`.
5. **Tensor data**
   - the weights, at aligned offsets.

The default alignment is 32 bytes when `general.alignment` is absent. Tensor offsets must be a multiple of the alignment. [S41]

### 2.2 Required metadata

The format requires at least:

- `general.architecture` — the model family, such as `llama` or `gemma`;
- `general.quantization_version` — required when tensors are quantized;
- `general.alignment` — optional, default 32.

Architecture-specific keys then describe context length, embedding size, block count, attention heads, feed-forward size, tokenizer, and chat template. The chat template is especially important for an app: it is model data, not a fixed prompt format. [S41]

### 2.3 Endianness

Models are little-endian by default. GGUF v3 added big-endian support. The specification says there is no header flag that tells a reader the file is big-endian; if no extra information is provided, assume little-endian. [S41]

**Lattice Edge impact:** the Kotlin header reader uses little-endian and accepts versions 1 to 3. A big-endian v3 file would be misread and rejected. That is acceptable if the app only imports little-endian files, but the error message should not imply the model is corrupt.

### 2.4 What GGUF does not provide

- It does not define an inference API.
- It does not guarantee that a runtime supports every tensor type or architecture.
- It does not define a license for the weights.
- It does not make a model safe or correct.
- It does not remove the need to validate the file before a native parser reads it.

## 3. llama.cpp and the Android runtime

llama.cpp is the reference GGUF runtime. It is MIT-licensed. [S49] The project reached v1.0.0 on 2026-11-13. [S46] The newest build seen in this pass was `b13104` on 2026-12-09. [S47] Lattice Edge pins tag `b13015` with a commit SHA in `app/src/main/cpp/CMakeLists.txt`; that pin is older than the newest build but is still recent.

### 3.1 Android build facts

The official Android build guidance says:

- use the Android NDK and `arm64-v8a`;
- set `GGML_NATIVE=OFF` for cross-compilation;
- set `GGML_OPENMP=OFF` to avoid an OpenMP runtime dependency;
- set `GGML_LLAMAFILE=OFF` because llamafile is not supported on Android;
- set `LLAMA_OPENSSL=OFF` because OpenSSL is not in the stable NDK API set;
- optionally set `GGML_CPU_KLEIDIAI=ON` for Arm CPU kernels. [S42] [S43]

The Android Studio sample supports hardware acceleration up to `SME2` on Arm and `AMX` on x86-64, with runtime CPU feature detection. [S43] That is the sample's build. It is not a promise for every app or every phone.

### 3.2 Backends

| Backend | Android status | Fit for Pixel 10 | Notes |
|---|---|---|---|
| CPU | Supported | Best first path | Broad compatibility. Performance depends on quant type, threads, and CPU features. |
| KleidiAI CPU kernels | Supported for `arm64-v8a` | Test | Arm microkernels for selected quantized matmul paths. Runtime dispatch depends on CPU features and tensor shape. [S42] |
| Vulkan | Buildable | Unverified | Useful on some mobile GPUs. Driver quality varies. Not in the current Lattice Edge build. |
| OpenCL | Supported, Adreno-first | Poor fit | Official verified devices are Adreno. Tensor G5 GPU support is not listed. [S48] |
| Qualcomm Hexagon | Experimental/partner build | Not applicable | Snapdragon path, not Google Tensor. [S42] |
| Metal / CUDA | Desktop | PC only | Good for a PC node, not the phone. |

**Do not treat “llama.cpp supports GPU” as one fact.** It is a set of backends with different vendors, drivers, and model coverage.

### 3.3 The current Lattice Edge build

`app/src/main/cpp/CMakeLists.txt` shows the real shape:

- llama.cpp fetched at tag `b13015` and checked against a commit SHA;
- static link, one `liblattice_gguf.so` per ABI;
- CPU backend only, `n_gpu_layers = 0`;
- `GGML_CPU_KLEIDIAI=OFF`;
- `GGML_OPENMP=OFF`;
- `GGML_NATIVE=OFF`;
- `armv8.2-a+dotprod+fp16` baseline for `arm64-v8a`;
- 16 KB page alignment with `-Wl,-z,max-page-size=16384`;
- `arm64-v8a` by default, `x86_64` only with `-PwithX86=true`.

This is a conservative build. It should load on a broad set of ARM64 phones. It also leaves CPU performance on the table. The two obvious experiments are KleidiAI and a newer llama.cpp pin. Neither is a proven win on Pixel 10.

### 3.4 JNI bridge behavior

`app/src/main/cpp/lattice_gguf.cpp` does the following:

- initializes the llama backend once;
- loads one model and one context;
- sets `n_ctx` to 8192, or the model's training context if that is smaller;
- sets `n_batch` and `n_ubatch` to 512;
- uses the CPU with `n_gpu_layers = 0`;
- formats chat with the model's own template when it exists;
- keeps a token cache and reuses the longest common prompt prefix;
- streams UTF-8-safe chunks to Kotlin;
- stops when Kotlin's sink returns false;
- clears the cache after a failed decode.

A global mutex guards the model and context. `GgufEngine` also has a `Mutex`. The comment is explicit: one model and one context at a time. That is the right rule for a phone. Do not try to run two GGUF generations in parallel in one process.

### 3.5 Model loading and mmap

The bridge calls `llama_model_default_params()` and does not set a load mode. In current llama.cpp, the default is `AUTO`: mmap when the device supports it, otherwise a normal load. The CLI documents `auto` as “mmap, unless a device does not support it.” [S42]

**What this means:**

- mmap can make the first load fast because the file is mapped, not copied.
- mapped pages are file-backed and evictable. They are not a free reservation.
- as inference touches weights, pages become resident and count against the phone's memory pressure.
- a 3.3 GB file does not mean a 3.3 GB peak. It also does not mean only 3.3 GB. KV cache and compute buffers add more.
- disabling mmap can reduce page-outs in some low-memory cases, but it makes load slower and requires enough free RAM for the whole model. Do not change it without a measurement.

This is a code-level inference, not a Pixel 10 measurement. Log the load mode and the resident set size in the next device test.

## 4. Quantization

GGUF stores the tensor type. Quantization is a separate step: convert the source model to GGUF, then quantize with `llama-quantize`. [S44]

### 4.1 Common types

| Type | Bits per weight (approx.) | Role | Notes |
|---|---:|---|---|
| `Q8_0` | 8.5 | High-quality reference | Close to 16-bit quality. Large. |
| `Q6_K` | 6.56 | Quality-first | Good when memory allows. |
| `Q5_K_M` | 5.70 | Balanced, quality | Larger than Q4, usually better on hard text. |
| `Q4_K_M` | 4.89 | Default starting point | Best size/quality tradeoff for many chat models. |
| `Q4_K_S` | 4.67 | Smaller Q4 | Slightly lower quality than `_M`. |
| `Q3_K_M` | 4.00 | Tight memory | Noticeable quality loss on some tasks. |
| `Q2_K` | 3.16 | Last resort | Large quality risk. |
| `IQ4_XS` | 4.46 | Importance-matrix quant | Needs a good imatrix; not a universal drop-in. |

The llama.cpp table for Llama 3.1 8B shows the pattern: `Q4_K_M` is 4.58 GiB with a +0.1754 perplexity change; `Q5_K_M` is 5.33 GiB with +0.0569; `Q8_0` is 7.95 GiB with +0.0026; F16 is 14.96 GiB. [S44]

**Do not copy those numbers to Gemma 4 E2B or to the Pixel 10.** They are a different model and a different machine. Use them only to understand the direction of the tradeoff.

### 4.2 Importance matrix

`llama-imatrix` computes which weights matter for a calibration text. `llama-quantize --imatrix` uses that to reduce error at low bit widths. It helps most at 2 to 4 bits. The calibration text should look like the real workload. [S44]

For Lattice Edge, the real workload is short chat, tool-adjacent instructions, and occasional structured output. A generic web-text imatrix may not protect the behavior that matters. If GGUF becomes more than a fallback, build a small calibration set from real (consented) prompts and evaluate the quantized model on the app's own tasks.

### 4.3 Quality gate

Perplexity is a rough signal, not a product test. For this app, test:

- instruction following;
- short answers that do not ramble;
- JSON or tool-like output, even if GGUF has no tools yet;
- English and the user's other languages;
- refusal and safety behavior;
- stop-token behavior and stray markers;
- long prompt truncation;
- memory and speed on the phone.

## 5. Memory and performance

### 5.1 The memory equation

A useful first estimate:

```text
peak ≈ resident model pages
      + KV cache
      + compute buffers
      + tokenizer and runtime
      + app and Android baseline
```

The KV cache is roughly:

```text
KV bytes ≈ 2 × n_layers × n_kv_heads × head_dim × n_ctx × bytes_per_element
```

The factor 2 is for keys and values. `n_kv_heads` can be smaller than the query head count when grouped-query attention is used. The exact values come from the model's GGUF metadata, not from the parameter count.

At 8192 context, the KV cache is not small. A 2B-class model can still spend hundreds of megabytes on KV alone, depending on layer count, head shape, and cache type. Add compute buffers and the mapped weights. Then compare with the phone's free memory, not its nominal 12 GB.

### 5.2 Pixel 10 constraints

- 12 GB RAM nominal.
- About 8.5 to 9 GB usable has been reported for the base phone; this is a report, not a Google guarantee.
- Android and AICore reserve memory for the system and AI features.
- Gemma 4 E2B is about 2.58 GB as a `.litertlm` file.
- A 3.3 GB GGUF plus Gemma is not a comfortable pair on this phone.
- `EngineCoordinator` can keep both only when `MemoryBudget` says they fit; otherwise it releases one before the other loads. That is a good guard. It is not a measurement.

### 5.3 The one device data point

`lattice-edge/docs/device-update.md` records a 2026-12-07 smoke test on the Pixel 10:

| Test | Result |
|---|---|
| GGUF load, 3,292 MB model | Pass; `Ready` within about 7 seconds |
| GGUF reply | Answered, but ended with a stray `<` (issue #47) |
| Tokens per second | Not measured |
| Peak memory | Not measured |
| Thermal behavior | Not measured |
| Quality | Not measured |

This proves the native path can load a large GGUF file on the phone. It does not prove that the lane is fast, stable, or good enough for daily use.

### 5.4 What to measure next

1. Cold load time, warm load time, and load failure rate.
2. Prefill tokens/s and decode tokens/s at 512, 2,048, and 8,192 prompt tokens.
3. Peak resident memory and low-memory kills.
4. Thermal status and throttling over 15 to 30 minutes.
5. Battery drop per 100 replies.
6. Output quality on a fixed prompt set, compared with Gemma 4 E2B and Nano.
7. The stray `<` rate and the stop-token behavior.
8. Behavior when Gemma is already loaded.

## 6. Integration in Lattice Edge

### 6.1 Current place in the system

The existing code already answers most integration questions:

| Question | Current answer | Evidence |
|---|---|---|
| Is there a GGUF engine? | Yes, `GgufEngine` and `lattice_gguf.cpp` | `app/src/main/kotlin/dev/lattice/edge/engine/GgufEngine.kt`; `app/src/main/cpp/lattice_gguf.cpp` |
| Is it in the router? | Yes, as `EngineId.GGUF` | `core/src/main/kotlin/dev/lattice/edge/router/Router.kt` |
| When is it tried? | Last in the local chain, after Nano and Gemma | `Router.localChain` |
| Does it get tools? | No. The router passes an empty tool list. | `Router.run`; `GgufEngine.stream` ignores `tools` |
| Does it get images? | No. Image turns are Gemma-only. | `Router.decide`; `RouterImageTest` |
| Can it run beside Gemma? | Only when the memory budget says both fit | `EngineCoordinator`; `MemoryBudget` |
| Does it use the model's chat template? | Yes, when the GGUF has one; otherwise a generic prompt | `nativeFormatChat`; `GgufEngine.buildPrompt` |
| Does it validate the whole file? | No. It checks size, magic, version, and reads the header counts. The native loader does the deep parse. | `GgufEngine.validateModelFile` |
| Does it verify a hash? | Only when the model is in the allowlist; imports can be accepted unpinned. | `ModelImporter`; `ModelVerificationDecision` |
| Is it a separate agent? | No. It is an engine. The app has one `AGENTS.md` system string, not a subagent runtime. | `ChatRepository`; `SettingsRepository` |

### 6.2 What that means

GGUF is a **fourth local text engine**. It is not a peer of the agent layer. It cannot call `decide`, `remember`, `battery_status`, or any other tool. It cannot see an image. It does not add a new orchestration layer.

That is not a defect by itself. A plain chat fallback is useful. The defect would be to describe GGUF as a full agent runtime when it is not.

### 6.3 Integration options

| Option | What it buys | Cost | Verdict |
|---|---|---|---|
| **A. Keep CPU GGUF as the last fallback** | Model choice; works when Gemma/Nano fail; no new runtime | Memory; slow decode; no tools | **Recommended now** |
| **B. Add KleidiAI and a newer llama.cpp pin** | Better CPU matmul on Arm; possible speed gain | Build risk; needs Pixel 10 benchmark | Test after A |
| **C. Add Vulkan or OpenCL** | Possible GPU speed | Driver risk; APK size; no Tensor G5 proof; power/heat | Do not add until measured |
| **D. Add tool calling to GGUF** | Makes GGUF a real agent engine | Grammar/parser work; prompt-format work; safety review; duplicate tool path | Only if a product need is proven |
| **E. Run llama.cpp on the PC node** | Large models; CUDA/Metal; batch; model ops | Network, auth, privacy, new service | Good for heavy work, not for the phone's main path |
| **F. Convert GGUF models to LiteRT-LM** | One runtime; possibly NPU | Conversion may not exist or may lose quality; model-specific | Evaluate per model, not as a general rule |

**Recommended sequence:** keep A, measure it, then try B. Do not do C or D before the measurements show a real gap. Use E for the PC's heavy lane. Treat F as a model-by-model experiment.

### 6.4 The PC node

llama.cpp is a strong PC runtime. It has CUDA, Metal, Vulkan, and CPU backends, and `llama-server` exposes an OpenAI-compatible API. A PC node can run a larger GGUF model and return text to the phone.

But the PC path is not free:

- it needs authentication and transport security;
- it needs a queue and a deadline;
- it must respect the private-mode rule;
- it must return model identity and confidence, not just text;
- the phone must still work when the PC is offline.

Open WebUI was later removed, so Lattice Edge has no remote chat path. A PC path through `llama-server` is only worth it if a specific GGUF model or a local CUDA box is required. Do not add it just to have another runtime.

## 7. Security and licensing

### 7.1 The model file is untrusted input

A GGUF file contains lengths, offsets, tensor types, tokenizer data, and a chat template. A malicious or malformed file can trigger:

- huge allocations;
- out-of-bounds reads in a parser;
- crashes in native code;
- a chat template that changes the prompt;
- a tokenizer that produces unexpected tokens.

Lattice Edge's current checks are a good first gate, not a full validator:

- file exists and is readable;
- at least 1 MB;
- magic is `GGUF`;
- version is 1 to 3;
- header is 24 bytes;
- optional allowlist size and SHA-256;
- optional HTML/JSON rejection.

The native loader does the real parse. That means a malformed file can still reach native code. Keep the import source trusted, prefer pinned hashes, and do not add a “download any GGUF URL” feature without a size limit, a hash, and a timeout.

### 7.2 Prompt and tool safety

GGUF has no tools in Lattice Edge today. That removes one risk: a GGUF model cannot call `open_url` or `set_timer`. It can still produce text that looks like a tool call. The app must not execute text as a tool call. Only the engine's structured tool path may do that.

If tool calling is added later, use the same confirmation broker and the same side-effect rules as Gemma. Do not create a second, weaker tool path.

### 7.3 Licenses

- **llama.cpp:** MIT. Keep the copyright and permission notice with the distributed binary. [S49]
- **GGUF specification:** part of the GGML project; check the repository license for the spec text.
- **Model weights:** separate license. Gemma models use Gemma terms; Llama models use the Llama community license; some models are Apache-2.0. Do not assume that a GGUF file is redistributable because the format is open.
- **Quantized model:** the quantization does not create a new license. The original model's terms still apply.

Before shipping a model file in the APK, in a download, or in a demo, record the model name, source URL, license, hash, and size. Lattice Edge does not bundle a model today; keep it that way unless the license review is complete.

## 8. Failure modes and guardrails

| Failure | Symptom | Guardrail |
|---|---|---|
| Truncated file | Load fails; native error | Size check, hash, import only from a trusted source |
| Wrong architecture | Load fails or produces nonsense | Show the model name and architecture; do not auto-load unknown files |
| No chat template | Generic prompt may be wrong | Detect `formatChat == null`; show a note; prefer models with a template |
| Context overflow | Prompt is truncated | Router fits history; log the trim count; keep the newest turns |
| KV cache exhaustion | Decode error | Cap generation to a fraction of the window; release on failure |
| OOM | App kill or load failure | Memory budget; one heavy engine; catch `OutOfMemoryError` at the boundary |
| mmap page-out | Slow replies under pressure | Measure; consider `load_mode`; do not guess |
| Thermal throttle | Decode slows over time | Monitor thermal status; shorten replies; release when idle |
| Stray marker | `<` or template text at the end | Keep the turn-marker filter; test each model family |
| No tools | Model cannot call `decide` | Say so in the UI; route tool turns to Gemma |
| Wrong tool execution | Text is treated as an action | Never parse free text into a side effect |
| Big-endian file | Header rejected | Keep the little-endian rule; improve the error |
| 16 KB page mismatch | Install or load failure | Keep `max-page-size=16384`; test on a 16 KB device |

## 9. Test plan

### 9.1 Unit and build checks

- `GgufEngineTest` passes.
- The native library builds for `arm64-v8a`.
- The APK contains `lib/arm64-v8a/liblattice_gguf.so`.
- The 16 KB alignment check passes.
- A malformed header, an HTML file, and a truncated file are rejected.
- A model with a chat template uses it; a model without one falls back and logs the fact.

### 9.2 Device checks

1. Load a 3 to 4 GB Q4_K_M model on the Pixel 10.
2. Record cold load time and warm load time.
3. Send a short prompt, a 2K-token prompt, and an 8K-token prompt.
4. Record prefill and decode tokens/s.
5. Record peak memory and whether the app is killed.
6. Run for 30 minutes and record thermal status and battery.
7. Repeat with Gemma already loaded.
8. Repeat in private mode and airplane mode.
9. Check the stray `<` rate on 20 replies.
10. Compare answers with Gemma 4 E2B and Nano on the same 20 prompts.

### 9.3 Quality checks

- The model follows a short system instruction.
- The model stops at the right place.
- The model does not invent tool calls.
- The model handles the user's languages.
- The model's answers are compared blind, not by the model that produced them.

### 9.4 Pass criteria

A GGUF lane is worth keeping if:

- it loads reliably;
- it answers within a usable time;
- it does not kill the app or evict Gemma too often;
- it is better than the alternative on at least one real task;
- its license is acceptable.

If it only loads, it is a demo, not a product path.

## 10. Open questions

1. What is the real decode speed on the Pixel 10 for a 3B to 4B Q4_K_M model?
2. How much memory does the 8K context add?
3. Does mmap help or hurt under Android memory pressure?
4. Does KleidiAI improve this phone's quantized matmul?
5. Does a newer llama.cpp pin change anything measurable?
6. Is the stray `<` a model, template, or stop-token bug?
7. Can GGUF be a reliable fallback when Gemma fails, or does the cold load make it useless?
8. Does a GGUF model ever beat Gemma 4 E2B on a task the user cares about?
9. Is a PC `llama-server` node worth the extra auth and privacy work?
10. Which model licenses are acceptable for the user's distribution plan?

## 11. Sources

- **S41** — [GGUF specification](https://github.com/ggml-org/ggml/blob/master/docs/gguf.md), GGML project. Format v3, layout, metadata, alignment, endianness.
- **S42** — [llama.cpp build guide](https://github.com/ggml-org/llama.cpp/blob/master/docs/build.md), including Android and KleidiAI. Accessed 2026-12-13.
- **S43** — [llama.cpp Android guide](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md). Android binding, NDK build, Termux. Accessed 2026-12-13.
- **S44** — [llama.cpp quantize](https://github.com/ggml-org/llama.cpp/blob/master/tools/quantize/README.md). Quant types, sizes, perplexity, imatrix. Accessed 2026-12-13.
- **S45** — [Hugging Face GGUF](https://huggingface.co/docs/hub/en/gguf). Format purpose and quant type descriptions.
- **S46** — [llama.cpp v1.0.0](https://github.com/ggml-org/llama.cpp/releases/tag/v1.0.0), 2026-11-13.
- **S47** — [llama.cpp b13104](https://github.com/ggml-org/llama.cpp/releases/tag/b13104), 2026-12-09.
- **S48** — [llama.cpp OpenCL backend](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md). Android Adreno support table.
- **S49** — [llama.cpp license](https://github.com/ggml-org/llama.cpp/blob/master/LICENSE), MIT.
- **S50** — [Android 16 KB page sizes](https://developer.android.com/guide/practices/page-sizes). Native library alignment and Play requirement.
- **Repo evidence** — `lattice-edge` at commit `409d21e`: `app/src/main/cpp/CMakeLists.txt`, `app/src/main/cpp/lattice_gguf.cpp`, `app/src/main/kotlin/dev/lattice/edge/engine/GgufEngine.kt`, `core/src/main/kotlin/dev/lattice/edge/router/Router.kt`, `docs/device-update.md`.

## 12. What would change this recommendation

- A Pixel 10 benchmark shows GGUF decode is fast enough for daily chat.
- KleidiAI or a newer pin gives a large, repeatable speedup.
- A Vulkan or OpenCL backend works on Tensor G5 without crashes or heat.
- GGUF gains a safe, tested tool-calling path.
- A model that the user needs is only available as GGUF.
- The PC node becomes a real product requirement.

Until then, GGUF is a useful second local runtime. It is not the center of Lattice Edge.
