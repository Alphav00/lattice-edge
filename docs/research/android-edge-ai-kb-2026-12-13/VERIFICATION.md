# Verification and Critical Review

**As of:** 2026-12-13  
**Purpose:** State what is confirmed, what is inferred, what conflicts, and what is not safe to claim.

## 1. Method

I used this order:

1. Official Google documentation for the API and status.
2. Google Maven metadata for the published version.
3. Official GitHub release notes for the change and date.
4. Official model cards for size, modalities, and license.
5. Vendor blogs only for performance claims and roadmap.

I did not use a GitHub tag as proof of a Maven release. I did not use a vendor benchmark as proof of Pixel 10 performance. I did not use a secondary article as proof of an API shape.

## 2. Status labels

| Label | Rule |
|---|---|
| **Confirmed** | An official page, Maven metadata, or official release states it. |
| **Likely** | Multiple official signals support it, but one explicit statement is missing. |
| **Unverified** | Not checked, or only a secondary source. |
| **Conflict** | Official sources disagree. |
| **Deprecated** | Explicitly retired or replaced. |
| **Maintenance** | Still works, but no new features. |

## 3. Conflict register

### C1. MediaPipe 1.4.0 vs Maven 1.3.0

- GitHub has a 1.4.0 source release dated 2026-12-11.
- Google Maven metadata for `tasks-decision` and `tasks-vision` still lists 1.3.0.
- **Resolution:** use 1.3.0 for Android. Treat 1.4.0 as source-only until a Maven artifact appears.
- **Risk:** a build that uses a GitHub tag may not match the published Android libraries.

### C2. LiteRT 2.4.2 vs documentation table 2.4.1

- Maven metadata and GitHub show 2.4.2.
- The LiteRT Android guide table still shows 2.4.1.
- **Resolution:** use 2.4.2 for new work; note that the guide is one release behind.
- **Risk:** the guide may describe APIs that differ slightly from 2.4.2.

### C3. LiteRT-LM 0.20.2 vs Maven 0.20.1

- GitHub has 0.20.2 dated 2026-12-09.
- Maven still resolves 0.20.1.
- **Resolution:** use 0.20.1 unless you build from source for the Metal fix.
- **Risk:** a source build may behave differently from the published AAR.

### C4. Pixel 10 Nano 4 vs earlier nano-v3

- Current ML Kit device table lists Pixel 10 under Gemini Nano 4.
- An October 2025 Android Developers post said Pixel 10 ran nano-v3.
- **Resolution:** treat Nano 4 as current, but query `getBaseModelName()` at runtime.
- **Risk:** model version depends on RAM, OS, and AICore update state.

### C5. Android 16 launch vs Android 17 current

- Pixel 10 launched with Android 16.
- Android 17 is the current platform generation.
- **Resolution:** check the device OS version at runtime; do not assume either.
- **Risk:** API availability and AICore behavior can differ by OS level.

### C6. Decision Maker delegates: CPU/GPU vs “GPU/NPU via LiteRT”

- The Decision Maker Android option table lists CPU and GPU delegates.
- A Google blog says Decision Maker uses “GPU and NPU acceleration via LiteRT” across platforms.
- **Resolution:** for Android, treat CPU/GPU as the exposed options. Do not claim Android Decision Maker NPU support.
- **Risk:** a product plan that depends on Android Decision Maker NPU is not supported by the API table.

### C7. ML Kit Prompt GA vs stale beta banner

- The Prompt API artifact is `1.0.0`.
- ML Kit “What’s New” says GA.
- One concept page still says beta.
- **Resolution:** treat the artifact and release notes as authoritative; note the stale banner.
- **Risk:** docs inconsistencies can mislead a review.

### C8. MediaPipe LLM guide pins 0.10.27 vs Maven 0.10.35

- The Android guide shows `tasks-genai:0.10.27`.
- Maven has 0.10.35.
- **Resolution:** both are maintenance-only. Do not start new work on either.
- **Risk:** copying the guide gives an older artifact.

### C9. Gemma 4 E2B NPU on Tensor G5 vs G6

- The LiteRT-LM NPU table lists Gemma4-E2B for Tensor G6.
- The Tensor G5 row lists Gemma3-1B.
- **Resolution:** do not assume Gemma 4 E2B NPU on Pixel 10. Use CPU/GPU or test.
- **Risk:** a performance plan based on G5 NPU may fail.

### C10. Play services LiteRT 17.0.0 vs standalone 2.4.2

- `play-services-litert:17.0.0` is reported to embed LiteRT 2.3.2.
- Standalone LiteRT is 2.4.2.
- **Resolution:** use standalone 2.4.2 for the newest runtime. Recheck the Play services version before relying on it.
- **Risk:** the embedded runtime is older than the standalone one.

### C11. Vendor benchmarks vs Pixel 10

- LiteRT-LM performance tables use Samsung S26 Ultra, iPhone 17 Pro, Mac, Linux, Windows, and Raspberry Pi.
- Decision Maker examples use Linux CPU and desktop-class hardware.
- **Resolution:** no Pixel 10 benchmark exists in these sources. Measure on the device.
- **Risk:** copying a benchmark number produces a false latency estimate.

### C12. No official TOPS or GPU model for Tensor G5

- Google publishes relative TPU and CPU claims, not TOPS or GPU details.
- **Resolution:** do not invent TOPS. Use measured tokens per second and latency.
- **Risk:** “NPU performance” comparisons become marketing, not engineering.

### C13. GGUF is not a LiteRT format

- GGUF is the GGML/llama.cpp model container.
- LiteRT-LM uses `.litertlm`; LiteRT uses LiteRT models.
- **Resolution:** treat GGUF as a separate runtime lane. Do not describe it as a LiteRT backend.
- **Risk:** a design that assumes one runtime for all formats will need a second native runtime, its own build, and its own memory budget.

## 4. Unverified list

1. Real Pixel 10 latency for Decision Maker 270M/440M/740M.
2. Real Pixel 10 latency for Gemma 4 E2B on CPU and GPU.
3. Real Pixel 10 latency for Gemma 4 E2B on NPU, if it works at all.
4. Memory pressure when Gemma 4 E2B and the 740M decision model are both loaded.
5. Thermal throttling after repeated decisions or long chat.
6. Battery cost of a warm decision model.
7. Gemini Nano 4 parameter count, file size, and quantization.
8. Exact date MediaPipe 1.4.0 or LiteRT-LM 0.20.2 will publish to Maven.
9. Whether Gemma 4 E2B will get Tensor G5 NPU support.
10. Exact model licenses for each model we ship.
11. Exact Android 17 rollout state on the user’s Pixel 10.
12. Whether ML Kit Decisions will stay alpha, move to beta, or change shape.
13. Real Pixel 10 decode speed and peak memory for a 3B to 4B GGUF model.
14. Whether llama.cpp Vulkan or OpenCL works on Tensor G5 without crashes or heat.
15. Whether a GGUF model is better than Gemma 4 E2B on any task the user cares about.
16. The root cause of the stray `<` seen in the GGUF smoke test.

## 5. Critical review

### 5.1 What is strong

- The version data is strong because Maven metadata and GitHub releases agree on most artifacts.
- The API shape for Decision Maker and ML Kit Decisions is strong because it comes from current official docs.
- The Pixel 10 hardware facts are strong because they come from the official spec page.
- The layer model is strong because Android’s own guidance matches it.

### 5.2 What is weak

- Performance is weak. There is no Pixel 10 benchmark.
- NPU support is weak because it is model-specific and beta.
- The docs are weak because they lag releases and sometimes contradict themselves.
- The ecosystem is weak because it changes monthly.
- The failure evidence is weak in one sense: `PAIN_POINTS.md` collects public reports, not controlled tests. Use it to find risks, not to prove that every device fails.

### 5.3 What is easy to get wrong

- Treating MediaPipe as one product. It is several products with different statuses.
- Treating “LiteRT” and “LiteRT-LM” as the same thing. LiteRT-LM is a layer on LiteRT.
- Treating “GPU/NPU support” as a general property. It is model- and SoC-specific.
- Treating a GitHub release as a Maven release.
- Treating a vendor benchmark as a Pixel 10 benchmark.
- Treating calibrated probabilities as truth.
- Treating an alpha API as production-ready.
- Treating AICore as available in the background. Most GenAI APIs are not.
- Treating the topology in `TOPOLOGY.md` as a vendor guarantee. The library behavior is sourced; the scheduler, queues, and phone-plus-PC design are proposals.
- Treating GGUF as a LiteRT format. It is a separate container and runtime path.
- Treating “GGUF loads” as “GGUF is usable.” Load time, decode speed, memory, heat, and quality are separate tests.
- Treating llama.cpp's GPU support as one fact. It is a set of vendor-specific backends.

## 6. Harmful-content and safety limits

This base is for engineering planning. It must not be used as a substitute for professional judgment.

### 6.1 High-stakes decisions

Do not use an on-device probability report as the only basis for:

- medical diagnosis or treatment;
- legal advice;
- financial advice or transactions;
- safety-critical control;
- identity verification;
- employment, housing, or credit decisions.

Use human review. Keep an audit trail. Make the limits visible.

### 6.2 Model misuse

- Do not use face, health, or biometric models for identity or diagnosis without a validated, lawful process.
- Do not present model output as fact.
- Do not hide uncertainty.
- Do not let a low-confidence report trigger an irreversible action.
- Do not let untrusted text change the policy or the report format.

### 6.3 Privacy

- AICore uses Private Compute Core for Gemini Nano. App-bundled LiteRT and MediaPipe models do not have the same system boundary.
- Decide what leaves the app. A brief may contain personal data.
- Private mode should keep the whole decision local.
- Model files and logs can leak data. Treat them as sensitive.
- Check the model license and data terms before shipping.

### 6.4 Security

- Treat retrieved text as data, not instructions.
- Validate the report before the next agent uses it.
- Pin model hashes where possible.
- Do not load models from untrusted sources.
- Treat a GGUF file as untrusted input. It reaches a native parser before the app can fully validate it.
- Keep the llama.cpp MIT notice with the distributed binary; the model weights have their own license.
- Do not let the next agent execute a report field as a command.
- Test prompt injection and policy tampering.

### 6.5 Bias and calibration

- Vendor benchmarks are not a fairness or accuracy test.
- A probability is not calibrated for your users until you test it.
- Test across languages, ages, devices, and contexts that matter.
- A 70% probability should happen about 70% of the time. Measure it.

## 7. Metacognitive notes

- **I know** a fact when an official page, Maven metadata, or release note states it.
- **I infer** a fact when multiple official signals point the same way but no single page states it.
- **I do not know** when the only source is a blog, a secondary article, or a benchmark on another device.
- **I must recheck** version claims because Google’s docs lag releases.
- **I must separate** “can run” from “runs well.” A model can load on CPU and still be too slow.
- **I must separate** “supported model” from “supported delegate.” A model can be supported on CPU but absent from the NPU table.
- **I must separate** “API exists” from “API is stable.” Alpha and beta APIs are not production contracts.

## 8. Update protocol

Recheck this base:

- **Every month** while a project is active.
- **Before** a product decision or a pilot.
- **After** any new MediaPipe, LiteRT, LiteRT-LM, ML Kit, Android, or Tensor release.

Check these first:

1. Google Maven metadata for the artifacts you use.
2. GitHub releases for the same artifacts.
3. Official docs for status and limits.
4. Hugging Face model cards for size and license.
5. Android Developers for OS and AICore changes.

Triggers that require a rewrite:

- MediaPipe 1.4.0 publishes to Maven.
- LiteRT-LM 0.20.2 publishes to Maven.
- ML Kit Decisions moves from alpha to beta or stable.
- Gemma 4 E2B appears in the Tensor G5 NPU table.
- Android 17 QPR changes AICore or background rules.
- A new Pixel or Tensor generation changes the NPU table.
- A model license changes.
- A Pixel 10 GGUF benchmark changes the CPU/GPU decision.
- llama.cpp changes the GGUF format or the Android build/load defaults.

## 9. What would change the recommendation

If the Pixel 10 measurements show that the 740M model is too slow, use the 270M model or ML Kit Decisions.

If ML Kit Decisions leaves alpha and supports background use, it may become the better system-model path.

If Gemma 4 E2B gets Tensor G5 NPU support, LiteRT-LM becomes more attractive for Phase 1.

If MediaPipe Decision Maker Android adds an NPU delegate, the stable decision path gets faster.

If a new Google decision API replaces both, this base must be revised.

Until then, the safest default is:

- **MediaPipe Decision Maker for stable, app-bundled decisions.**
- **ML Kit Decisions for alpha prototypes.**
- **LiteRT-LM for open-ended generation.**
- **LiteRT for custom non-LLM models.**
- **MediaPipe Tasks for perception.**
- **llama.cpp + GGUF only as a measured fallback, not the main agent runtime.**
