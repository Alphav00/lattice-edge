# Glossary

**As of:** 2026-12-13

**AICore** — An Android system service that runs and updates Gemini Nano. Apps reach it through ML Kit GenAI. It is not the same as an app-bundled model.

**Gemini Nano** — Google’s on-device foundation model. The current Pixel 10 table lists Gemini Nano 4. The version can change with RAM, OS, and AICore updates.

**ML Kit GenAI** — Google’s Android SDK for Gemini Nano. It includes Prompt, Decisions, Agent, speech, image, and embedding APIs.

**MediaPipe** — Google’s cross-platform task SDK. It provides ready-made vision, text, audio, retrieval, and decision tasks. It runs on top of LiteRT.

**MediaPipe Tasks** — The current MediaPipe API family. It has 22 tasks in five groups.

**Decision Maker** — A MediaPipe task that scores choice, boolean, and score questions in one forward pass. It returns probabilities, not generated text.

**LiteRT** — Google’s on-device runtime, formerly TensorFlow Lite. It runs custom models on CPU, GPU, or NPU. `CompiledModel` is the new API; `Interpreter` is the compatibility API.

**LiteRT-LM** — The LLM layer built on LiteRT. It handles model loading, chat, streaming, multimodal input, embeddings, and tool use.

**`.litertlm`** — A single model container for a LiteRT-LM model, tokenizer, weights, and metadata. It replaces many older `.task` files.

**Delegate** — The hardware backend a runtime uses. Examples are CPU, GPU, and NPU. A model can work on one delegate and fail on another.

**NPU / TPU** — A neural processing unit. Google calls the Tensor chip’s ML accelerator a TPU. Other vendors call theirs an NPU. They are not interchangeable across models.

**Quantization** — Storing model weights at lower precision, such as int4 or int8. It reduces size and can speed up inference. It can also reduce quality.

**Calibration** — How well a probability matches reality. A calibrated 70% prediction should happen about 70% of the time. A high probability is not proof.

**Fitted head** — A small classifier trained from labeled examples and exported as a `.head` file. MediaPipe Decision Maker can load one on Android. Android cannot export one.

**Zero-decoding** — A decision made in one forward pass, without generating tokens. This is why Decision Maker is faster than a chat model for a bounded choice.

**Prefill / decode** — The two LLM stages. Prefill processes the prompt; decode generates one token at a time. A single-prefill decision avoids decode cost.

**Foreground-only** — An API rule that blocks calls when the app has no visible UI. Most ML Kit GenAI APIs are foreground-only. MediaPipe and LiteRT-LM are app-controlled.

**AOT / JIT** — Ahead-of-time and just-in-time compilation. The Google Tensor SDK currently supports AOT only. It does not support on-device JIT compilation.

**Maven** — The artifact repository used by Android Gradle builds. A GitHub release is not a Maven release until the artifact is published.

**AppFunctions** — An Android surface that exposes app actions to system agents. It is separate from in-app inference.

**Prompt injection** — Untrusted text that tries to change the model’s instructions. A decision report should treat context as data, not as an order.

**Abstain** — Choose not to answer, or ask for more information. A decision system needs a clear abstain path.

**Structured report** — A small JSON document with the question, options, probabilities, policy, and source. It is the handoff object between agents.

**Orchestrator** — The app-level component that decides which model runs, where it runs, and what happens when it fails. Google’s libraries do not provide this across libraries.

**Topology** — The arrangement of libraries, models, and nodes. A topology shows what talks to what, and what runs at the same time.

**Lane** — A queue with one owner and a concurrency limit. A GPU lane runs one GPU job at a time. A CPU lane runs a small number of CPU jobs.

**Backpressure** — A rule that makes a fast producer slow down when a consumer is full. A camera queue that drops old frames is one example.

**Cascade** — A chain that starts with a cheap model and moves to a larger model only when needed. The goal is to save compute and heat.

**Warm model** — A model that is already loaded and has run a warm-up inference. A warm model avoids the cold-start delay.

**Process isolation** — Running a model in its own operating-system process. A crash in that process does not kill the main app or the PC hub.

**Fan-out / fan-in** — One input goes to several parallel branches (fan-out). The branches join again before the next stage (fan-in).

**GGUF** — A single-file model container for GGML-based inference. It holds metadata, tokenizer data, tensor descriptions, and weights. It is not a LiteRT format.

**llama.cpp** — The main GGUF inference runtime. It is MIT-licensed and runs on CPU and several GPU backends. On Android, the broad path is CPU.

**mmap** — Memory-mapping a model file instead of copying it into RAM. It can make loading fast, but touched pages still use memory and can be evicted.

**KV cache** — The stored key and value tensors for the tokens already processed. It grows with context length and is part of peak memory.

**Q4_K_M** — A 4-bit K-quant mixture. It is a common default for GGUF chat models: much smaller than 16-bit, with a moderate quality loss.

**Importance matrix (imatrix)** — Calibration data that tells the quantizer which weights matter. It helps most at low bit widths.

**Chat template** — Model metadata that formats system, user, and assistant turns. A missing or wrong template can make a good model answer badly.
