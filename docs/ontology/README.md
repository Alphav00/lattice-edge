# The Holographic Ontology DAG

A whole-system map of Lattice Edge: what the parts are, what they depend on, where user text goes, and which rule stands in front of every side effect.

- **Artifact:** `docs/ontology/ontology.json` (machine-readable, generated)
- **Diagram:** `docs/ontology/ontology.mmd` (generated)
- **Generator:** `scripts/build_ontology.py`
- **Curated overlay:** `docs/ontology/curated.json`
- **Scope:** `origin/main` at `f382d66`, both Gradle modules, production sources only

## What "holographic" means here

The repository has no artifact by this name, so this one defines it. The DAG is a **single plane that holds every stratum of the system at once**: the UI the user touches, the orchestration behind it, the engines, the transports, the domain rules, the gates and the foundations, with the typed relations between them drawn in one graph.

Holographic, not layered, because the point is the projection: one image where the whole thing is visible and every edge can be traced to a line of code. The seven strata below are a reading order for that image, not a dependency order. The dependency order is the graph, and the graph is checked to be acyclic.

## How it is built

Two halves, merged by the generator:

1. **Scanned facts** come from the Kotlin sources: packages, top-level declarations, Room entities, preference keys, the import graph and the manifest components. Nothing here is hand-written, so nothing here can drift from the code.
2. **Curated semantics** come from `curated.json`: which stratum a package belongs to, what each runtime flow does, which rule is a gate, which external systems are reached, which preference keys are written by name, and how those pieces connect. A scan cannot infer intent, so this half is written by hand and checked by the generator.

Every relation the curated half asserts is checked against the scanned half:

| Check | What it catches |
| :--- | :--- |
| Every edge endpoint resolves | a dangling node |
| The DAG has no directed cycle | a broken ontology |
| Every `depends_on` edge is backed by a real import | an invented dependency |
| Every flow step resolves to a real symbol | a stale step after a rename |
| Every package with code has a stratum | an unmapped subsystem |
| The committed artifact is what the generator produces now | a stale or hand-edited artifact |
| Every number in this file matches the artifact | a doc that drifted from the code |
| The committed diagram and board match | a picture or a board that drifted |
| The board's card and issue totals match the plan's triage table | two totals that cannot be reconciled |
| The scope commit is the same in the README, the plan and the board | a snapshot that names two different commits |
| Every number the cycle section states matches the artifact | a number that drifted from the code |
| The external-systems table lists exactly the externals the artifact has | a renamed or dropped external |
| Every node id the README quotes is an id the artifact has | an id a reader cannot grep for |

Run it:

```powershell
python scripts/build_ontology.py            # rebuild the artifact
python scripts/build_ontology.py --check    # verify only, write nothing
python scripts/build_ontology.py --print    # also print a summary
```

The generator exits non-zero when a check fails, so it is usable as a CI gate. The `Ontology` workflow runs it on every pull request that touches the sources or this folder, and on every push to `main`, so the artifact cannot go stale behind a merge.

## Reading the graph

**Node kinds**

| Kind | Count | What it is |
| :--- | ---: | :--- |
| `subsystem` | 55 | A package, with its files and line count |
| `symbol` | 1319 | A top-level declaration: class, object, interface, function, property |
| `entity` | 15 | A persisted table, with the Kotlin type behind it |
| `preferences` | 9 | A stored preference surface and the keys it holds |
| `flow` | 16 | A runtime entry point and the path it takes |
| `gate` | 16 | A rule that can refuse something |
| `external` | 17 | A system outside the app |

**Edge kinds**

| Kind | Count | Meaning |
| :--- | ---: | :--- |
| `contains` | 1359 | A subsystem holds a symbol, entity or preference set |
| `depends_on` | 223 | A subsystem imports another subsystem |
| `gates` | 32 | A flow or subsystem passes through a rule |
| `routes_to` | 32 | A flow dispatches into a subsystem |
| `talks_to` | 19 | A subsystem talks to an external system |
| `persists` | 17 | A subsystem writes a table |

**Node ids** are stable and greppable: `pkg:core:ime`, `sym:core:ime:ImeRouterPolicy`, `ent:app:ime.data:cloud_rules`, `prefs:app:ime:lattice_ime_cloud`, `flow:keyboard_refine`, `ext:owui`. A gate has no id of its own: it is the symbol it lives in, with its gate id beside it. The node `sym:core:ime:ImeRouterPolicy` is the gate `cloud_default_deny`.

## The seven strata

| # | Stratum | Subsystems | Files | Lines | What lives here |
| ---: | :--- | ---: | ---: | ---: | :--- |
| 0 | Surface | 9 | 79 | 26227 | The Compose screens, the keyboard, the Val overlay, the notification actions, the widget |
| 1 | App orchestration | 20 | 70 | 13980 | AppGraph, the keyboard controller, the chat repository, the Room stores, the workers, the on-device engine adapters |
| 2 | Engines and routing | 3 | 37 | 4601 | The ChatEngine contract, the Open WebUI client, the router, the vision gate |
| 3 | Integration | 5 | 26 | 4719 | Cloudflare Access, the MCP portal, Chatterbox speech, the Horus beacon |
| 4 | Domain | 12 | 96 | 11785 | Keyboard policy and macros, screen context, memory records, phone tools, decisions, model verification, dreaming, avatar motion, the Phi graph |
| 5 | Gates | 1 | 1 | 525 | The zero-placeholder gate and the signed macro-bundle validator |
| 6 | Foundation | 5 | 8 | 1394 | The wire model, the hash, the markdown parser, the debug log |

Most of the code is in the Surface stratum, because Compose screens are verbose. Most of the *rules* are in the Domain stratum, in the middle of the graph.

## Contracts

| Contract | Schema | Example | Check |
| :--- | :--- | :--- | :--- |
| Assistant route | `docs/assistant-route.v1.schema.json` | `docs/assistant-route.example.json` | `scripts/verify_assistant_route.py --self-test` |

The assistant route contract names the role, the five components, the screen and speech defaults, the timing bounds and six fixed error codes. The example is the route on `main` at `e099c848`. The build job runs the self-test, and this generator also validates the pair.

## The gates

This is the part of the graph that matters most. Each of these can refuse something. The rule text is the ontology's own words, taken from the implementation.

| Gate | Where | What it refuses |
| :--- | :--- | :--- |
| Gate 0: sensitive field | `core/.../ime/SensitivityGate.kt:11` | Any read of a field the never-AI list covers. Every field is treated as sensitive until that list has loaded, so a slow load fails closed |
| Cloud default deny | `core/.../ime/ImeRouterPolicy.kt:49` | Any keyboard text leaving the phone without a rule or the global flag. The saved prompt's own flag beats the flag, and private mode beats everything |
| Diff and single-use approval | `core/.../ime/ApplyGuard.kt:44` | Any write into another app's field when the text moved, or when the approval was already used |
| Screen redaction | `core/.../screen/ScreenRedactor.kt:30` | A screen snapshot that still carries sensitive content |
| Screen text cloud permission | `core/.../screen/ScreenCloud.kt:14` | Screen text going to the cloud on anything but a rule naming this exact package. No wildcard, no global flag |
| Image attachment gate | `core/.../vision/ImageInput.kt:34` | An image turn on the cloud, or on a model without vision |
| Memory record validation | `core/.../memory/MemoryValidationGate.kt:15` | A malformed memory record |
| Zero-placeholder gate | `core/.../gate/MacroBundleGate.kt:122` | Text that still carries a stub marker, an unfilled token or a blank expansion |
| Signed macro bundle validator | `core/.../gate/MacroBundleGate.kt:207` | A macro bundle with the wrong schema, the wrong slot count, a dependency cycle, a boundary leak or a bad signature |
| Tool confirmation broker | `app/.../tools/ConfirmationBroker.kt:70` | Any side-effecting tool call the user has not approved. With no screen visible the answer is deny |
| Dream engine gate and lease | `core/.../dream/DreamLease.kt:111` | A dream on an engine that cannot take it, or a dream that would compete with a live turn |
| Model artifact verification | `core/.../download/ModelArtifactVerifier.kt:13` | A downloaded or imported model whose size or SHA-256 does not match the pinned manifest |
| Validated network | `app/.../net/AndroidNetworkMonitor.kt:8` | Choosing the cloud because a captive portal says it is connected |
| Screen and call guard | `app/.../overlay/ScreenGuard.kt:37` | The overlay appearing during a call, over a password field or over a full-screen app |
| Encrypted secret store | `app/.../data/SecretStore.kt:32` | Reading a credential that is not there. A failed read returns an empty value, never a guess |
| Ephemeral Open WebUI calls | `core/.../engine/OwuiEphemeral.kt:10` | A keyboard request creating a chat record on the server or reaching the server-side tool path |

## The runtime flows

| Flow | Entry point | Path |
| :--- | :--- | :--- |
| Keyboard refine run | `app/.../ime/LatticeImeService.kt:278` | Gate 0, scope read, prompt built, router picks an engine, answer streams as a candidate |
| Keyboard apply write | `app/.../ime/ImeController.kt:410` | Diff against the range that was read, single-use approval, write |
| Chat turn | `app/.../chat/ChatRepository.kt:198` | Store the message with its privacy marking, attach memory and screen, route, write the reply back |
| Val overlay ask | `app/.../overlay/AvatarOverlay.kt:754` | Zero-placeholder gate, screen capture and redaction, then the chat |
| Notification reply | `app/.../service/AssistantService.kt:139` | Speak the reply, send it to the chat, same routing and privacy as any turn |
| Assist invocation | `app/.../assist/HexCoreAssist.kt:73` | The assist session reads the focused screen once, applies the screen rules, and opens `HexCoreAssistActivity` for a text answer, read aloud when "Read replies aloud" is on. `MainActivity` stays the ACTION_ASSIST fallback. |
| Nightly dream | `app/.../dream/DreamWorker.kt:51` | Take the lease, pick an engine, run the dream, store the proposals |
| Model import | `app/.../download/ModelImporter.kt:96` | Copy while hashing, verify against the allowlist, replace the active model |
| Model download | `app/.../download/ModelDownloadWorker.kt:47` | Fetch over HTTPS, hash as it streams, verify, replace the active model |
| Memory Store edit | `app/.../data/memory/MemoryStoreRepository.kt:60` | Stage, validate, check for placeholders, read back for a receipt, activate |
| Spoken reply | `app/.../tts/SpeechController.kt:47` | Choose the provider, speak, stop on a call, refuse Chatterbox in private mode |
| Horus skill update | `app/.../horus/SkillStore.kt:64` | Fetch the signed bundle, check it against the pinned keys, write it |
| Decide from a photo | `app/.../decision/DecisionService.kt:62` | The on-device decision model answers a schema-checked question set |
| Start on boot | `app/.../service/BootReceiver.kt:13` | Start the assistant service, or fall back to a notification |
| Home-screen widget | `app/.../widget/LatticeWidget.kt:28` | Read the session and theme, render the state |
| Hex roam on screen | `app/.../overlay/AvatarOverlay.kt:503` | Pick a target inside the system-bar and cutout safe box, ease there at 40-80 dp/s for 0.9-6 s, rest 2-6 s, then repeat. A touch holds it for 30 s; an open panel, hidden bubble, screen off, Battery Saver or Remove animations stops it. |

The assist invocation flow starts at the voice interaction session; `MainActivity` remains the
`ACTION_ASSIST` fallback. Both are on the scope commit.

## What the app persists

| Table | Kotlin type | Where | Note |
| :--- | :--- | :--- | :--- |
| `sessions` | `SessionEntity` | `app/.../data/AppDatabase.kt:34` | |
| `messages` | `MessageEntity` | `app/.../data/AppDatabase.kt:57` | Carries the per-row private marking |
| `notes` | `NoteEntity` | `app/.../data/AppDatabase.kt:85` | Carries the per-row private marking |
| `message_reactions` | `MessageReactionEntity` | `app/.../data/MessageReactions.kt:20` | Cascades on message delete |
| `memory_proposals` | `MemoryProposalEntity` | `app/.../data/Dreaming.kt:23` | What a dream proposed |
| `dream_runs` | `DreamRunEntity` | `app/.../data/Dreaming.kt:47` | |
| `memory_records` | `MemoryRecordEntity` | `app/.../data/memory/MemoryDatabaseEntities.kt:16` | Versioned, activatable |
| `memory_staging_buffer` | `MemoryStagingEntity` | `app/.../data/memory/MemoryDatabaseEntities.kt:48` | Edits wait here until they pass the gate |
| `memory_audit_log` | `MemoryAuditLogEntity` | `app/.../data/memory/MemoryDatabaseEntities.kt:67` | Every state change with its receipt |
| `memory_bundle_versions` | `MemoryBundleVersionEntity` | `app/.../data/memory/MemoryDatabaseEntities.kt:92` | Import and export snapshots |
| `saved_prompts` | `SavedPromptEntity` | `app/.../ime/data/ImeDatabase.kt:20` | Holds the per-prompt cloud flag |
| `macro_presets` | `MacroPresetEntity` | `app/.../ime/data/ImeDatabase.kt:42` | |
| `cloud_rules` | `CloudRuleEntity` | `app/.../ime/data/ImeDatabase.kt:45` | One row per package and action |
| `never_ai_packages` | `NeverAiEntity` | `app/.../ime/data/ImeDatabase.kt:51` | Packages that are never read |
| `custom_macros` | `CustomMacroEntity` | `app/.../ime/data/ImeDatabase.kt:54` | Holds the slot on the 12-key pad |

### Preference surfaces

One node per stored name, not per file: the keyboard keeps its cloud settings and its drawer views in two surfaces of the same file.

| Surface | File | Keys | Holds |
| :--- | :--- | ---: | :--- |
| `settings` | `app/.../data/SettingsRepository.kt` | 61 | The DataStore settings: the Open WebUI URL and model, the route mode, private mode, tools, the SearXNG address, the engine backend and model paths, the fallback policy, the generation options, the avatar, the TTS, the dream, the MCP servers, the Hex Lab styles and the debug stream |
| `secrets` | `app/.../data/SecretStore.kt` | 4 | The Cloudflare Access pair, the Open WebUI key and the Chatterbox key, written by name and each sealed with Tink under a Keystore key |
| `lattice_ime_cloud` | `app/.../ime/ImeController.kt` | 4 | The keyboard engine choice, the keyboard model pick, the allow-everywhere flag and its timestamp |
| `lattice_ime_views` | `app/.../ime/ImeController.kt` | 1 | The macro set version. The last drawer view per host package is written under the package name, so no literal key is in the source |
| `horus_cockpit` | `app/.../horus/CockpitPrefs.kt` | 2 | The Horus agent and node names |
| `debug` | `app/.../debug/DebugStore.kt` | 1 | The last exit marker the Debug panel shows |
| `lattice_decide` | `app/.../decision/DecisionService.kt` | 2 | The decision draft |
| `lattice_ime_db_upgrades` | `app/.../ime/data/ImeDatabase.kt` | 1 | The one-shot flag for the saved-prompt cloud column |
| `owui_chat_links` | `app/.../data/PersistentOwuiChatStore.kt` | 0 | One entry per chat session, written under the session id, so no literal key is in the source |

## The external systems

| System | Transport | Credential | Reached from |
| :--- | :--- | :--- | :--- |
| Open WebUI | HTTPS, OpenAI-compatible | `OWUI_API_KEY` plus the Access pair | `core.engine` |
| Cloudflare Access | HTTP headers | `CF_CLIENT_ID`, `CF_CLIENT_SECRET` | `core.net` |
| Cloudflare MCP portal | HTTPS, MCP | nothing wired up | `core.net`, not used by the app |
| Chatterbox speech | HTTPS, returns PCM | `CHATTERBOX_API_KEY` plus the Access pair | `core.tts` |
| Horus beacon | HTTPS, Ed25519 signed | A Tink keyset in the Keystore | `core.horus` |
| MediaPipe decision model | In-process | A model file | `app.decision` |
| ML Kit GenAI | AICore service | none | `app.engine` |
| LiteRT-LM Gemma | In-process native | A model file | `app.engine` |
| GGUF over llama.cpp | JNI | A model file | `app.engine` |
| Android text to speech | System binder | none | `app.tts` |
| Android IME framework | InputMethodService | none | `app.ime` |
| Android accessibility service | AccessibilityService binding, user enabled | none | `app.overlay` |
| System overlay window | WindowManager | `SYSTEM_ALERT_WINDOW` | `app.overlay` |
| Telephony and audio mode | TelephonyCallback, AudioManager | `READ_PHONE_STATE` | `app.overlay` |
| Android system services and intents | AlarmManager, browser intents, battery state | `SET_ALARM` | `app.tools` |
| WorkManager | System scheduler | none | `app.dream`, `app.download` |
| Model download host | HTTPS with resume | the pinned allowlist | `app.download` |

## The import graph has real cycles

The raw package import graph is emitted under `import_graph` in the artifact. It has **55 edges that close a cycle**. The generator removes exactly those and keeps every other dependency, which is why the DAG is acyclic while still describing the real structure.

An import is resolved to the module that *declares* the imported symbol, not to the module that writes the import line. 14 package names exist in both modules, so the difference matters: without it the app module would appear to import a `dev.lattice.edge.debug` package that lives in core.

The cycles cluster in two places:

- **The app module.** 19 of the 30 app packages sit in one strongly connected component. `app.root` holds the dependency graph that everything else reaches for: it imports 24 packages and 11 packages import it back. `app.ui` and `app.service`, `app.overlay` and `app.ui`, `app.data` and `app.widget` all close loops.
- **The core module.** 7 core packages sit in one strongly connected component: `core.engine` and `core.tools` import each other, `core.engine` and `core.vision` import each other, `core.screen` imports `core.ime`, and `core.router` reaches back into `core.engine` and `core.screen`.

None of these are bugs today, because Kotlin tolerates package cycles. They are the reason a change in one place can surprise another, and they are the reason the ontology has to draw a line.

The generator breaks them with one rule that does not depend on the order of the traversal: inside a strongly connected component the canonical order of the package ids decides which direction is kept, and only the edges that point forward in that order stay. Every broken edge is reported with the import lines that close it.

The edge that appears in the most cycles is `app.data` to `app.widget`: the settings repository asks the widget to redraw after a theme change (`data/SettingsRepository.kt:291`), and the widget reads the theme mode back from the data package (`widget/LatticeWidget.kt:22`). It is in 843 of the 965 elementary cycles in the graph. The rule keeps that direction and breaks the other one, `app.widget` to `app.data`, because it points backward in the canonical order.

## What this artifact does not cover

- **Test sources.** The scan covers `core/src/main` and `app/src/main`. The test layout is in `docs/KEYBOARD_SPEC.md` and the build files.
- **Resources.** Layouts, drawables and strings are not nodes.
- **The native engine.** `app/src/main/cpp` is one compiled library, reached through JNI; it is a leaf.
- **Keys written by name.** A preference key built from a value at runtime, such as a package name or a session id, is not a literal in the source, so the scanner cannot name it. The curated half names the ones that matter.
- **Intent.** The curated half is a reading of the code, not a proof of it. Every rule in the gate table is quoted from the implementation, but a reading can still miss a path.
- **The assistant route contract.** It is validated by `scripts/verify_assistant_route.py`, not by the source scan.

## Related

- `docs/IMPLEMENTATION_PLAN.md` - the plan this ontology feeds
- `docs/PROJECT_BOARD.md` - the plan as a board
- `docs/KEYBOARD_SPEC.md` - the keyboard's own specification
- `docs/C03RC_ENG_SPEC.md` - a different DAG: the twelve macro slots and their dependencies, which this ontology treats as one node
- `docs/research/android-edge-ai-kb-2026-12-13/ASSISTANT.md` - the assistant route, the AVD evidence, and the unproven Pixel 10 path
- `docs/assistant-route.example.json` - the current assistant route
