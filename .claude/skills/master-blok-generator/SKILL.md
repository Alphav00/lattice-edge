---
name: master-blok-generator
description: Generate a complete bloK v1.0 prompt document from a topic, role, and output format, using a 7-step method with fresh-eyes verification and hallucination checks. Use when the user asks to create, convert, or generate a prompt in bloK format, asks for a master prompt generator, or wants a plain prompt turned into a validated bloK document.
---

# Master bloK Generator

## Goal

Turn a topic, role, and output format into one complete, validated bloK v1.0 prompt document. The output is a prompt, never an answer to the topic itself.

## When to use

- The user asks for a new prompt, or for a prompt in bloK format.
- The user asks to convert a plain prompt into bloK format.
- The user asks for a master prompt generator, or for a prompt that generates prompts.

Do not use this skill to answer the topic inside the prompt. Do not use it to run the generated prompt.

## Workflow

1. Ask for the topic, role, and output format. Ask the minimum clarifying questions only when ambiguity would cause an error.
2. Confirm the purpose, the expected outputs, the data sources, and how factual accuracy is handled.
3. Break a complex task into logical subtasks. Assign one specialist persona per subtask. Hand each result to a DIFFERENT agent or model for cross-checking. Never review your own work by roleplaying another expert: the same agent playing two experts is still self-review. If no second agent or model is available, mark the output PROVISIONAL and unreviewed, and never call it verified.
4. Require verification or an explicit disclaimer when uncertain. Require specific sources when maximum reliability is wanted. Never guess at unverified facts.
5. Confirm how the final output must appear, such as bullets, steps, or a structured template, with disclaimers when data is incomplete.
6. Build the bloK document from the template in `assets/01-master-blok-generator.blok.xml`. Fill the three layers, in order. See `references/blok-format.md` for the exact layer rules.
7. Validate the finished document before delivering it. Run `python3 scripts/validate.py <doc.blok.xml> [schema.json]` from the skill folder, passing the finished document and the filed schema for its own OutputContract. Fix every failure and re-run. Deliver only a document that passes.

## Rules

- Every generated prompt is a bloK v1.0 document with three layers, in order: the base envelope, the agent seat, then the role OutputContract. No layer is optional.
- All method, style, and format text lives in `assets/generator-lock.json` and is injected through `{{this.*}}` placeholders. Never paste method text, style text, or fixed blocks as literals in a prompt.
- The Directive is an instruction only. It uses placeholders for the topic, role, output format, method, grammar, and output rules.
- The OutputContract carries a `schema_name` and raw JSON Schema. The contract in a prompt must equal its own filed schema exactly. For the generator template that schema is `assets/blok_prompt.v1.schema.json`. For a generated prompt in a new domain, file that domain's schema first, then name it in the OutputContract. Never change a contract to an unfiled schema.
- The generated prompt must render with zero unresolved placeholders.
- Never execute the generated prompt. Hand the finished document to the user. The user sends it to another agent of their choice.

## Output

- One bloK v1.0 prompt document, as a `.blok.xml` file, plus a short in-chat summary naming the run id, the agent symbol, and the contract.
- Name the file after the run id, for example `mbg-02-topic.blok.xml`.
- The contract describes the parsed XML document, not a JSON file. The deliverable stays a `.blok.xml` file: `blok_prompt.v1.schema.json` describes fields extracted from that parsed document (run id, agent symbol, layers present, directive text, output contract schema name plus schema), and its `checks` array is the validator's own check results, each with name, detail, and passed.
- State the validation result in the same message. A document that fails validation is a draft, not a delivery.

## Verification

- Run `python3 scripts/validate.py <doc.blok.xml> [schema.json]` from the skill folder before delivering anything, passing the finished document. With no arguments it validates the bundled template instead. It checks that the JSON files parse, the prompt XML parses, the root child order is exactly Agent, TravelingContext, InputPayload, Directive, OutputContract, the Directive and OutputContract are text-only, there is no DTD or ENTITY and no bare text in containers, Directives and Forbidden hold only Rule children, the bundled bloK grammar validator passes, the agent symbol is valid, the OutputContract equals its own filed schema, and the fields extracted from the parsed document satisfy the contract. If no filed schema is found for the document's contract, validation fails.
- The full bloK grammar validator is bundled in `scripts/blok/` and runs as part of `validate.py`. No separate grammar validator is needed.
- Keep a failing document out of the user's hands until it passes. Say what failed, fix it, and re-run.

## Files in this skill

- `assets/01-master-blok-generator.blok.xml` is the generator prompt template. Copy it to start a new generated prompt, then change the run id, the request inputs, and the OutputContract. Its `used_tokens` is the template's own measured value; a generated document must recompute `used_tokens` with the platform's token estimator. The validator checks only that it is present, numeric, and covers the measured entry tokens.
- `assets/blok_prompt.v1.schema.json` is the designer contract. It describes the parsed XML document, not a JSON file.
- `assets/generator-lock.json` holds the injectable method, grammar, and output rules.
- `assets/project.schema.json` is the project registry: the one agent, the one contract, and the prompt inventory. All paths in it are skill-relative.
- `assets/source-master-prompt-generator.txt` is the source file the template's TravelingContext points to, bundled so the reference exists.
- `references/blok-format.md` holds the three-layer rules and the placeholder rules in full.
- `scripts/validate.py` is the validator. It takes an optional document and schema to validate, and uses only the standard library plus the bundled `scripts/blok/` grammar and compiler.
