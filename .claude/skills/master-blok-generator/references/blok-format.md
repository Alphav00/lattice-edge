# bloK format reference

Source of truth for the format is the bundled project in `assets/`. This file
summarises it so an agent on any platform can follow it without the original
project open.

## The three layers, in order

Every prompt is a bloK v1.0 document with three layers. No layer is optional.

1. **Base blok schema.** The envelope: a `bloK_Execution` root element with
   `run_id`, `sprint`, and `grammar_version="1.0"`. Its children, in order,
   are `Agent`, `TravelingContext`, `InputPayload`, `Directive`,
   `OutputContract`. No bare text in containers, no DTD or ENTITY.
   The Directive is text only. The OutputContract is text-only JSON.
2. **Agent schema.** The seat doing the work. One `Agent` per prompt file,
   with a `symbol` matching `^@[A-Z0-9_]{2,16}$`. It carries `Role` and
   `Soul` as text, then `Directives` and `Forbidden`, each holding `Rule`
   elements only. An agent is registered in `assets/project.schema.json`
   before it is used.
3. **Role designer.schema.** The output contract. `OutputContract` carries
   a `schema_name` and raw JSON Schema as its text. The full JSON Schema
   file lives in `assets/` under the same name. The contract names what
   the prompt must return, not how the agent thinks.

## Placeholders, never literals

Style locks, fixed blocks, palette, canvas, the negative prompt, the
method, and the grammar rules are injected through `{{this.*}}`
placeholders from `assets/generator-lock.json`. Never paste them as
literal text in a prompt.

Render-time inputs are supplied per run, for example:

- `this.request.topic` — the topic or goal of the prompt being generated
- `this.request.role` — the role the generated prompt assigns
- `this.request.output_format` — how the generated prompt's output must appear

A generated prompt renders with zero unresolved `{{` placeholders before
it is used. A prompt that needs a style lock uses the placeholder. A
prompt that pastes a fixed block as literal text fails review.

## The generated document

A generated prompt is a `.blok.xml` file. The contract in
`assets/blok_prompt.v1.schema.json` describes that parsed XML
document, not a JSON file. Its fields are extracted from the parsed
document:

- `run_id`, from the root attribute, a non-empty string
- `agent`, the Agent symbol, matching `^@[A-Z0-9_]{2,16}$`
- `layers`, with `base`, `agent`, and `role` present as strings
- `directive`, the Directive text, a non-empty string containing at
  least one `{{this.*}}` placeholder
- `output_contract`, with a `schema_name` and a JSON Schema object
- `checks`, an array with at least one entry, each with `name`,
  `detail`, and `passed`. The checks array is the validator's own
  check results for that document.

See `assets/blok_prompt.v1.schema.json` for the full contract.

The OutputContract in a prompt must equal its own filed schema
exactly. For the generator template that schema is
`assets/blok_prompt.v1.schema.json`. A generated prompt in a new
domain carries its own contract: file that domain's schema first,
then name it in the OutputContract. Never change a contract to an
unfiled schema. When validating a generated document, pass its filed
schema as the second argument:
`python3 scripts/validate.py <doc.blok.xml> <schema.json>`.

`used_tokens` on TravelingContext is the document's own measured
value. Recompute it with the platform's token estimator when a
document is generated. The validator checks only that it is present,
numeric, and covers the measured entry tokens, never a specific value.

## Validation

`scripts/validate.py` runs the bundled bloK grammar validator
(`scripts/blok/grammar.py`, with `scripts/blok/compiler.py`) on every
document it validates, plus the structural checks in its own header:
root child order, text-only Directive and OutputContract, no DTD or
ENTITY, Rule-only children in Directives and Forbidden, and no bare
text in containers. No separate grammar validator is needed, and none
is referenced as if it were in the bundle.

## New projects

A new project copies `assets/project.schema.json` to its own root,
renames the project block, and keeps the layers block unchanged. A new
agent is registered in that file first, then used. A new contract gets
a file in `schemas/` first, then a `schema_name`.
