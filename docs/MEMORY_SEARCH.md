# Memory search and the RAM panel

## What it does

Chat memory used to give the model the newest records until the block was full (2,400 characters on
device, 800 for Gemini Nano, 4,000 for Open WebUI). An old record that answered the question was left
out once newer ones filled the block.

With memory search, records that match the question move ahead of the newest-first order. Pinned
records still come first. Nothing else about the block changes: the same records are eligible, the same
caps apply, and `local-only` records still never reach Open WebUI.

## How it works

- The phone's own embedding model (EmbeddingGemma, through ML Kit GenAI Embeddings and AICore) turns
  text into a vector. The system service holds the model. The app ships no model file for this and
  keeps no model in its own memory.
- Each record is embedded once, when it is new or changed, after a chat turn and at most 24 records
  per turn. The vectors are kept in `files/memory-vectors.bin`, a cache that can be deleted at any time.
- A chat turn embeds only the question (at most 1.5 seconds, finding the model included; a phone
  without the model is asked again only after a minute) and compares it with the stored vectors
  in plain code. Records scoring 0.30 or more move up, best first.
- Wiki pages marked "Use in chat" and reaction lexicon entries are indexed and ranked the same way:
  a page as its title and body, an entry as "emoji = meaning". A matching page moves ahead of newer
  pages, and a matching entry ahead of more used ones. Pinned pages stay first.
- The 0.30 bar was measured with the public EmbeddingGemma-300m weights (`scripts/memory_search_eval.py`,
  17 records, pages and entries against 20 questions): 88% of true matches pass it, with 2 false hits
  in 324 unrelated pairs. A false hit only reorders the block; it adds nothing that was not eligible.
- Nothing runs between turns. There is no background service and no timer.
- If the phone has no embedding model, or anything fails, the block keeps its newest-first order.
  The app never starts a model download for this.

The rules are pure Kotlin in `core/.../memory/MemorySearch.kt` with JVM tests. The Android side is
`MemorySearchIndex` and `AicoreMemoryEmbedder` in `app/.../data/memory/`.

## Privacy

Vectors are made on the phone and stay on the phone. The Debug log gets counts and the model name,
never memory text or the question.

## The RAM panel

Status > Debug shows a "RAM and memory search" panel: phone RAM, free RAM, what must stay free, the
room left for more models, this app's own use, and the largest extra model file that would fit at
context windows of 4,096, 8,192, 16,384 and 32,768 tokens. The sizes follow the rule the engines
already obey (`MemoryBudget`): file size times 1.25, plus 256 MB, plus 64 KB per token of window.
They are estimates until measured with a real model.

## Phone check

1. Open Status, then the Debug tab, and scroll to "RAM and memory search". Note the numbers with no
   model loaded, then again after a chat reply from the on-device model.
2. In Settings > Memory add three records: "dog" = "My dog is called Juno", "tea" = "I drink green
   tea", "car" = "My car is blue".
3. With memory in chat on, send any message, wait for the reply, then send "What is my pet's name?".
4. Open Status > Debug again. The memory search line should read "On", with 3 of 3 memories, pages and reactions indexed
   and at least 1 matched. If it reads "Off: no embedding model on this phone", the phone does not
   offer the model and chat behaves as before.
5. The reply should name Juno.
6. In Memory > Wiki add a page "Bread recipe" with body "500 g flour, 350 g water, 10 g salt" and turn
   on "Use in chat". Send any message, wait for the reply, then ask "How much salt goes in my bread?".
   The reply should say 10 g.

## Not in this change

A separate small model for the memory layer and a tool for calling larger models on purpose.
