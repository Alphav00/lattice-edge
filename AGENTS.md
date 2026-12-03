# AGENTS.md — lattice-edge

Personal AI for Chi's Pixel 10: an always-on app plus a refine surface that never becomes a
second keyboard. Gboard stays the primary keyboard. Lattice Edge stays enabled as an IME so
Gboard's globe can reach it, and it never shows alphabetic input.

Owner: Chi. She judges by what she sees on the phone. Minimal coding on her side.

## 1. Read first

| File | What it settles |
|---|---|
| `docs/SPEC.md` | the product and its screens |
| `docs/KEYBOARD_SPEC.md` | the keyboard: gates, views, tests K1–K18, unknowns U1–U12 |
| `docs/DESIGN.md`, `docs/design-tokens.json` | the look; tokens are CI-validated |
| `docs/HANDOVER.md` | the open defects (D1–D4), the gates, the risk register |
| `docs/RESEARCH.md` | the engine research behind the ladder |

Then `git log --oneline -5` and check CI on that head. If CI is red, fixing it is step 0.

## 2. Invariants (never weaken)

These are the privacy contract of the product. A change that weakens one is a bug, even when
it makes a feature work.

- Gate 0 is fail-closed. Every field is sensitive until the never-AI list has loaded.
- No field read on a sensitive field. The refusal happens before the first read.
- A diff plus a single-use approval comes before any write.
- Cloud is default-deny: a rule must match the host package and the action.
- Keyboard and refine OWUI calls are ephemeral. Nothing is stored server-side.
- Tools are off on every keyboard and refine request.
- No typed text is stored anywhere.

Enforcement lives in `:core` (`SensitivityGate`, `ApplyGuard`, `ImeRouterPolicy`, `RefineSession`)
and is covered by JVM tests. Keep it there.

## 3. The refine core (Phase 1, 2026-12-03)

One run, three hosts. Only the port differs.

- `core/src/main/kotlin/dev/lattice/edge/ime/RefineSession.kt` — gate, scope, prompt, engine.
  It never writes to a field and never mints an approval.
- `core/src/main/kotlin/dev/lattice/edge/ime/RefinePort.kt` (in `ApplyGuard.kt`) — what a host
  offers: `selected()`, `before()`, `after()`, `hostPackage()`, plus `FieldPort` for writes.
- `core/src/main/kotlin/dev/lattice/edge/ime/RefineBufferPort.kt` — the selection-action shape,
  where the platform hands over one string and gets one string back.
- Hosts: P1 `ACTION_PROCESS_TEXT`, P2 the refine-only IME shell (the globe bridge), P3 the
  accessibility overlay. Build order P1, P3, P2.

The model stays out of the keystroke path: explicit chip action, streamed preview, then the
user accepts or undoes. Engine ladder: E0 Gemma 4 E2B / Gemini Nano on the phone (the baseline
to measure), E1 a small diffusion LM through llama.cpp JNI, E2 `Dream-v0-Instruct-7B` Q5_K_M on
the home GPU under a shared lock.

See `.agents/skills/refine-host-port/SKILL.md` before adding a host.

## 4. Where code goes

- `:core` is pure Kotlin and JVM-testable. Anything shared by two hosts belongs here.
- `:app` is Android. The keyboard lives in `app/src/main/kotlin/dev/lattice/edge/ime/`.
- A new refine host goes in `app/src/main/kotlin/dev/lattice/edge/refine/`, **not** in `ime/`.

`core/src/test/kotlin/dev/lattice/edge/ime/ArchRulesTest.kt` enforces this at source level:

- files under `ime/ai`, `ime/diff`, `ime/library`, `ime/views` must not mention `KeyWriter`,
  `InputConnection` or `currentInputConnection`;
- only `ImeController.kt` may call `.approve(`, and it must be inside `apply()`.

If a new host needs its own approval, it lives outside `ime/` and mints its own approval in its
own Apply handler.

## 5. Build and test

JDK 21 (Temurin). CI runs the full set:

```bash
./gradlew --no-daemon :core:test testDebugUnitTest assembleDebug
```

`:core` alone needs no Android SDK and is the fast loop:

```bash
export JAVA_HOME=/path/to/jdk-21
./gradlew --no-daemon -PcoreOnly=true :core:test
```

The app module needs the Android SDK (platform 37.2). On a machine without it, CI is the app's
compiler: push a branch, open a PR, and read the CI result.

Static gate (also in CI): `scripts/verify_macro_gate.py` and the guarded files must hold no
`TODO`, `FIXME`, placeholder or `...` markers. Write real code or real words.

## 6. Gates

Stop and ask Chi before:

- minting or changing Cloudflare Access;
- changing an OWUI model;
- installing software on her PC;
- any destructive operation;
- anything that publishes outside the repo (a push to `main`, a release).

Pushing a branch and opening a PR on this project is approved.

**Builder is not reviewer.** Every change gets an independent review before it is called done.
The PR body carries a review block that a second agent must fill in. Chi does not approve her
own work, and neither does the builder.

## 7. Secrets

Never print a secret. Never use `set -x`. Scripts start with `{ set +x; } 2>/dev/null`. Keys are
never deleted; every key goes to Golden Keys (sops plus a catalog entry).

## 8. House style

Status first. Short, plain language, phone-screen GFM. Clickable links. No placeholders in
commands: every command gets its expected output with it. Say what was not verified.
