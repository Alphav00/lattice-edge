---
name: refine-host-port
description: Use when adding a new place to refine text in lattice-edge, such as an ACTION_PROCESS_TEXT selection action, a refine-only IME shell or an accessibility overlay. Gives the host contract, the scope each host can offer, the approval flow, and the tests to write.
---

# Adding a refine host

lattice-edge has one refine run and several doors. The keyboard is one door; a selection action
and an accessibility overlay are others. A new door is a new `RefinePort`, not a new copy of the
run.

## The run stays in core

`core/src/main/kotlin/dev/lattice/edge/ime/RefineSession.kt` owns the run:

1. Gate 0 refusal, before any read.
2. Scope resolution through `ScopeReader`.
3. Prompt assembly through `PromptBuilder`.
4. Cloud decision through `ImeRouterPolicy` (default-deny).
5. Routing through the `Router`, tools off, ephemeral.

The session never writes to a field and never mints an approval. It returns the `SourceRange`
the candidate belongs to, and the host applies it.

## The host contract

Implement `RefinePort` (it extends `FieldPort`):

| Member | Meaning |
|---|---|
| `currentEditor()` | the field identity, or null when the host lost it |
| `selected()` | the selected text, or null |
| `before(n)` / `after(n)` | text around the cursor, or null when the host cannot read it |
| `hostPackage()` | the package that owns the text, or null when unknown |
| `readRange(start, end)` | the text of a range, or null |
| `setSelection`, `commitText`, `beginBatchEdit`, `endBatchEdit` | the write path |

For a host that holds one string instead of a field, start from `RefineBufferPort` in core. It
has no surroundings: `before` and `after` are null, so only the selection is in scope.

## What each host can offer

| Host | Selection | Sentence | Host package | Writes back as |
|---|---|---|---|---|
| refine-only IME | yes | yes | from the editor | `commitText` |
| `ACTION_PROCESS_TEXT` | yes | no | often unknown | `EXTRA_PROCESS_TEXT` |
| accessibility overlay | node text | node text | from the node | `ACTION_SET_TEXT` |

An unknown host package is not a wildcard. Cloud stays off for it.

## The apply flow

1. The host calls `session.prepare(request)`.
2. `RefineOutcome.Ready` carries the source range and the router request; `RefineOutcome.Refused`
   carries a message that is safe to show.
3. The host runs the request and shows the diff (`DiffEngine`).
4. The user accepts. The host mints the approval itself and applies it: `FieldWriter` with the
   host's own port, one approval, one write.

Only `ImeController.apply()` may call `.approve(` inside `ime/`. A new host lives outside `ime/`
and mints its own approval.

## Tests to write

In `core/src/test/kotlin/dev/lattice/edge/ime/`, JVM only, no device:

- a sensitive field is refused before the first read;
- the selection is the scope when there is one;
- a sentence scope without surroundings is refused, not guessed;
- the cloud stays off without a matching rule, and an unknown package does not open it;
- the write is recorded once, with a single-use approval;
- the router events reach the host unchanged.

A host with Android glue gets its own app-module test for the glue only. The rule itself
belongs in `:core`, where it runs on every machine.
