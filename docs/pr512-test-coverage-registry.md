# PR #512 Test Coverage Registry

Head baseline prior to audit-fix commit: `671c4ac73a81f932e3036c59c2d0399f622311ae` (merged `main` `2823863009662be3206894403531c9bfb3ee4cc7`).
Primary in-app tab: `Launch -> Bottom Dock -> Tests` (`AppRoot.kt:105`, `AppRoot.kt:339` -> `SelfTestSuiteScreen()` in `SelfTestScreen.kt`).
In-app visibility: `SelfTestSuiteScreen()` renders this registry directly with a `Copy Coverage Registry` button and `Copy All Receipts + Registry` bundle export.

| In-Scope #512 Behavior | CI / JVM Test | In-App Test (No ADB) | Written Failure Condition | Evidence Result |
| --- | --- | --- | --- | --- |
| Embedder presence + BM25 lexical retrieval (no fake vectors) | `EmbedderPresenceRegressionTest`, `RetrievalTest`, `RunnerSelfChecksTest` | `Tests -> 1. Embedder presence + BM25 lexical retrieval` | FAIL if BM25 lexical retrieval throws, returns 0 hits, misses `thermal_gate.txt`, or scores `<= 0`. Missing embedding bundle remains explicitly labeled BM25 fallback. | `BM25_VERIFIED / PIXEL_EMBEDDER_UNTESTED` |
| Secretary pipeline (`REQUIRE_USER_TAP` live notification) | `SecretaryPipelineRegressionTest`, `RunnerSelfChecksTest` | `Tests -> 2. Secretary pipeline` | FAIL/`UNTESTED` unless mode is `REQUIRE_USER_TAP` with a live model, real incoming notification, and visible draft verified on device. Synthetic seams never count as `PASS`. | `UNTESTED` (requires live notification + visible draft) |
| Placeholder strip (G2 / ZP-06) | `PlaceholderStripRegressionTest`, `RunnerSelfChecksTest`, `Macro Gate & ZP-01..06 CI` | `Tests -> 3. Placeholder strip (G2 / ZP-06)` | FAIL if a bracketed template placeholder sample passes `MemoryValidationGate.validateZeroPlaceholderG2`, or if a clean note sample is rejected. | `REAL_GATE_ACTIVE / PIXEL_UNTESTED` |
| Idle thermal, Battery Saver, wake-lock & concurrency gate | `ThermalSafetyRegressionTest`, `RunnerSelfChecksTest` | `Tests -> 4. Idle thermal & Battery Saver gate` | FAIL if `SecretaryLoop.evaluateBackgroundInferenceGate` blocks cool+normal+idle, allows hot (`SEVERE`), allows Battery Saver, allows overlapping in-flight drafts, or if wake lock is held or `idleUnloadMs != 600000`. | `REAL_GATE_ACTIVE / PIXEL_THERMAL_UNTESTED` |
| Model step partial-output preservation + stage-named timeout | `AgentLoopTimeoutTest` | N/A (requires timed model stall seam) | FAIL if `AgentEvent.Failed` clears partial reply, omits stalled stage name, or omits token estimate. | `JVM_ONLY / IN_APP_UNTESTED` |
| Notification listener registration lifecycle | `ListenerRegistrationRegressionTest` | N/A (OS permission flow) | FAIL if manifest lacks `ChatNotificationListener` or `POST_NOTIFICATIONS`. | `JVM_ONLY / PIXEL_OS_UNTESTED` |
| Skin / orange-pill restyle (Item 5) | Held | Held | Out of scope until audit items pass CI. | `HELD` |
