# Library Topology and Orchestration

**As of:** 2026-12-13

**Scope:** Android and a designated PC node. The PC can be Linux, macOS, or Windows.

**Status:** Design analysis. The library facts are from official Google docs. The topology, queues, budgets, and policies are proposals. They are not vendor guarantees.

## 1. The main finding

Google gives us strong parts, but no conductor.

- **MediaPipe Tasks** gives prebuilt pipelines. One task is one model-backed pipeline.
- **MediaPipe Framework** gives a custom graph engine, but it is lower-level C++ work.
- **LiteRT** runs one compiled model. It does not schedule a workflow.
- **LiteRT-LM** runs one engine and many conversations. It does not schedule other models.
- **ML Kit GenAI** is a system service. It is foreground-first and quota-limited.
- **llama.cpp** runs GGUF models. It is a separate runtime with a separate model format, memory budget, and backend set.
- **Android** gives us coroutines, WorkManager, foreground services, thermal status, and memory callbacks. It does not know which model should run.

So the app must own the **orchestrator**: the part that decides what runs, where, when, and with what fallback.

This is the central design rule:

> Use one app-level orchestrator. Treat each Google library as a stage with its own lifecycle. Do not expect one library to schedule the others.

## 2. Status labels

| Label | Meaning |
|---|---|
| **Confirmed** | Stated by an official Google page or API header. |
| **Proposed** | Our design choice. It needs a test on our devices. |
| **Unverified** | A report or estimate. It is not a controlled measurement. |

The PC node design is **Proposed**. The library behavior is **Confirmed** where a source is linked.

## 3. Library topology

```mermaid
flowchart TB
  O[App orchestrator<br/>policy, queues, budgets]

  subgraph A[Android node]
    T[MediaPipe Tasks<br/>vision, text, audio, retrieval, decision]
    F[MediaPipe Framework<br/>custom C++ graph]
    R[LiteRT CompiledModel<br/>custom model]
    L[LiteRT-LM<br/>engine and conversations]
    M[ML Kit GenAI<br/>AICore and Gemini Nano]
    GG[GGUF / llama.cpp<br/>CPU fallback]
  end

  subgraph P[PC node]
    PT[MediaPipe Python<br/>task pipelines]
    PF[MediaPipe Framework C++<br/>custom graphs]
    PR[LiteRT C++ or Python<br/>custom model]
    PL[LiteRT-LM C++ or Python<br/>engine and conversations]
    PGG[llama.cpp server<br/>larger GGUF models]
    MR[Model registry<br/>conversion, benchmark, evaluation]
  end

  O --> T
  O --> F
  O --> R
  O --> L
  O --> M
  O --> GG
  O --> PT
  O --> PF
  O --> PR
  O --> PL
  O --> PGG

  T --> LR[LiteRT runtime]
  R --> LR
  L --> LR
  M --> AC[AICore and Gemini Nano]
```

### 3.1 Layer map

| Layer | Android | PC | Job |
|---|---|---|---|
| **Task layer** | MediaPipe Tasks 1.3.0 | MediaPipe Tasks Python | Ready-made perception, text, audio, retrieval, and decision pipelines |
| **Custom graph** | MediaPipe Framework C++ | MediaPipe Framework C++ | Timestamped multi-stream graphs and custom calculators |
| **Model runtime** | LiteRT 2.4.2 `CompiledModel` | LiteRT C++ or Python | One model, explicit input/output buffers, CPU/GPU/NPU |
| **LLM runtime** | LiteRT-LM 0.20.1 | LiteRT-LM C++/Python/JVM | Engine, conversations, streaming, tools, vision, audio |
| **GGUF runtime** | llama.cpp (CPU only in Lattice Edge) | llama.cpp with CPU/CUDA/Metal/Vulkan | One model and one context per process; separate model format and memory budget |
| **System model** | ML Kit GenAI and AICore | Not available | Gemini Nano without shipping weights |
| **Control** | Coroutines, WorkManager, foreground service | App process, queues, process pool | Admission, priority, cancellation, fallback |
| **Model ops** | Asset or download cache | Registry, conversion, benchmark | Version, hash, license, input contract |
| **Observability** | Perfetto, benchmark, `dumpsys` | Traces, benchmark, system counters | Latency, memory, heat, drops, fallback |

### 3.2 What each library can and cannot do

| Capability | MediaPipe Tasks | MediaPipe Framework | LiteRT | LiteRT-LM | ML Kit GenAI |
|---|---|---|---|---|---|
| Sequential stages | Yes, in app code | Yes, in a graph | One model only | One conversation flow | One request at a time |
| Parallel stages | Yes, separate task objects | Yes, graph branches | Separate models or threads | Conversations exist, but serialize decode | No general parallelism |
| Custom preprocessing | Limited to task inputs | Yes, custom calculators | Yes, in app code or model | Yes, content parts | Limited |
| Custom multi-model graph | No, use Framework | Yes | No | No | No |
| Background work | App-controlled | App-controlled | App-controlled | App-controlled | Foreground only |
| PC support | Yes, Python | Yes, C++ | Yes, C++/Python | Yes, C++/Python/JVM | No |
| Accelerator | CPU or GPU | CPU or GPU | CPU, GPU, NPU | CPU, GPU, NPU | AICore-managed |

**Important:** “Combine tasks freely” in the MediaPipe docs means app-level composition. It does not mean one shared graph. Each task has its own model, delegate, and lifecycle.

**GGUF lane:** GGUF is not a LiteRT backend. It is a separate container read by llama.cpp. On the phone, put it on the CPU lane and treat it as a text-only fallback. Do not run it beside a large LiteRT-LM model unless the memory budget says both fit. On the PC, llama.cpp can be a heavy worker, but it needs its own auth, queue, and privacy rule. The full analysis is in `GGUF.md`.

## 4. Execution topologies

There are five useful arrangements. Pick one per product mode. Do not mix them without a policy.

### Topology A: Phone-only

```mermaid
flowchart LR
  C[Camera or microphone] --> P[MediaPipe task]
  P --> D[Decision Maker]
  D --> A[Action]
  D -. low confidence .-> U[Ask the user]
```

**Use when:** latency, privacy, or offline use is the priority.

**Strengths:** no network; no PC dependency; data stays on the phone; simple failure model.

**Limits:** about 8.5–9 GB of usable RAM on the base Pixel 10 (reported); heat; one GPU/NPU; large LLM is tight.

**Best fit:** fast perception, bounded decisions, short generation, offline fallback.

### Topology B: Phone plus PC split

```mermaid
flowchart LR
  subgraph Phone
    C[Camera or microphone] --> P[MediaPipe task]
    P --> D[Decision Maker]
    D --> A[Action]
  end
  subgraph PC
    G[Gateway] --> Q[Job queue]
    Q --> H[Heavy LiteRT-LM]
    Q --> E[Embedding or batch model]
    H --> G
    E --> G
  end
  P -- ROI or features --> G
  G -- result --> D
```

**Use when:** the phone must stay fast, but the PC has more memory or a larger model.

**Strengths:** phone handles capture and fast decisions; PC handles heavy generation, large embeddings, and batch work.

**Limits:** network latency; privacy boundary; PC must be available; result can be stale.

**Best fit:** hard cases, long-form generation, large retrieval index, offline batch at home or office.

### Topology C: PC hub with many phones

```mermaid
flowchart LR
  P1[Phone 1] --> H[PC hub]
  P2[Phone 2] --> H
  P3[Phone 3] --> H
  H --> Q[Priority queues]
  Q --> W1[LLM worker 1]
  Q --> W2[Vision worker]
  Q --> W3[Batch worker]
  W1 --> H
  W2 --> H
  W3 --> H
```

**Use when:** several devices send work to one computer, or one computer runs a shared model service on a local network.

**Strengths:** central model registry; shared cache; batch efficiency; easier observability.

**Limits:** single point of failure; network congestion; fairness; data retention risk.

**Best fit:** lab, studio, home server, or a fixed installation. Not a good default for a mobile companion.

### Topology D: Custom MediaPipe graph

```mermaid
flowchart LR
  V[Video stream] --> G[MediaPipe graph]
  A[Audio stream] --> G
  G --> N1[Detector]
  G --> N2[Tracker]
  N1 --> N3[Fusion]
  N2 --> N3
  N3 --> O[Decision or action]
```

**Use when:** stages must share timestamps, streams, and GPU buffers inside one graph.

**Strengths:** in-graph synchronization; pipeline parallelism; custom C++ calculators; one graph owns the lifecycle.

**Limits:** C++ build cost; custom calculators; harder debugging; not the same API as MediaPipe Tasks.

**Best fit:** real-time multimodal perception where app-level copying would be too slow.

### Topology E: Batch pipeline on the PC

```mermaid
flowchart LR
  I[Input folder or queue] --> B[Batch loader]
  B --> W1[Worker 1]
  B --> W2[Worker 2]
  B --> W3[Worker 3]
  W1 --> R[Result store]
  W2 --> R
  W3 --> R
```

**Use when:** many independent items need throughput, not interactive latency.

**Strengths:** process isolation; multiple GPUs or CPU workers; large batches; retries.

**Limits:** latency per item; memory; model load per process; no real-time feedback.

**Best fit:** embedding a document set, evaluating a model, labeling a dataset, or precomputing a cache.

## 5. Sequential patterns

### 5.1 Typed chain

A chain has one direction and one contract per stage.

```text
capture -> preprocess -> perceive -> decide -> generate -> act
```

Rules:

1. Each stage has a typed input and output.
2. Each stage has a deadline.
3. Each stage has a fallback.
4. Each result carries the model version and backend.
5. A failure does not silently pass the previous result forward.

Why: the chain is easy to test. It is also easy to see which stage caused a bad action.

### 5.2 Cascade

Run the cheap model first. Escalate only when needed.

```text
rules -> small decision model -> large decision model -> LLM -> user
```

Example:

- A deterministic rule handles obvious cases.
- MediaPipe Decision Maker 270M handles normal cases.
- 440M or 740M handles hard cases.
- LiteRT-LM writes an explanation or a plan only when the decision is uncertain.
- The user is asked when confidence is below the product threshold.

Why: most inputs do not need the largest model. The cascade saves memory, heat, and battery.

Risk: a bad threshold sends hard cases to the cheap path. Measure accuracy and calibration by bucket.

### 5.3 Prefetch and warm-up

Load and warm the model before the user needs it.

- Load the decision model at app start, or when the screen opens.
- Run one dummy inference to compile GPU shaders.
- Load the LLM only when the user opens a chat or requests generation.
- Keep a small model warm. Keep a large model warm only if the product needs it.

Why: LiteRT-LM says engine load can take up to 10 seconds. A cold load is a product failure, not a loading spinner.

### 5.4 Model pool

A pool keeps one warm instance per model.

| Model | Max warm instances | Reason |
|---|---|---|
| Decision Maker 270M/440M | 1 | Small; keep warm |
| Decision Maker 740M | 1 | Larger; unload on pressure |
| LiteRT-LM E2B | 1 | Large; one active decode |
| LiteRT vision model | 1–2 | GPU/NPU contention |
| ML Kit Decisions | 0 (system-managed) | AICore owns the model |

Do not load a new copy per request. That is the most common way to lose a second on every call.

### 5.5 Retry with a different backend

```text
GPU -> CPU -> smaller model -> rule -> user
```

Catch creation failure, not only inference failure. A GPU delegate can fail before the first run.

## 6. Concurrent patterns

### 6.1 Fan-out and fan-in

```mermaid
flowchart LR
  C[Camera] --> V[Vision branch]
  M[Mic] --> A[Audio branch]
  X[Text or context] --> T[Text branch]
  V --> J[Join by timestamp]
  A --> J
  T --> J
  J --> D[Decision]
  D --> Act[Action]
```

Rules:

1. Each branch has its own input and output.
2. Each branch has a timestamp.
3. The join waits for the branches it needs, not all branches.
4. A late branch does not block a fast decision unless the policy says so.
5. A failed branch is marked missing, not silently empty.

Why: vision, audio, and text are independent. Running them in parallel lowers latency. But they compete for the same CPU, GPU, and memory.

### 6.2 Pipeline parallelism

Overlap stages across frames or requests.

```text
frame N:   preprocess -> inference -> postprocess
frame N+1:              preprocess -> inference -> postprocess
```

On Android, this is useful for CPU preprocessing and GPU inference. The GPU can work on frame N while the CPU prepares frame N+1.

Rules:

- Use a double buffer.
- Drop stale frames.
- Bound the queue to one or two frames.
- Do not let the queue grow without limit.

Why: camera input arrives faster than a large model can process it. A full queue adds latency and memory. A latest-wins queue keeps the result fresh.

### 6.3 Data parallelism on the PC

Use multiple worker processes for independent items.

```text
queue -> worker 1 (GPU 0)
      -> worker 2 (GPU 1)
      -> worker 3 (CPU)
```

Rules:

- One process per model and accelerator.
- Do not share one LiteRT-LM engine across processes.
- Do not assume Python threads speed up native inference.
- Cap workers by memory, not only by CPU count.
- Put a bounded queue in front.

Why: process isolation is the simplest way to get true parallel LLM decode. One process crash does not kill the hub.

### 6.4 Speculative work

Start a likely next stage before the current stage finishes.

Example: while the decision model scores options, prefetch the LLM context or the next image crop. Cancel the work if the decision does not need it.

Why: hides latency. Risk: wasted compute and memory. Use only when the next step is likely and cancellation is cheap.

### 6.5 Background indexing

Use WorkManager for deferrable work that can wait for charging, idle, or network.

Examples:

- Build an embedding index.
- Precompute image features.
- Clean the model cache.
- Upload evaluation results.

Do not use WorkManager for an interactive decision. The system can defer or interrupt it.

## 7. The scheduler

The scheduler is the core of the topology. It owns four things: admission, priority, placement, and fallback. The lane model below is **Proposed**. The accelerator limits behind it are official.

### 7.1 Lanes

| Lane | Concurrency | Work | Rule |
|---|---|---|---|
| **GPU lane** | 1 | MediaPipe GPU tasks, LiteRT GPU, LiteRT-LM GPU | One owner at a time |
| **NPU lane** | 1 | LiteRT NPU, LiteRT-LM NPU, Tensor SDK | Serialize unless the vendor proves otherwise |
| **CPU lane** | 2–4 | Preprocess, postprocess, small models | Cap total threads; leave room for UI and audio |
| **IO lane** | 8–16 | Disk, network, model download | Do not run inference here |
| **Background lane** | 1 | Indexing, cache cleanup, evaluation | Pause on heat, low battery, or foreground work |

The GPU and NPU lanes are the important ones. A phone has one GPU and one NPU. Two models that both want it will contend, even if they are in different libraries.

### 7.2 Priority classes

| Class | Examples | Deadline | Preemptible |
|---|---|---|---|
| **P0 Interactive** | Camera frame, wake word, tap response | Product-defined, often <100 ms | No |
| **P1 User-visible** | Chat reply, explanation, summary | First token fast; full answer can stream | Only by P0 |
| **P2 Background** | Indexing, embedding batch, cache warm | Minutes | Yes |

Rules:

- P0 never waits behind P1 or P2 on the same lane.
- P1 generation can be cancelled when the user leaves.
- P2 pauses when the phone is hot, low on battery, or under memory pressure.
- A P1 request does not start a second LLM decode on the same engine.

### 7.3 Queues

| Queue | Bound | Overflow policy | Why |
|---|---|---|---|
| Camera frames | 1 | Drop oldest | Freshness beats completeness |
| Audio chunks | 2–4 | Drop oldest | Keep real-time feel |
| Decisions | 8 | Reject or coalesce | Do not build a latency backlog |
| Generations | 1–2 per user | Cancel previous | A user does not need two answers at once |
| PC jobs | 32–128 | Reject with retry | Protect the hub |
| Background jobs | 1 | Defer | WorkManager can wait |

A bounded queue is a safety valve. An unbounded queue is a memory leak with a schedule.

### 7.4 Admission control

Before a job starts, check:

1. Is the model loaded and warm?
2. Is the required lane free?
3. Is there enough memory for the model, buffers, and KV cache?
4. Is the device too hot?
5. Is the battery too low for this class?
6. Is the PC reachable, if the job needs it?
7. Is the model version allowed by policy?

If any answer is no, use the fallback. Do not queue a job that cannot finish.

### 7.5 Backpressure

Backpressure means the slow stage tells the fast stage to slow down.

- Camera: keep the newest frame; drop the rest.
- Audio: keep a short rolling buffer; drop old chunks.
- LLM: stream tokens; stop when the user leaves.
- PC: return a “busy” response; do not accept unlimited work.
- Batch: pause the producer when the queue is full.

### 7.6 Model state machine

```mermaid
stateDiagram-v2
  [*] --> Unloaded
  Unloaded --> Loading: request
  Loading --> Warming: loaded
  Warming --> Ready: warm-up done
  Ready --> Busy: job
  Busy --> Ready: done
  Ready --> Cooling: thermal high
  Cooling --> Ready: cool enough
  Ready --> Unloading: memory low or idle
  Unloading --> Unloaded: closed
  Loading --> Failed: error
  Busy --> Failed: error
  Failed --> Unloading: cleanup
```

Rules:

- `Loading` and `Warming` are visible states. Do not pretend the model is ready.
- `Busy` is single-owner per model.
- `Cooling` can reduce frame rate or move work to the PC.
- `Failed` closes all buffers and conversations before retry.
- `Unloading` closes in order: conversation, engine, output buffers, input buffers, model.

## 8. Accelerator and memory management

### 8.1 GPU rules

- Use one GPU lane. Do not run MediaPipe GPU and LiteRT-LM GPU at the same time without a scheduler.
- Create the GPU model on the thread that will own it. The LiteRT GPU delegate for `Interpreter` must run on the thread where it was created.
- Google’s LiteRT sample guidance uses one single-thread executor per `CompiledModel`.
- `model.run` can enqueue GPU work and return before the GPU finishes. Measure the readback too, not only the call.
- Warm up once. First-run shader compilation is not steady-state latency.
- Keep zero-copy for C++/GL/OpenCL paths. In Kotlin, reuse `TensorBuffer` objects and avoid per-frame allocation.
- Use RGBA input when the camera can provide it. GPU work is efficient in 4-channel blocks.

### 8.2 NPU rules

- Serialize NPU creation. The LiteRT C API says concurrent NPU creation is not verified.
- Use a model that the vendor lists for the SoC. A model that runs on the GPU is not automatically an NPU model.
- Test the exact `.litertlm` or `.tflite` file, not only the model family.
- Keep a CPU or GPU fallback.
- Treat NPU speed claims as unverified until measured on our phone.

### 8.3 CPU rules

- Set a thread budget. Do not let every model use every core.
- Use `Dispatchers.Default.limitedParallelism(n)` for CPU-bound Kotlin work.
- MediaPipe `IMAGE`, `VIDEO`, and `AUDIO_CLIPS` calls block the caller. Run them on a background executor. Live-stream callbacks arrive on a background thread.
- Use `Dispatchers.IO` for disk and network only.
- Do not run preprocessing on the main thread.
- Leave at least one core for the UI, audio, and the system.
- On the PC, use processes for CPU-heavy models. Python threads are not a fix for the GIL.

### 8.4 Memory budget

The base Pixel 10 has 12 GB, but reports say about 3–3.5 GB is reserved for AICore and the TPU. Plan for about 8.5–9 GB for apps.

A planning budget:

| Item | Budget |
|---|---|
| Android, app, UI, camera | 2.5–3.5 GB |
| Decision model 270M/440M | 0.2–0.4 GB |
| Decision model 740M | 0.5 GB |
| LiteRT-LM E2B | 2.6 GB |
| KV cache and runtime | 0.5–1.5 GB |
| Headroom | 1 GB |

This is a **Proposed** budget, not a measurement. It shows why a 740M decision model plus E2B is tight on the base phone.

Rules:

- Keep one large LLM at most.
- Unload the large model when the user leaves the chat.
- Keep the small decision model warm.
- Use `onTrimMemory` to release caches and unload non-critical models.
- Watch native heap and graphics memory, not only Java heap.
- Leave headroom for the camera pipeline and the keyboard.

### 8.5 Thermal and power

Android gives `PowerManager.getCurrentThermalStatus()` and thermal listeners. Use them.

Proposed policy:

| Thermal status | Action |
|---|---|
| NONE or LIGHT | Normal |
| MODERATE | Lower camera FPS; pause P2; prefer the small model |
| SEVERE | Stop LLM generation; keep the fast decision path |
| CRITICAL or worse | Stop heavy inference; use rules or ask the user |

Also:

- Pause background indexing when the battery is low.
- Use WorkManager charging and idle constraints for batch work.
- Do not keep a 3.65 GB model warm all day without a product reason.
- Measure tokens per second over 20–30 minutes, not one prompt.

## 9. Data movement

### 9.1 On the phone

- Use `MPImage`, `Bitmap`, `TensorBuffer`, and `ByteBuffer` directly. Avoid extra copies.
- Crop to the region of interest before you send data to a model.
- Downscale to the model input size. Do not feed a 4K frame to a 224×224 model.
- Reuse buffers. Allocate once per model, not once per frame.
- Keep images in GPU memory when the next stage is also on the GPU.
- Release buffers before the model.

### 9.2 Phone to PC

Send the smallest useful payload:

| Payload | Prefer | Avoid |
|---|---|---|
| Frame | ROI crop, compressed image, or embedding | Full 4K frame |
| Audio | 16 kHz mono chunk or transcript | Raw stereo stream |
| Text | UTF-8 JSON | Base64 inside JSON |
| Embedding | Float16 or quantized vector | Float32 if not needed |
| Result | Small JSON with confidence and version | Full model output log |

Rules:

- Use the local network. Do not expose the PC to the public internet by default.
- Pair the phone and PC. Use TLS and a short-lived token.
- Put a request ID and a timestamp on every message.
- Set a deadline. A late result is a failure.
- Send the model version in the response.
- Delete raw frames after the result.
- Ask for consent before camera or audio leaves the phone.

### 9.3 Caching

Cache results by:

- input hash;
- model ID and version;
- preprocessing version;
- backend;
- prompt or question version.

Invalidate the cache when any of these change. A cache hit is cheap. A stale decision is expensive.

## 10. Android versus PC placement

| Stage | Android | PC | Default |
|---|---|---|---|
| Camera and microphone capture | Yes | No | Phone |
| Preprocess | Yes | Yes | Phone for live input |
| Perception | MediaPipe CPU/GPU | MediaPipe Python or C++ | Phone for real time; PC for batch |
| Fast decision | MediaPipe Decision Maker | MediaPipe Python | Phone |
| System model decision | ML Kit Decisions (alpha) | Not available | Phone, test only |
| Open-ended generation | LiteRT-LM E2B | LiteRT-LM E4B or larger | Phone for privacy/offline; PC for quality |
| Portable GGUF model | llama.cpp CPU, last fallback | llama.cpp CPU/CUDA/Metal | Phone only when a specific model is needed; PC for large models |
| Large embedding index | Small local index | Large index and batch | PC |
| Action | Yes | No | Phone |
| Model registry and evaluation | No | Yes | PC |
| Fine-tuning and conversion | No | Yes | PC |

### 10.1 What the PC can do that the phone cannot

- Hold a larger model in memory.
- Run several model processes in parallel.
- Batch many independent items.
- Keep a large embedding index.
- Run conversion, quantization, and evaluation.
- Stay cool for a long job.
- Keep a model warm without hurting a phone battery.

### 10.2 What the phone can do that the PC cannot

- Run ML Kit GenAI and AICore.
- Use the phone camera, microphone, and sensors with low latency.
- Keep data on the device.
- Work offline.
- Act on the user’s current context.

### 10.3 Other stacks on the PC

LiteRT’s desktop GPU path uses Metal on macOS and WebGPU on Linux and Windows. It is not a CUDA path. If the PC has an NVIDIA GPU and we need CUDA, ONNX Runtime or a native CUDA stack may fit better. llama.cpp is the direct GGUF path and has CUDA, Metal, Vulkan, and CPU backends. Use another stack only for a concrete gap. Keep the phone path Google-native so the local fallback stays simple, and use llama.cpp on the PC only for models that the Google path cannot run.

### 10.4 The PC is a node, not the center

Do not make the PC a hard dependency for a mobile companion.

- If the PC is offline, the phone must still make a fast decision.
- If the network is slow, the phone must not wait.
- If the PC model fails, the phone must fall back.
- If the user is away from the LAN, the phone must work.

The PC is an optional heavy worker and coordinator. The phone is the edge.

## 11. Reference architecture for Lattice Edge

This is a **Proposed** starting point.

```mermaid
flowchart TB
  subgraph Phone[Android app]
    C[Camera and mic] --> MP[MediaPipe tasks]
    MP --> DM[Decision Maker 270M/440M]
    DM --> P[Policy]
    P --> A[Action]
    P --> L[LiteRT-LM E2B on demand]
    L --> P
    P --> M[ML Kit Decisions alpha test]
  end

  subgraph PC[PC node]
    G[Gateway] --> Q[Queue]
    Q --> W[LiteRT-LM E4B worker]
    Q --> E[Embedding worker]
    Q --> B[Batch and eval worker]
    W --> G
    E --> G
    B --> G
  end

  P -- hard case, user allows --> G
  G -- result with confidence --> P
```

### 11.1 Local path

1. Capture a frame or audio chunk.
2. Run MediaPipe perception on the phone.
3. Run MediaPipe Decision Maker on a small, warm model.
4. If confidence is high, act.
5. If confidence is low, ask the user or send the case to the PC.
6. If the PC is unavailable, use a rule or the local LLM.

### 11.2 PC path

1. The phone sends a request ID, a small payload, a deadline, and a privacy flag.
2. The PC gateway checks auth, model version, and queue depth.
3. The queue assigns the job to a worker.
4. The worker runs one model, one active decode.
5. The result returns with model version, backend, confidence, and latency.
6. The phone validates the result and applies its own policy.

### 11.3 Rules

- The phone owns the final action.
- The PC does not silently change the decision policy.
- The PC returns a result, not an order.
- The phone can reject a late or low-confidence result.
- Every path has a local fallback.

## 12. Request and result contract

A small, typed message keeps the system testable.

```json
{
  "request_id": "uuid",
  "timestamp_ms": 0,
  "source": "phone",
  "stage": "decision",
  "model_id": "decision-maker-440m",
  "model_version": "1.3.0",
  "input_ref": "cache://frame/123",
  "deadline_ms": 250,
  "priority": "P1",
  "privacy": "local_only",
  "options": ["act", "ask", "wait"]
}
```

```json
{
  "request_id": "uuid",
  "model_id": "decision-maker-440m",
  "model_version": "1.3.0",
  "backend": "cpu",
  "output": {"choice": "act", "probability": 0.82},
  "confidence": 0.82,
  "latency_ms": 140,
  "fallback": false,
  "error": null
}
```

Rules:

- The model version is part of the result.
- `privacy` is checked before any network send.
- `deadline_ms` is a hard limit, not a hope.
- `fallback` is explicit.
- No raw frame is stored in the result.

## 13. Failure handling

| Failure | First response | Second response |
|---|---|---|
| GPU model fails to create | CPU | Smaller model |
| NPU model fails | GPU | CPU |
| LiteRT-LM load fails | CPU | Ask user or use rule |
| LLM decode is too slow | Cancel | Use a shorter answer |
| PC offline | Local model | Rule or ask user |
| PC timeout | Local model | Return a partial result |
| AICore unavailable | MediaPipe Decision Maker | Rule |
| AICore quota `BUSY` | Queue or local | Ask user |
| Low memory | Unload LLM | Use small model |
| Thermal `SEVERE` | Stop LLM | Fast decision only |
| Model download fails | Keep old model | Retry on Wi-Fi |
| 16 KB packaging failure | Fix the AAR | Block release |

Do not hide a fallback. Put it in the result and in the UI when it changes quality.

## 14. Observability

Measure per stage:

- queue wait time;
- model load time;
- warm-up time;
- prefill time;
- first-token time;
- decode tokens per second;
- p50 and p95 end-to-end latency;
- dropped frames;
- memory: Java heap, native heap, graphics;
- thermal status and surface temperature;
- battery drop per 100 decisions;
- fallback count;
- accuracy and calibration on a labeled set.

Tools:

- Android Studio Profiler and Perfetto;
- LiteRT `benchmark_model`;
- LiteRT-LM benchmark;
- `adb shell dumpsys meminfo`;
- `adb shell dumpsys thermalservice`;
- a simple trace ID across phone and PC.

A result without a backend and model version is not debuggable.

## 15. Anti-patterns

1. One large LLM for every task.
2. Loading a model per request.
3. Running two GPU models at the same time without a lane owner.
4. Running AICore work in the background.
5. Sending full camera frames to the PC for a small model.
6. Unbounded queues.
7. No fallback when the PC is offline.
8. Treating an alpha API as production.
9. Mixing old TensorFlow Lite and new LiteRT GPU packages.
10. Measuring only the model call, not readback, memory, and heat.
11. Keeping a 3.65 GB model warm all day.
12. Using a GitHub tag as a Maven version.
13. Shipping without a release-build test.
14. Ignoring 16 KB page alignment.
15. Letting a stale camera frame drive a current action.

## 16. Decision checklist

Use this before adding a stage.

1. Is the stage latency-critical? Keep it on the phone.
2. Does it need the system model? Keep it on the phone.
3. Does it need a model larger than the phone budget? Put it on the PC.
4. Is the data sensitive? Keep it local unless the user consents.
5. Is the network reliable? If not, keep a local path.
6. Is it batch work? Put it on the PC.
7. Does it need a custom multi-stream graph? Use MediaPipe Framework.
8. Does it need a custom model? Use LiteRT.
9. Does it need open-ended language? Use LiteRT-LM.
10. Is it a new LLM project? Do not use MediaPipe LLM Inference.
11. Is it a bounded decision? Use MediaPipe Decision Maker first.
12. Is it a prototype of the system model? Try ML Kit Decisions, but keep a fallback.

## 17. Recommended defaults

1. **Phone local decision:** MediaPipe Decision Maker 270M or 440M, warm.
2. **Phone generation:** LiteRT-LM E2B, load on demand, CPU or GPU first.
3. **System model experiment:** ML Kit Decisions alpha, foreground only.
4. **PC heavy generation:** LiteRT-LM E4B or larger, one engine per process.
5. **PC batch:** LiteRT or MediaPipe Python workers, one model per process.
6. **Custom graph:** MediaPipe Framework only when app-level composition is too slow.
7. **Scheduler:** one GPU lane, one NPU lane, one active LLM decode per engine.
8. **Queues:** camera depth 1, decisions 8, generation 1–2, PC jobs bounded.
9. **Fallback:** GPU -> CPU -> smaller model -> rule -> user.
10. **Versions:** pin Maven artifacts; test the minified release build; check 16 KB.
11. **GGUF:** CPU-first, last local fallback, no tools. Measure before adding Vulkan, OpenCL, or KleidiAI.
12. **PC GGUF:** one llama.cpp server per heavy model, behind auth and a bounded queue; never in private mode.

## 18. Open questions

1. Real Pixel 10 p50/p95 for Decision Maker 270M, 440M, and 740M.
2. Real Pixel 10 p50/p95 for E2B on CPU, GPU, and NPU.
3. Memory when a 740M decision model and E2B are both warm.
4. Thermal curve over 30 minutes of mixed decisions and generation.
5. Battery cost per 100 decisions.
6. PC LAN round-trip time on a typical home network.
7. Quality gain from E4B on the PC versus E2B on the phone.
8. Crash rate with separate processes versus one process.
9. ML Kit Decisions quota behavior on the target phone.
10. Accuracy and calibration on our own labeled set.
11. Pixel 10 GGUF decode speed, peak memory, and heat for a 3B to 4B Q4_K_M model.
12. Whether a GGUF model beats Gemma 4 E2B on any real task.

## 19. Sources

These are the main sources used for this topology. Most are official Google pages. One is a device report. All were accessed on 2026-12-13.

### MediaPipe

- [Get started with MediaPipe Tasks](https://developers.google.com/edge/mediapipe/solutions/tasks)
- [MediaPipe Tasks for AI agents](https://developers.google.com/edge/mediapipe/solutions/agents)
- [MediaPipe setup for Android](https://developers.google.com/edge/mediapipe/solutions/setup_android)
- [MediaPipe Framework](https://developers.google.com/edge/mediapipe/framework)
- [MediaPipe graphs](https://developers.google.com/edge/mediapipe/framework/framework_concepts/graphs)
- [MediaPipe synchronization](https://developers.google.com/edge/mediapipe/framework/framework_concepts/synchronization)
- [MediaPipe real-time streams](https://developers.google.com/edge/mediapipe/framework/framework_concepts/realtime_streams)
- [MediaPipe Python setup](https://developers.google.com/edge/mediapipe/solutions/setup_python)

### LiteRT

- [LiteRT overview](https://developers.google.com/edge/litert/overview)
- [LiteRT for Android](https://ai.google.dev/edge/litert/android)
- [LiteRT CompiledModel Kotlin API](https://ai.google.dev/edge/litert/next/android_kotlin)
- [LiteRT GPU acceleration](https://developers.google.com/edge/litert/next/gpu)
- [LiteRT C API thread-safety notes](https://github.com/google-ai-edge/LiteRT/blob/main/litert/c/litert_compiled_model.h)
- [LiteRT benchmark CompiledModel](https://developers.google.com/edge/litert/next/benchmark)
- [LiteRT Python API](https://ai.google.dev/edge/litert/next/python)
- [LiteRT C++ API](https://ai.google.dev/edge/litert/next/cpp_sdk)

### LiteRT-LM

- [LiteRT-LM overview](https://developers.google.com/edge/litert-lm/overview)
- [LiteRT-LM Android Kotlin guide](https://ai.google.dev/edge/litert-lm/android)
- [LiteRT-LM API overview](https://developers.google.com/edge/litert-lm/api_overview)
- [LiteRT-LM Python API](https://developers.google.com/edge/litert-lm/python)
- [LiteRT-LM multiple conversations](https://github.com/google-ai-edge/LiteRT-LM/issues/1928)
- [LiteRT-LM concurrent conversation report](https://github.com/google-ai-edge/LiteRT-LM/issues/2807)

### GGUF and llama.cpp

- [GGUF specification](https://github.com/ggml-org/ggml/blob/master/docs/gguf.md)
- [llama.cpp build guide](https://github.com/ggml-org/llama.cpp/blob/master/docs/build.md)
- [llama.cpp Android guide](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md)
- [llama.cpp quantize](https://github.com/ggml-org/llama.cpp/blob/master/tools/quantize/README.md)
- [llama.cpp OpenCL backend](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md)

### ML Kit and Android

- [ML Kit GenAI overview](https://developers.google.com/ml-kit/genai)
- [ML Kit Decisions API](https://developers.google.com/ml-kit/genai/decision/android)
- [Android background tasks overview](https://developer.android.com/guide/background)
- [WorkManager long-running workers](https://developer.android.com/guide/background/persistent/how-to/long-running)
- [Android coroutines](https://developer.android.com/kotlin/coroutines)
- [PowerManager thermal status](https://developer.android.com/reference/android/os/PowerManager)
- [ComponentCallbacks2 onTrimMemory](https://developer.android.com/reference/android/content/ComponentCallbacks2)
- [Android 16 KB page sizes](https://developer.android.com/guide/practices/page-sizes)
- [Android Authority: Pixel 10 reserves about 3 GB of RAM for AI](https://www.androidauthority.com/pixel-10-ai-ram-use-3591327) — 2025-08-27. Report, not official spec.

## 20. Bottom line

The efficient design is not “run every model everywhere.”

It is:

- one orchestrator that knows the stage graph;
- one warm model per stage;
- one owner per accelerator;
- one active decode per LLM engine;
- bounded queues;
- a local fallback for every remote stage;
- a measured budget for memory, heat, and latency.

The phone should own capture, fast perception, fast decisions, and action. The PC should own heavy generation, large embeddings, batch work, and model operations. The phone must still work when the PC is gone.

GGUF is a second local text lane. Keep it CPU-first, last in the chain, and measured. It does not replace the Google stack; it covers the models that the Google stack cannot read.

That is the topology that survives real use.
