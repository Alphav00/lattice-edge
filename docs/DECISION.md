# On-device decision model

Lattice Edge can pick among options or check one condition on the phone, with no text generation and no network. It uses the MediaPipe Decision Maker task (`com.google.mediapipe:tasks-decision` 1.3.0, the same MediaPipe version as the neural voice) and the EmbeddingGemma 2 740M model.

## The model

- File: `embeddinggemma-2-740m.litertlm`, 484,622,336 bytes, Apache-2.0, not gated.
- Source: `https://huggingface.co/litert-community/embeddinggemma-2-740m-litert-lm`.
- SHA-256: `e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c`. The download is checked against this size and hash; an import is checked for size and file type only.
- Stored in `models/decision/`, so it never becomes the chat model. Any file whose name contains `embeddinggemma` (a browser copy such as `embeddinggemma-2-740m (1).litertlm` or `Copy of embeddinggemma-2-740m.litertlm`, a `google_` prefix, the 270M file, a sibling build) is treated as a decision model wherever it is picked: the chat card's Import and a chat-model download URL send it here, the chat model list never shows it, and a renamed copy is caught by its exact size. The route is chosen from the picked file's name and size before anything is copied (#266): a decision-named file of another known size is refused at once with its size, and only the published 484,622,336-byte file installs. Settings > Models > Decision model downloads, imports (its own picker), tries and deletes it; each Models card shows only its own import status, and Delete or a new download clears the old line.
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

Rubric scoring (`ScoreQuestion`) is on the Decide screen only; the decide tool does not offer it yet.

## The Decide screen

The decision helper's own screen. It opens from Settings > Models > Decision model (Open Decide, once the model is on the phone) and from an empty chat with Decide on (Open the Decide screen). It sits over the tabs in the app frame; Close, the back gesture or a dock tab leave it.

- **Tabs:** Yes / No (`BooleanQuestion`), Choice (`ChoiceQuestion`, the same settings as the tool) and Score (`ScoreQuestion`, levels lowest first). The screen opens on the tab used last.
- **Inputs:** one situation shared by the tabs; the statement to check; options with a name and what each means (2 to 12); score levels (2 to 10). Every edit is saved at once in the app's private preferences (`lattice_decide`), which backup and device transfer exclude.
- **Answer first:** the verdict or pick, one line under it, then one probability bar per answer in the primary colour (the winner carries the Aero thin-film sheen), the confidence, what would change the answer, and a chip with the run time, CPU and the model. JSON shows the answer as the agent tool would see it.
- **Threshold:** Yes from 70% by default (Chi, 2026-12-12), in 5% steps from 5% to 95%. It is drawn as a line across the Yes bar. The slider starts at 70% every time the screen opens (Chi, 2026-12-12); the Reset button (with a confirmation) puts every input back to its default on the current tab and clears the photo and answers. Moving it re-reads the last answer: the verdict is `probability_yes >= threshold`, so no new run is needed.
- **Photos:** Camera (the system camera app writes one file in the app's cache, read and deleted at once) or Gallery (the system photo picker, no storage permission). The image is decoded with its EXIF rotation, cut to 768 px on the long side and re-encoded as JPEG in memory, as Google's Photo Check does, and the screen shows exactly those bytes. Photos are never saved. A photo goes through `evaluateJson(DecisionContext(text, imageBytes), schema)`, the only image call in `tasks-decision` 1.3.0, with the situation as text beside it. Whether the 740M file on the phone reads images is still to be checked on the Pixel; if it cannot (or the image call fails for any reason), the screen says so in one sentence, the model stays loaded and text decisions keep working; the raw cause goes to the log only. Photos are dropped from memory when the screen is left. The slider threshold never reaches the model: it gets the task default and the screen reads the verdict, so one prewarmed question serves every position.
- **Engine:** the same `DecisionHost` as the tool: one decision at a time, loaded on first use, released after two idle minutes.

Reference: Google's Decision Maker Android sample (tabs, result card, threshold, editors) and AI Edge Gallery's Decision Lab and Photo Check (latency chip, JSON toggle, photo handling), both Apache-2.0. Only the patterns were used; the screen is built from the app's own Kit and Aero components.

## The Decide switch in Chat

The Decide pill in Chat adds a short decision-helper instruction to that chat's system text, so Nano and Gemma lay out options, criteria, the downside and one recommendation. When the decide tool is offered, the instruction asks the model to call it and report the pick next to its own reasoning. The switch is stored per chat and starts off in a new chat.

## Not included

- No way for other apps or other computers to call the model. Agents reach it only through the app's own tools during a chat turn. An Android intent or a network endpoint would be separate work with its own permission design.
- No GPU or NPU delegate, and no Tensor G5 build of the model.
