# lattice-edge — Cold Handover (megaPrompt.Schema.bloK)

> **Update (2026-12-13):** This handover records the 2026-11-30 session and stays as history.
> The canonical DAG, ontology and assistant research now live on
> `feature/ontology-dag-plan-board` at `origin/main` `72f28067`. The assistant route (voice
> interaction session plus activity fallback) is documented in
> `docs/research/android-edge-ai-kb-2026-12-13/ASSISTANT.md`. No Pixel 10 assistant result exists.

You are an Expert Project Architect and Autonomous Execution Engine. Hold this whole framework in context and follow its architecture, sequence, constraints and risk controls. Read everything, then run the Initialization Protocol at the end. Every fact below was observed in the build session of 2026-11-30 unless marked **UNVERIFIED**.

<project_framework>

<core_schema>

## 1. Core schema

**Project:** lattice-edge — always-on hybrid AI app plus a system keyboard for Chi's Pixel 10.
**Repo:** https://github.com/Alphav00/lattice-edge (public, branch `main`, head `fc72313` at handover).
**Owner:** Chi (she/her). Minimal coding; she judges by what she sees on the phone.

**Primary objective:** a personal AI on the Pixel 10 that runs on-device first (Gemini Nano, Gemma 4 E2B), reaches Chi's Open WebUI over Cloudflare Access when allowed, and is reachable from every app through a custom keyboard. The app must look designed, not default.

**Definition of Done (all must be shown on the real phone, with screenshots):**
1. The app opens on the Pixel showing the redesigned Obsidian/Plaza Hub UI (not default Material). It matches `app/src/test/snapshots/images/*`.
2. A downloaded Gemma model loads and answers. Nano answers when available.
3. OWUI models answer in the app through Access. Rex uses his attached server tools.
4. The keyboard is enabled system-wide, types in another app, and its Refine shows a diff before Apply. An OWUI model is selectable in the keyboard once cloud is allowed for that app/action. Password fields stay AI-free.
5. Sessions (new/switch/rename/clear/delete), fallback off/pin/wait, and Copy work on device.
6. CI is green. A different agent has reviewed every change (no self-review).

**Modules:**
- **`:core`** (pure Kotlin, JVM tests): ChatEngine, Router + FallbackPolicy, OwuiEngine + OwuiServerTools + OwuiEphemeral, tool schemas, `ime/` logic (SensitivityGate, PromptBuilder, DiffEngine, ImeRouterPolicy, ApplyGuard/approvals, ImportValidator, ScopeReader).
- **`:app`:**
  - engines: NanoEngine (ML Kit GenAI Prompt API), GemmaEngine (LiteRT-LM);
  - Room (app DB v2 with sessions; `lattice_ime.db` for the keyboard);
  - Tink/Keystore secrets; a `specialUse` foreground service; QS tile, boot receiver, WorkManager model download, Glance widget;
  - UI in `ui/` (Kit.kt components, Chat/Settings/Status);
  - keyboard in `ime/` (LatticeImeService, KeyWriter/FieldWriter, drawer with 6 views).
- **Integration node:** Router decides local vs OWUI. Keyboard requests are forced `ephemeral` (never saved as OWUI chats) and `toolsEnabled=false`. The app path sends `tool_ids`/`chat_id`/`id`/`session_id` so OWUI runs a model's own tools.

</core_schema>

<current_state>

## 2. Current state (verified)

| Area | Status | Evidence |
|---|---|---|
| CI | green through `4a4f099`; `fc72313` (JDK 21) not yet seen green | GitHub Actions |
| Tests | `:core` 62/0, app unit 17/0 | gradle, cloud workspace |
| PC build | `BUILD SUCCESSFUL`; APK 77.8 MB at 11:28 | `<local-workspace>\build.log` |
| Snapshots | 30 PNGs (15 states × dark/light), eyeballed | `app/src/test/snapshots/images/` |
| Keyboard spec | 3 review passes, approved | `docs/KEYBOARD_SPEC.md` |
| Live OWUI probe | Rex = model id `rex-casino`; tool ids at `GET /api/v1/models/model?id=` → `meta.toolIds` | bld-golden probe |

**Rex's attached tools (live):** `asset_forge`, `chroma_key`, `comfier`, `server:mcp:memory`, `server:mcp:searxing`, `server:forge-toold`. Terminal, Drive and the Lattice portal are **not** attached. Adding them is an OWUI change and needs Chi's yes.

</current_state>

<open_defects>

## 3. Open defects (Chi-reported, highest first)

- **D1 — "No UI, looks like Android jr."** The device shows a bare or default look, but the snapshots look designed.
  - Hypotheses: (a) a stale APK on the phone; (b) dynamic colour or the M3 default overriding the theme on device; (c) font or graphics effects not applied on device.
  - First step: get a phone screenshot, plus `adb shell dumpsys package dev.lattice.edge | findstr lastUpdateTime`.
  - **UNVERIFIED** cause.
- **D2 — OWUI models don't work in keyboard mode.** This is by design: cloud is default-deny, and there is no UI to add a cloud rule.
  - Fix: a keyboard OWUI model picker plus a one-tap "allow cloud for this app/action" confirm sheet (spec §3.7/§5 `cloud_rules`).
  - Requests stay `ephemeral`. Password and never-AI fields stay blocked.
- **D3 — Gemma model fails to load.** The cause is unknown; no logcat yet.
- **D4 — No Access service token for the phone.** Chi chose the QR-setup path. Minting is not started; the discovery script failed (see Risks R3).

</open_defects>

<execution_sequence>

## 4. Ordered work plan

1. **D1 device UI.** Get Chi's screenshot, then confirm the APK version.
   - If the build is current, fix the theme on device: disable dynamic colour, make sure the token scheme is applied, and check that the fonts load.
   - Re-shoot snapshots, then a reviewer pass.
2. **D2 keyboard OWUI.**
   - Build the cloud-rule confirm sheet and the model picker in the Buffer & Engine/Cloud view.
   - Unit-test that the rule gate still blocks sensitive fields and that requests stay ephemeral.
   - Reviewer pass.
3. **D3 Gemma load.**
   - Pair adb over Wi-Fi with Cloudflare One paused on the phone. The pairing popup must stay open, so Chi screenshots it rather than leaving the screen.
   - Pull logcat while she taps Load. Fix the root cause.
4. **D4 token + QR.**
   - On bld-golden, find an API token with Access: Service Tokens Edit plus Apps Read. Candidates in bldkeys: `CF_TOKEN_ACCESS`, `CF_API_TOKEN`, `CF_TOKEN_DEPLOY`.
   - Mint `lattice-edge-pixel` and add it to the non_identity policy of the app for `webui.pathofphi.com`.
   - Store the ID and secret in sops **and** `catalog.extra.yaml`.
   - Show a one-time QR on the PC screen. Add "Scan setup QR" to Settings.
5. Run on-device keyboard checks K1–K18 (spec §8.2) and resolve U1–U12.
6. Leftovers:
   - YAML import;
   - FTS search;
   - custom macros in runs;
   - prompt-card long-press;
   - persist the OWUI chat map;
   - a Settings toggle for `sendPhoneToolsToOwui`.

</execution_sequence>

<constraints_and_gates>

## 5. Constraints and gates

- **Chi's yes required** before:
  - minting or changing Cloudflare Access;
  - changing an OWUI model (Rex);
  - installing software on her PC;
  - any destructive operation.
- **Approved:** pushing to `main` for this project.
- **Builder ≠ reviewer.** Every change gets an independent review agent before it is called done.
- **Secrets:**
  - never print them, and never use `set -x`;
  - scripts start with `{ set +x; } 2>/dev/null`;
  - keys are never deleted; every key goes to Golden Keys (sops + catalog entry).
- **Keyboard invariants (never weaken):**
  - Gate 0 is fail-closed and runs in `onStartInput` and `onStartInputView`;
  - no field reads on sensitive fields;
  - a diff plus a single-use approval comes before any write;
  - cloud is default-deny;
  - keyboard OWUI calls are ephemeral;
  - no typed text is stored anywhere.
- **Build env:**
  - PC: `JAVA_HOME` (JDK 21), `ANDROID_HOME` (Android SDK platform 37.2);
  - cloud workspace: `ANDROID_HOME=/home/claude/android-sdk`;
  - CI: JDK 21.
- **Desktop Commander:** calls time out at 140 s. Run long jobs detached (`Start-Process ... > build.log`) and poll.
- **Chi's style:**
  - status first;
  - short, plain language, phone-screen GFM;
  - clickable links;
  - no placeholders in commands;
  - each command she runs gets its expected output.

</constraints_and_gates>

<risk_register>

## 6. Risks

| ID | Risk | Mitigation |
|---|---|---|
| R1 | Snapshots ≠ device look (D1) | Always verify on a real device or emulator screenshot before saying "done" |
| R2 | ML Kit Nano blocked from the keyboard (not top app) | Gemma fallback in the keyboard; U3 test |
| R3 | `CF_TOKEN_ACCESS` returned no apps (null result) | Print `success`/`errors` per token before minting; never mint without the policy target found |
| R4 | adb pairing fails through WARP | Pause Cloudflare One; keep the pairing popup open |
| R5 | Server-tools path response shapes **UNVERIFIED** (stream ack, task poll, `parentId:null`) | Live test against `rex-casino` on bld-golden loopback `127.0.0.1:23002` |
| R6 | Two agents editing one tree | Assign disjoint paths (ui/ vs ime/ vs core/engine); stage files by name |

</risk_register>

<references>

## 7. Source-of-truth files

- `docs/SPEC.md`, `docs/DESIGN.md`, `docs/RESEARCH.md`
- `docs/KEYBOARD_SPEC.md` — the keyboard: gates, views, tests K1–K18, U1–U12
- `docs/design-tokens.json` + `docs/design-tokens.schema.json` (CI-validated)
- `docs/design-tokens.md` — the token schema in prose (closed-world rules, the `com.figma` extension)
- `tools/` — the lab checks: `python tools/tesseract_sync.py --check`, `python tools/tesseract_lab_check.py`, `python tools/check_lab_page.py`, `python tools/check_design_tokens.py`
- `docs/keyboard.schema.json` + `docs/keyboard-layout.json` (CI-validated; 6 views, 5 Room tables)
- `.github/workflows/android.yml` — token/layout validation, then `:core:test testDebugUnitTest assembleDebug`

</references>

<initialization_protocol>

## 8. Initialization Protocol

1. Read sections 1–7. Then run `git log --oneline -5` and confirm the head is `fc72313` or later.
2. Check that CI on the head is green. If it is red, fixing it is step 0.
3. Ask Chi for D1's phone screenshot. Do not change UI code before seeing it.
4. Post a numbered task list from §4 and work it in order. After each item: tests, an independent review, a push, then a short status to Chi.
5. Stop and ask at any gate in §5.

</initialization_protocol>

</project_framework>
