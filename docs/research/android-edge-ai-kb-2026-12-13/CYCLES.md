# Google release cycles, reverse engineered

**As of:** 2026-12-13
**Status:** observed from public sources. Dates are facts; the cycle rules are inference.

This page records how often Google ships each layer of the Android AI stack, and the lag between
the announcement, the GitHub tag and the Maven artifact. Pin against the artifact, not the news.

## 1. The four clocks

| Clock | Cadence seen | Last data point | What it changes |
|---|---|---|---|
| **Android platform** | Canary always on; Beta every 2 weeks; quarterly QPR; stable once a year | Android 18 Beta 1 on 2026-12-04; Platform Stability Feb 2027; stable Q2 2027 (API 38) | New APIs, behaviour changes, Play target rules |
| **Google Tensor SDK** | A few releases a year | v2.3 on 2026-12-02: MedGemma, Kokoro TTS; targets Tensor G6; LiteRT 2.4.1; Android 26Q4 | NPU model support and AOT tooling |
| **LiteRT / LiteRT-LM** | About weekly; Maven follows the GitHub tag | LiteRT 2.4.2 on Maven 2026-12-10; LiteRT-LM 0.20.1 on Maven, 0.20.2 only on GitHub | Runtime fixes, backends, `CompiledModel` |
| **MediaPipe / ML Kit tasks** | Monthly-ish | MediaPipe tasks 1.3.0 on Maven 2026-12-03; a 1.4.0 source tag on 2026-12-11 is not on Maven | Task APIs such as Decision Maker |

Evidence: Android Developers blog, "The first beta of Android 18" (2026-12-04); Android Authority
timeline (2026-12-05); Google Tensor SDK release notes (v2.3, 2026-12-02); AI Edge Gallery post on
on-device structured decisions (2026-12-08); Maven versions recorded in `VERSIONS.md`.

## 2. The rules we can rely on

1. **The platform beta cadence changed.** The Android 18 Beta runs every two weeks, in parallel
   with the end of the Android 17 QPR3 Beta. A new API can land between two of our releases.
2. **A GitHub tag is not an artifact.** MediaPipe 1.4.0 exists as source on GitHub while Maven still
   serves 1.3.0. LiteRT-LM 0.20.2 exists on GitHub while Maven serves 0.20.1. Pin Maven.
3. **Maven lags by days, not weeks.** LiteRT 2.4.2 was on Maven one day before the GitHub release.
   Check Maven metadata before a build, and keep the pin.
4. **The Tensor SDK moves with the SoC, not with the runtime.** v2.3 targets Tensor G6. A new SDK
   version does not mean the Pixel 10 (G5) gains a model. Read the compatibility table.
5. **Decision APIs ship in pairs.** Google now documents structured decisions twice: ML Kit GenAI
   Decisions (Nano through AICore, foreground only, alpha) and MediaPipe Decision Maker (app-bundled
   model, background allowed). Read which one a post describes before you copy its limits.
6. **Announcements arrive before the limits.** The AI Edge Gallery post presents the feature; the
   alpha status, the foreground rule and the quota live in the ML Kit page. Check the API reference.

## 3. What to check before each release of Lattice Edge

- Maven metadata for `litert`, `litertlm-android`, `tasks-decision`, `genai-decision`.
- The Android 18 beta notes for input-method and accessibility changes: our keyboard and screen
  guard depend on both.
- The Tensor SDK compatibility table before any NPU claim for the Pixel 10.
- The AI Edge Gallery release notes for a change in the decision API surface.

## 4. Open questions

- Will MediaPipe 1.4.0 and LiteRT-LM 0.20.2 reach Maven, and when? The lag is the risk.
- Does Android 18 change the IME or Accessibility contracts that `LatticeImeService` and
  `ScreenGuard` use? Beta notes do not name them yet.
- Does the biweekly Beta cadence also speed up AICore and Gemini Nano updates? Not stated.
