"""Write the background-model measurement set: 10 summary prompts built from fixtures/context-eval.

Each prompt is one 6-exchange block as ContextCompressor.prompt builds it, with one needle fact (a code,
name or number the user stated) placed in it. The Debug measurement on the phone runs every prompt on
Gemini Nano and on the Gemma background conversation, and scores a summary by whether it keeps the
needle's key token. Output: app/src/debug/assets/background-eval.json (debug builds only).
Usage: python3 scripts/background_eval_prompts.py
"""
import json
import pathlib
import random

ROOT = pathlib.Path(__file__).resolve().parent.parent
HEAD = ("Summarise this part of an earlier conversation in at most 3 short sentences. "
        "Keep every fact the user stated (names, numbers, codes, dates, places, preferences) exactly as written. "
        "Write only the summary.\n\n")


# The token a good summary must keep, per needle (checked case-blind on the phone).
KEEP = {"locker": "4417", "dentist": "Okafor", "wifi": "PineHollow", "sister": "Ilse", "parking": "level 3", "budget": "18,500"}


def main():
    data = json.loads((ROOT / "fixtures/context-eval/topics.json").read_text())
    rng = random.Random(20261217)
    topics, needles = data["topics"], data["needles"]
    out = []
    for i in range(10):
        needle = needles[i % len(needles)]
        picks = rng.sample(topics, 5)
        msgs = [(t["asks"][0], t["answers"][0]) for t in picks]
        msgs.insert(rng.randrange(0, 6), (needle["say"], needle["ack"]))
        body = "".join(f"User: {u[:400]}\nAssistant: {a[:400]}\n" for u, a in msgs)
        out.append({"id": f"eval-{i + 1}", "needle": needle["id"], "keep": KEEP[needle["id"]], "prompt": HEAD + body})
    dest = ROOT / "app/src/debug/assets/background-eval.json"
    dest.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n")
    print(f"wrote {len(out)} prompts to {dest.relative_to(ROOT)}")
    for o in out:
        print(o["id"], o["needle"], "keep:", o["keep"])


if __name__ == "__main__":
    main()
