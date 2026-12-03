---
name: lattice-ime-invariants
description: Use before changing any part of the lattice-edge keyboard, the refine run, the cloud gate or the diff-apply path. Lists the privacy invariants that must not weaken, the source-level rules the architecture test enforces, the checks to run, and the evidence a change must carry.
---

# Keyboard and refine invariants

lattice-edge reads other apps' text. That is only acceptable while the contract below holds.
Every change in the keyboard path, the refine path or the cloud gate must keep all of it.

## The contract (never weaken)

1. **Gate 0 is fail-closed.** Every field counts as sensitive until the never-AI list has loaded.
   A missing list means no reads, not "probably fine".
2. **No read before the gate.** The refusal happens before the first read of the field, not
   after the text was fetched.
3. **Diff plus single-use approval before any write.** One approval, one write, then it dies.
4. **Cloud is default-deny.** A rule must match the host package and the action. A saved prompt
   may carry its own permission; nothing else does.
5. **Keyboard and refine OWUI calls are ephemeral.** No chat record, no server-side history.
6. **Tools are off** on every keyboard and refine request.
7. **No typed text is stored anywhere.**

If a feature needs one of these bent, the feature is wrong. Change the feature.

## Where the rules live

| Rule | Code |
|---|---|
| fail-closed classification | `core/.../ime/SensitivityGate.kt` |
| scope read, gate refusal | `core/.../ime/RefineSession.kt` |
| cloud default-deny, tools off, ephemeral | `core/.../ime/ImeRouterPolicy.kt` |
| approval, single use, undo | `core/.../ime/ApplyGuard.kt` |

Put shared rules in `:core` and cover them with a JVM test. A rule that only lives in the app
module is a rule that the next host will forget.

## Source-level rules the build enforces

`core/src/test/kotlin/dev/lattice/edge/ime/ArchRulesTest.kt` fails the build when:

- a file under `app/.../ime/ai`, `ime/diff`, `ime/library` or `ime/views` mentions `KeyWriter`,
  `InputConnection` or `currentInputConnection`;
- any file other than `ImeController.kt` calls `.approve(`;
- `ImeController.kt` calls `.approve(` outside `apply()`.

A new refine host therefore lives in `app/.../refine/`, not in `ime/`, and mints its own
approval in its own Apply handler.

## The static gate

`scripts/verify_macro_gate.py` and the guarded files must contain no `TODO`, `FIXME`,
placeholder or `...` markers. Write the real code or the real word.

## Checks to run

```bash
export JAVA_HOME=/path/to/jdk-21
./gradlew --no-daemon -PcoreOnly=true :core:test
```

Then the full CI set, which also compiles the app and needs the Android SDK:

```bash
./gradlew --no-daemon :core:test testDebugUnitTest assembleDebug
```

A change to a privacy rule needs a test that fails without the rule. A change to a screen needs
a phone screenshot. A change to a prompt needs the byte-identical property of `PromptBuilder`
kept: same inputs, same output.

## Evidence a change carries

- the test that proves it, and its result;
- the files touched;
- what was not verified, stated plainly;
- an independent reviewer who did not write the change.
