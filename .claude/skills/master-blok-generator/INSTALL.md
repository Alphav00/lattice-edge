# Install — master-blok-generator skill

Model-agnostic Agent Skill, following the Agent Skills open standard.
One folder, one `SKILL.md`. No platform-specific fields, no
platform-specific tools, no absolute paths. Copy the
`master-blok-generator` folder into any platform's skills directory.

## Where it goes

| Platform | Skills directory |
| --- | --- |
| Claude Code, personal | `~/.claude/skills/` |
| Claude Code, project | `.claude/skills/` |
| Codex | `.agents/skills/` |
| Gemini CLI | `~/.gemini/skills/` or project skills directory |
| Any other agent with Agent Skills support | its skills directory |

Example:

```sh
cp -r master-blok-generator ~/.claude/skills/
```

Start a new session after installing, so the platform picks up the
new skill.

## What is inside

- `SKILL.md` — the skill. Frontmatter `name` and `description` only,
  portable fields. The body is the workflow.
- `references/blok-format.md` — the three-layer bloK rules, loaded on demand.
- `scripts/validate.py` — the validator. Standard library only, plus the
  bundled `scripts/blok/` grammar and compiler. Run it from the skill
  folder with no arguments to validate the bundled template, or with a
  document to validate a generated prompt:
  `python3 scripts/validate.py <doc.blok.xml> [schema.json]`.
- `scripts/blok/` — the bloK grammar validator (`grammar.py`) and
  compiler (`compiler.py`), bundled verbatim. No separate grammar
  validator is needed.
- `assets/` — the project files: the generator prompt template, the
  designer schema, the bindings, the project registry, and the source
  file the template references.

## Check the install

```sh
cd master-blok-generator
python3 scripts/validate.py
```

Expect exit 0 with `FAILURES: 0`. To validate a generated prompt,
pass it explicitly, with its own filed schema:
`python3 scripts/validate.py my-prompt.blok.xml my-schema.json`.

## How this skill differs from the original project

The skill is a documented fork of the original Master bloK Generator
project. The assets differ from the original in these ways:

- `assets/generator-lock.json`: "Chi" is replaced with "the user" in
  the output rules, and the step-3 method text requires cross-checking
  by a different agent or model, with PROVISIONAL marking when no
  second agent is available. The first 40 characters of the method
  string are unchanged.
- `assets/01-master-blok-generator.blok.xml`: the TravelingContext
  `artifact_key` points to the bundled
  `assets/source-master-prompt-generator.txt` instead of the original
  workspace path, and `used_tokens` is the template's measured value
  for its own entries.
- `assets/project.schema.json`: every path is skill-relative
  (`assets/`, `scripts/validate.py`, `scripts/blok/`), and the
  routing rule names the user instead of Chi.
- `scripts/validate.py`: the workspace-bound validator is replaced
  with a portable one that takes a document and schema as arguments,
  checks any generated document (not just the template), and runs the
  bundled grammar validator.
- `assets/blok_prompt.v1.schema.json`: the description now states the
  contract describes the parsed XML document, not a JSON file.
- `assets/source-master-prompt-generator.txt`: the source file the
  template references, bundled so the reference exists.

## Use

Ask the agent to create, convert, or generate a prompt in bloK format.
The skill asks for topic, role, and output format, then returns one
validated bloK v1.0 prompt document. The agent must not execute the
generated prompt. The finished document goes to the user, who sends it
to another agent of their choice.
