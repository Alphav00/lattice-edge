# PR #512 Test Coverage Registry

Head baseline prior to this doc: `d6e284ef67486dcd418ab56dc0265befb8ace84f` (merged `main` `2823863009662be3206894403531c9bfb3ee4cc7`).
Primary in-app tab: `Launch -> Bottom Dock -> Tests` (`AppRoot.kt:105`, `AppRoot.kt:339` -> `SelfTestSuiteScreen()` in `SelfTestScreen.kt`).

| In-Scope #512 Behavior | CI / JVM Test | In-App Test (No ADB) | Written Failure Condition | Evidence Result |
| --- | --- | --- | --- | --- |
| Embedder presence + honest BM25 lexical fallback (no fake vectors, no new external artifact dep; internal dep `api(project(":runner"))` noted) | `app/src/test/.../EmbedderPresenceRegressionTest.kt`, `core/src/test/.../RetrievalTest.kt` | `Tests -> 1. Embedder presence (BM25 fallback)` | Fails if `AicoreEmbedder.embed` emits a fake vector, if `Retriever(allowBm25Fallback = false)` returns non-zero hits, or if BM25 fallback omits explicit label | JVM: green on `b8705540`; Pixel 10: `UNTESTED` |
| Secretary pipeline (`REQUIRE_USER_TAP`, synthetic seam honesty) | `app/src/test/.../SecretaryPipelineRegressionTest.kt`, `RunnerSelfChecksTest` | `Tests -> 2. Secretary pipeline (synthetic seam)` | Fails if loaded model alone reports `PASS` / live proof without `liveNotificationProofVerified`, or if mode defaults to auto-send | JVM: green on `b8705540` + updated assertion; Live Pixel notification proof: `UNTESTED` |
| Placeholder strip (G2 / ZP-06) | `core/src/test/.../PlaceholderStripRegressionTest.kt`, `Macro Gate & ZP-01..06 CI` | `Tests -> 3. Placeholder strip (G2 / ZP-06)` | Fails if dirty bracketed sample passes G2 or clean sample is rejected | JVM + ZP-06 CI: green on `b8705540`; Pixel 10: `UNTESTED` |
| Idle thermal, Battery Saver, wake-lock & burst cap gate | `app/src/test/.../ThermalSafetyRegressionTest.kt`, `RunnerSelfChecksTest` | `Tests -> 4. Idle thermal & Battery Saver gate` | Fails if background inference is allowed while hot (`throttleHeavyModels`) or in Battery Saver, or if wake lock is held | JVM: updated in `d6e284ef`; Pixel 10 thermal proof: `UNTESTED` |
| Model step partial-output preservation + stage-named timeout + prompt token estimate | `core/src/test/.../AgentLoopTimeoutTest.kt` | N/A (requires timed model stall seam) | Fails if `AgentEvent.Failed` clears `_reply`, omits stalled stage name, or omits token estimate | JVM: added in `c19d32ad`/`80a37e98`; CI pending |
| Listener registration (notification listener lifecycle) | `app/src/test/.../ListenerRegistrationRegressionTest.kt` | N/A (OS permission flow) | Fails if listener registration drops or leaks callbacks | JVM: green on `b8705540`; Live Pixel OS toggle: `UNTESTED` |
| Skin / orange-pill restyle (Item 5) | Held | Held | Out of scope until registry + 1-4 green on CI | `HELD` |
