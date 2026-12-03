---
name: lattice-pr-review
description: Use when reviewing a change to lattice-edge before it merges, or when asked who reviews what. Gives the machine checks that need no reviewer model, the four review lenses, the findings format, and the rule that the builder never signs off on their own work.
---

# Reviewing a change in lattice-edge

The builder is not the reviewer. `docs/HANDOVER.md` says it; this skill says how to do it.

## 1. The machine checks first

```bash
scripts/review_preflight.sh origin/main
```

Twelve checks that need no opinion: the `:core` suite, the rule that only `ImeController.kt`
calls `.approve(` and only inside `apply()`, the guarded packages that may not name
`KeyWriter`, `InputConnection` or `currentInputConnection`, unfinished markers in the
changed files, and the six privacy switches compared line by line with the base commit
(`toolsEnabled = false`, `ephemeral = true`, `private = !cloudAllowed`,
`if (!savedAllowsCloud) return false`, the fail-closed gate, and the approval mint).

A review that skips these is an opinion. A review that starts here is evidence.

## 2. Then the four lenses, separately

One reviewer with one brief finds one class of problem. Four briefs find four classes.
Give each its own context, its own file list, and its own question.

| Lens | Asks |
| :--- | :--- |
| **Privacy** | Can any of the seven invariants be violated by this change? Gate order, reads on a sensitive field, approval before a write, cloud default-deny, ephemeral, tools off, stored text. |
| **Correctness** | Kotlin and concurrency: nullability, suspend boundaries, exception paths, sealed `when` exhaustiveness, what now interleaves, what a cancellation leaves behind. |
| **Adapter** | What does this do to the running app? What does CI compile that the reviewer cannot? What changes for the user, and is any of it a regression? |
| **Evidence** | Would a test fail if the rule broke? Is any test vacuous? Does the code match `docs/KEYBOARD_SPEC.md` and `docs/HANDOVER.md`? Is the commit message true? |

Each lens reports only. Nobody fixes during a review; the findings are triaged afterwards,
one by one, with the reason for every rejection.

## 3. The findings format

```
SEVERITY (blocker | should-fix | nit) — file:line — what is wrong — the risk — the fix
checked: <the specific things you verified>
```

A lens that finds nothing says "no findings" **and** lists what it checked, so the gap is
visible instead of silent.

## 4. What independence means here, honestly

* **Not independent:** the agent that wrote the change. It knows what it meant, and it
  will defend it. It never signs off on its own work.
* **Partly independent:** another agent of the same family with a fresh context and a
  written lens. It has no memory of writing the code and it is adversarial by brief, but
  it shares the blind spots of its base model. Lens separation reduces this; it does not
  remove it.
* **Independent:** a different model family, or a person. The same diff, the same lens,
  a different reader.

The preflight script is independent of all three. A finding that the machine agrees with
is the strongest kind.

## 5. The sign-off

The PR body carries a review block. It is filled by a reviewer who did not build the
change, and it names the commit it reviewed. Chi does not approve her own work either.
