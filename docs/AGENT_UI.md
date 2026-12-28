# The phone agent: epics, journeys and wireframes

Written before any `AgentScreen` code. The design rules are the repo's: local models only, $0, one
confirmation for anything with a side effect, and no text stored that the user did not ask to keep.

## The three epics

| Epic | What it delivers | Sprints |
| :--- | :--- | :--- |
| **E1 Brain** | The six agent pieces as pure `:core` code with tests: template, chain, tools, memory, retrieval, loop. | S1 Templates and chains, S2 Tools and memory, S3 Retrieval and loop |
| **E2 Skin** | One Compose screen that runs the three demo tasks on the Pixel, wired to the real engines, tools and files. | S4 Wiring, S5 Screen |
| **E3 Proof** | Gates, two audits, the demo run on the phone, and one draft PR with receipts. | S6 Gates, S7 Audits, S8 PR |

### Sprints, day by day, with the exit test of each

| Sprint | Day | Work | Exit test |
| :--- | :--- | :--- | :--- |
| **S1 Templates and chains** | 1 morning | `PromptTemplate.kt`, `Chain.kt` | `:core:test --tests '*PromptTemplateTest*'` and `'*ChainTest*'` green |
| **S2 Tools and memory** | 1 late morning | tool binding view, `ConversationMemory.kt` | `:core:test --tests '*ConversationMemoryTest*'` and the tool scenarios in `AgentLoopTest` green |
| **S3 Retrieval and loop** | 1 afternoon | `Retrieval.kt`, `AgentLoop.kt` | `:core:test --tests '*RetrievalTest*'` and `'*AgentLoopTest*'` green |
| **S4 Wiring** | 2 morning | app adapters: engine, tool runner, embedder, template file, document picker | `:app:compileDebugKotlin` green |
| **S5 Screen** | 2 morning | `AgentScreen` + one 3-line entry point | app compiles; a screenshot on the Pixel is Chi's check |
| **S6 Gates** | 2 afternoon | the five gates plus the SLM harness | every gate output pasted into the PR body |
| **S7 Audits** | 2 afternoon | audit pass 1 (contracts), audit pass 2 (failures) | each finding quoted with file and line, fixed or listed |
| **S8 PR** | 2 afternoon | one draft PR, author Chi | PR link with receipts |

The exit test of each sprint is a command whose real output goes in the PR body. A sprint is not
done when the code compiles; it is done when its test line prints `BUILD SUCCESSFUL`.

### State

The agent screen keeps no state in the Composable. A plain Kotlin holder (`AgentViewModel`) owns the task, input, picked file, running flag, reply, failure, step list and history. The screen reads it through StateFlow and delegates taps to it. This keeps the state across recomposition and rotation.

## The three journeys, as taps on the Pixel

Every journey starts with the app already installed and the keyboard untouched.

### J1 Summary of a picked file

1. Tap the Lattice Edge icon.
2. Tap the Hub tile **Agent**.
3. Tap **Summarise a file**.
4. Tap **Pick a file**.
5. In the system file picker, tap a PDF or a `.txt` file.
6. Wait: the screen shows "reading", then "thinking", then the reply streams in.
7. Read three bullets. Each bullet ends with `[source <file name> part <n>]`.
8. Tap **Back** to return to the Hub.

Refused on purpose: a file that is not text or PDF shows "this file cannot be read on the phone".

### J2 Answer from my notes

1. Tap the Lattice Edge icon.
2. Tap **Agent**.
3. Tap **Answer from my notes**.
4. Type the question in the one line box, for example "how much salt in my bread".
5. Tap **Ask**.
6. Read the answer, and the quoted note line under it.
7. If the notes hold no answer, read "the notes do not hold that" and no quote.
8. Tap **Back**.

### J3 Two steps that end in an approved save

1. Tap the Lattice Edge icon.
2. Tap **Agent**.
3. Tap **Draft a note, then save it**.
4. Type what the note is about, for example "milk and tea".
5. Tap **Run**.
6. Read the drafted note, then the question: **Allow remember? Save note: ...**
7. Tap **Allow**.
8. Read "Saved" and the step list showing `draft`, `ask`, `save` as done.
9. Tap **Allow** again with **Deny** instead on a second run: read "not saved" and no note in Settings > Memory.

## Text wireframes for `AgentScreen`

One screen, one column, no tabs. Tokens only: `InstrumentSpacing` and `InstrumentSize`, never a raw
`N.dp` literal (the dp ratchet counts them).

### State A: the shelf (nothing picked)

```
+--------------------------------------------------+
| < Back            Agent                    (gear) |
|                                                  |
| What do you want to do?                          |
|                                                  |
| +----------------------------------------------+ |
| | Summarise a file                             | |
| | Three bullets, each with its source.         | |
| |                                  [Pick a file]| |
| +----------------------------------------------+ |
| +----------------------------------------------+ |
| | Answer from my notes                         | |
| | [ how much salt in my bread                 ]| |
| |                                      [ Ask ] | |
| +----------------------------------------------+ |
| +----------------------------------------------+ |
| | Draft a note, then save it                   | |
| | [ milk and tea                               ]| |
| |                                     [ Run  ] | |
| +----------------------------------------------+ |
|                                                  |
| Sources: none picked                             |
+--------------------------------------------------+
```

### State B: a run in progress

```
+--------------------------------------------------+
| < Stop            Agent                          |
|                                                  |
| Steps                                            |
|   [ok] draft     filled the template             |
|   [ok] find      read 4 passages from bread.txt  |
|   [..] ask       thinking                        |
|                                                  |
| Reply                                            |
|   Bread needs about 10 g of salt for 500 g of    |
|   flour. [source bread.txt part 1]               |
|                                                  |
+--------------------------------------------------+
```

### State C: a tool that needs a yes

```
+--------------------------------------------------+
|                                                  |
| Allow remember?                                  |
|                                                  |
| Save note: Buy oat milk and green tea.           |
|                                                  |
|            [ Deny ]            [ Allow ]         |
|                                                  |
+--------------------------------------------------+
```

### State D: refused or failed

```
+--------------------------------------------------+
| < Back            Agent                          |
|                                                  |
| ! No document text was found. Pick a file first. |
|                                                  |
|   [ Pick a file ]                                |
+--------------------------------------------------+
```

Rules the screen keeps:
- a failed step shows its own sentence and never a made-up answer;
- the tool dialog is the existing `ConfirmationBroker` sheet, not a second one;
- the step list is text, so a screen reader reads the run in order;
- nothing on this screen is stored; the document text stays in memory for the session only.
