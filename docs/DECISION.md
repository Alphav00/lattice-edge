# On-device decision model

Lattice Edge can pick among options or check one condition on the phone, with no text generation and no network. It uses the MediaPipe Decision Maker task (`com.google.mediapipe:tasks-decision` 1.3.0, the same MediaPipe version as the neural voice) and the EmbeddingGemma 2 740M model.

## The model

- File: `embeddinggemma-2-740m.litertlm`, 484,622,336 bytes, Apache-2.0, not gated.
- Source: `https://huggingface.co/litert-community/embeddinggemma-2-740m-litert-lm`.
- SHA-256: `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`. The download is checked against this size and hash; an import is checked for size and file type only.
- Stored in `models/decision/`, so it never becomes the chat model. Any file whose name starts with `embeddinggemma` (a browser copy such as `embeddinggemma-2-740m (1).litertlm`, the 270M file, a sibling build) is treated as a decision model wherever it is picked: the chat card's Import and a chat-model download URL send it here, the chat model list never shows it, and a renamed copy is caught by its exact size and refused on the chat card. Settings > Models > Decision model downloads, imports, tries and deletes it.
- Runs on the CPU (the documented default delegate), loaded on first use and closed after two idle minutes of a monotonic clock, also after a cancelled or failed call.
- Created the way the Decision Maker quickstart shows: `DecisionMakerOptions` with the model path and `setMaxNumTokens(512)`, then `prewarm` and `evaluate`. 512 is EmbeddingGemma 2's own token budget; the task chunks a longer situation into overlapping 512-token spans (documented for up to 2,048 tokens), which is why the first facts carry the most weight.
- The smaller `embeddinggemma-2-text-270m.litertlm` (165 MB) is not wired up. The 740M file also carries vision and audio towers that text decisions do not use.

## The decide tool

`decide` is one of the on-device tools, so Gemma calls it directly and Open WebUI models can call it when Settings > Send phone tools to Open WebUI is on. It needs no confirmation: it reads nothing from the phone and changes nothing.

| Argument | Meaning |
|---|---|
| `situation` | The facts the decision depends on, most important first, up to 4000 characters. |
| `options` | 2 to 12 choices, one per line as `key: description`, or a JSON object of key to description. |
| `question` | A yes or no check as one affirmative statement. Give `options` or `question`, not both. |

The answer is JSON text. A choice returns `pick`, `confidence`, a `ranked` list of options with probabilities, the `plausible` options (the model's 90% prediction set) and a `summary` sentence. A yes or no check returns `answer`, `probability_yes` and `confidence`. `warnings` appears when an option has no real description or a condition is negated. A missing model, bad arguments and engine failures come back as one plain sentence.

### Writing good calls

This follows the Decision Maker best practices for a bi-encoder:

- Give every option a self-contained description with concrete keywords, not a bare key.
- Phrase a condition as one affirmative statement. Ask separate questions for exceptions.
- Put the most important facts first in the situation.
- Prior normalization is on for choices, and the temperature is left at its default so the model's own calibration applies. A schema is prewarmed the first time it is seen.

Rubric scoring (`ScoreQuestion`) is not exposed yet.

## The Decide switch in Chat

The Decide pill in Chat adds a short decision-helper instruction to that chat's system text, so Nano and Gemma lay out options, criteria, the downside and one recommendation. When the decide tool is offered, the instruction asks the model to call it and report the pick next to its own reasoning. The switch is stored per chat and starts off in a new chat.

## Not included

- No way for other apps or other computers to call the model. Agents reach it only through the app's own tools during a chat turn. An Android intent or a network endpoint would be separate work with its own permission design.
- No GPU or NPU delegate, and no Tensor G5 build of the model.
