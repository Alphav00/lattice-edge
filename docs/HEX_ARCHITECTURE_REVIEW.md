# Hex architecture review

This review compares Google's published engineering practice with the code in this repository, then
states what changed. Every Lattice claim names the file or symbol it rests on. Every Google claim
names the public page it rests on. The last section lists what this review could not verify.

> **Historical review:** This review was written before Open WebUI and Chatterbox were removed. The Open WebUI adapter and remote path named below no longer exist.

Method: read the module build files, the package tree, every `interface` in `:core`, the manual
dependency graph in `AppGraph.kt`, and the test layout. Nothing here comes from memory of the
codebase.

## The module graph as it is

- `settings.gradle.kts` declares three modules: `:core`, `:tui`, and `:app`. `:app` is configured
  only when `-PcoreOnly` is absent.
- `core/build.gradle.kts` uses the Kotlin JVM plugin. It exports `kotlinx-coroutines-core`,
  `kotlinx-serialization-json` and `okhttp` with `api`.
- `app/build.gradle.kts` is `com.android.application` and holds `implementation(project(":core"))`.
- `tui/build.gradle.kts` is Kotlin JVM and holds `implementation(project(":core"))`.
- `:core` has 147 Kotlin files under 23 packages. `:app` depends on `:core`; `:core` depends on no
  project.

So the direction is one way: `:app` and `:tui` point at `:core`, and `:core` points at nothing in
this repository.

## Theme 1: layering and dependency direction

**What Google does.** The Android architecture guide puts the UI layer above an optional domain
layer above the data layer, and draws the arrows as dependencies: "the domain layer depends on data
layer classes" (developer.android.com/topic/architecture). The data layer page adds the rule that
"other layers in the hierarchy should never access data sources directly"
(developer.android.com/topic/architecture/data-layer).

**Evidence in this repo.** `grep -rn '^import android' core/src/main` returns nothing across the 147
files. `AppGraph.kt` is the single place that builds Android objects (`AppDatabase.build`, `GemmaEngine`,
`AndroidToolRunner`, `AndroidNetworkMonitor`) and hands them to `:core` types. `:core` states the
same intent in `settings.gradle.kts` ("pure Kotlin/JVM ... tests run without an Android SDK").

**Finding.** The module direction conforms: no `:core` file imports Android, and no `:core` file
imports `dev.lattice.edge.tui`. The weaker point is inside `:core`: the HTTP client (`okhttp3`) is a
first-party dependency of the whole module, not of an adapter slice. Before this change, any policy
package could import `okhttp3` and nothing stopped it.

**Change.** `core/src/test/kotlin/dev/lattice/edge/architecture/HexBoundaryTest.kt` now fails the
build if `okhttp3` or `okio` is imported outside the adapter packages `net`, `horus`, `engine` and
`tts`. The same test fails if `:core` or `:tui` imports `android.*` or `androidx.*`, or if `:core`
imports `dev.lattice.edge.tui`.

## Theme 2: ports and adapters at a composition root

**What Google does.** The architecture guide recommends dependency injection and state holders
above the data layer (developer.android.com/topic/architecture, "Modern app architecture"), and the
modularization guide expects feature modules to depend on data modules rather than on each other
(developer.android.com/topic/modularization/patterns).

**Evidence in this repo.** `:core` declares 17 interfaces. `AppGraph.kt` (412 lines) is the manual
composition root. Adapters live in `:app`: `MediaPipeDecisionEngine : DecisionEngine`,
`AndroidToolRunner : ToolRunner`, `AndroidNetworkMonitor : NetworkMonitor`,
`FieldPortImpl : RefinePort`, `AndroidTts : SpeechSynthesizer`, `GemmaEngine : ChatEngine`,
`RoomDreamStore : DreamStore`. One more adapter lives in
`:core` itself: `DohTxtLookup : TxtLookup` in `horus/HorusDnsBeacon.kt`.

**Finding.** One port has no adapter and no production caller: `UserConfirmationPrompt`
(`core/src/main/kotlin/dev/lattice/edge/screen/ConfirmationBroker.kt:50`). `ConfirmationBroker.authorize`
takes it as a parameter, and only `ConfirmationBrokerTest` ever calls it. Nothing in `:app` builds a
`ScreenContextPayload` or uploads one, so the screen-context share path does not exist yet. The port
is a contract with no producer, and no adapter can be named for it.

**Change.** No deny-all adapter is kept in `AppGraph.kt`; such a binding would be a dead value that
exists only to satisfy the test. The port is recorded as unbound instead. `HexBoundaryTest` reads the
interfaces out of `:core` and holds a port-to-adapter table for the 15 bound ports. It fails if an
open interface is missing from the table, if a table entry is not declared, if the adapter file is
missing, or if that file does not name the port. Two open interfaces are allowlisted with a reason
in `NOT_A_PORT`: `FieldPort`, the base of `RefinePort`, and `UserConfirmationPrompt`, the unbound
screen-context port. The test therefore still fails on a new `:core` interface that no adapter
serves, while the one real gap stays visible in code and in this document.

## Theme 3: API surface and stability tiers

**What Google does.** Jetpack marks unstable API surfaces with `@RequiresOptIn`, and treats those
surfaces as alpha with no compatibility promise
(android.googlesource.com/platform/frameworks/support/+/HEAD/docs/api_guidelines/annotations.md).
Kotlin gives the same rule for library authors and tells them to name the tiers Preview,
Experimental and Delicate (kotlinlang.org/docs/api-guidelines-backward-compatibility.html).

**Evidence in this repo.** `grep -rn 'RequiresOptIn' core/src/main app/src/main` returned nothing
before this change. `core/build.gradle.kts` exports three dependencies with `api`, so `:app` sees
`okhttp` and the serialization runtime through `:core` whether it wants them or not.

**Finding.** No API in `:core` carried a stability tier. The newest contract, the Phi graph, was as
frozen-looking as `StrikeLog`, although it is a day old and has one consumer.

**Change.** `core/src/main/kotlin/dev/lattice/edge/graph/ExperimentalPhiApi.kt` adds a
`@RequiresOptIn` marker, and `PhiParser` and `PhiGraph` carry it. `:tui` and the Phi tests opt in, so
a future change to the contract reaches a visible `@OptIn` site instead of a silent break.

The exported dependencies stay `api` because `:app` imports `okhttp3.OkHttpClient` directly
(`app/src/main/kotlin/dev/lattice/edge/ui/CockpitScreen.kt`) and needs the types. Narrowing that
would mean moving the Horus cockpit call behind a `:core` port first; that is a separate change and
is not made here.

## Theme 4: build graph hygiene

**What Google does.** Google's monorepo practice is one build graph with declared, minimal
dependencies and a single source of dependency versions; Bazel's own documentation states that
targets declare their dependencies explicitly and are built from source in one graph
(bazel.build/concepts/build-files). Android's modularization guide applies the same idea to Gradle
modules (developer.android.com/topic/modularization/patterns).

**Evidence in this repo.** `settings.gradle.kts` sets
`repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)`, so no module can add its own
repository. `gradle/libs.versions.toml` holds every version in one file, and the header says each
was read from Google Maven or Maven Central on 2026-11-30. `build.gradle.kts` pins security floors
for eight build-classpath modules with a `because` line per CVE group.

**Finding.** Conforms. Every module declares only the dependencies it uses, versions come from one
catalog, and repository declarations are centralised. The one gap: the new `:tui` module joined the
graph without a note in the top-level README, so a reader of the README does not know it exists.

**Change.** None beyond the module itself in this review. The README is a product page for the phone
app; the Phi graph note lives in `docs/PHI_GRAPH.md`, which this review links.

## Theme 5: test seams and fixtures

**What Google does.** Google recommends test doubles in place of real dependencies so a unit test
runs without an emulator (developer.android.com/training/testing/fundamentals/test-doubles), and
splits local tests from instrumented tests.

**Evidence in this repo.** `:core` tests run without an Android SDK: `settings.gradle.kts` allows
`-PcoreOnly=true`, and this review ran `./gradlew :core:test :tui:test` on a machine with the SDK
present but no emulator. `:app` keeps snapshot and instrumentation tests apart
(`app/build.gradle.kts` `testOptions`, Paparazzi plugin, `src/sharedTest`). Fixtures live in
`fixtures/golden/` (`rfc8032_valid_k1.json`, `zp_corpus.json`), and `:core` tests use hand-written
fakes such as `FakeEngine` and `NullPrimaryPort` (`core/src/test/kotlin/dev/lattice/edge/ime/ApplyFallbackTest.kt`).

**Finding.** Conforms, and it is what makes the boundary test cheap: `HexBoundaryTest` reads source
files, so it needs no Android runtime. The gap is that `HexBoundaryTest` is the first architecture
test in the repo; before it, `ime/ArchRulesTest` was the only rule of this kind.

**Change.** `HexBoundaryTest` sits in `core/src/test/kotlin/dev/lattice/edge/architecture/`, next to
the existing rule test, and runs with `:core:test`.

## Theme 6: feature flags, error and instrumentation conventions

**What Google does.** Google ships features behind flags and staged rollouts, and monitors them with
Crashlytics and Analytics (firebase.google.com/docs/remote-config/rollouts).

**Evidence in this repo.** Flags are Settings fields with an off-by-default posture: the README lists Val, the overlay
avatar, as off by default, and `SettingsRepository.snapshot()` is read through lambdas in
`AppGraph.kt`. Instrumentation is one
`DebugLog` with fixed event kinds, and the defense path writes fixed words only
(`core/src/main/kotlin/dev/lattice/edge/defense/StrikeLog.kt`, `GateStrike.detail`). The Phi graph
returns fixed error codes (`PhiError.SCHEMA`, `DUPLICATE_ID`, `UNKNOWN_DEP`, `SELF_DEP`, `CYCLE`) so
a caller can branch on a code, not on a message.

**Finding.** The repo follows the intent without Firebase: flags are local settings, and there is no
staged rollout mechanism because there is one user. The one deviation is that Debug event kinds are
free strings (`debugLog.add("nano_check", ...)` in `AppGraph.kt`) while strikes and Phi errors use
fixed sets.

**Change.** None made here. Turning debug kinds into an enum touches every caller in `:app` and is a
separate change; the finding is recorded so the next change can start from it.

## Enforcement, and how it was proven

`HexBoundaryTest` enforces five rules:

1. No `android.*` or `androidx.*` import in `:core` or `:tui`.
2. `okhttp3` and `okio` only in the adapter packages `net`, `horus`, `engine`, `tts`.
3. No `dev.lattice.edge.tui` import in `:core`.
4. Every open interface in `:core` is either in the adapter table or allowlisted in `NOT_A_PORT`
   with a reason, and every table entry is declared, has an adapter file, and that file names the
   port. A `sealed` interface is a closed sum type and cannot have an adapter, so it is a value type.
   `NOT_A_PORT` holds two names today: `FieldPort` (a base type) and `UserConfirmationPrompt` (a
   port that nothing produces yet, recorded as unbound).
5. No adapter path sits in a domain policy package.

Proof that the HTTP rule is live: `import okhttp3.OkHttpClient` was added to
`core/src/main/kotlin/dev/lattice/edge/router/Router.kt` on purpose. `:core:test` failed with:

```
HTTP client outside the adapter packages (net, horus, engine, tts):
core/src/main/kotlin/dev/lattice/edge/router/Router.kt:3 imports okhttp3.OkHttpClient
```

The import was then removed and `:core:test --tests '*HexBoundaryTest'` passed again
(BUILD SUCCESSFUL).

Proof that the port rule is live: a file `core/src/main/kotlin/dev/lattice/edge/probe/OrphanPort.kt`
with a new `interface OrphanPort` was added on purpose. `:core:test` failed with:

```
new open interface in :core with no adapter:
OrphanPort
Add an adapter for it in ADAPTERS, or list it in NOT_A_PORT with a reason.
```

The file was then removed and `:core:test` passed again (BUILD SUCCESSFUL).

Run it with:

```sh
./gradlew :core:test :tui:test
./gradlew :core:test --tests 'dev.lattice.edge.architecture.HexBoundaryTest'
```

## What this review could not verify

- Google's internal monorepo practice (Bazel at Google, build-graph tooling, their internal review
  process) is not public. The Bazel page cited is the public open-source documentation, not a
  statement about Google's internal repository.
- Staged rollout and flag practice is cited from Firebase Remote Config. This repository does not
  use Firebase, so the citation is a practice comparison, not a dependency claim.
- No claim is made about Google's internal error-code or logging convention. The repo's own
  conventions are compared against the public Android and Kotlin guidance instead.
- `:app` was not built in this review. The Android compile path was not run, so the changed
  `AppGraph.kt` is verified by `:core`/`:tui` suites and by reading, not by an APK build.
