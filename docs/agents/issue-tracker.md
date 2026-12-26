# Issue tracker: GitHub

Issues and specs for this repo live as GitHub issues in **`Alphav00/lattice-edge`**. Use the `gh` CLI for all operations.

`gh` infers the repo from `origin`, so run it inside a clone of this repo. If you run it anywhere else, add `-R Alphav00/lattice-edge` to every command.

`gh` must be logged in. On a fresh cloud VM it is not; run `gh auth login` once, or set `GH_TOKEN`.

## Finding the issue and the spec for a change

`/code-review` needs two things: the issue that started the change, and the spec it should match.

1. Read the commits of the change: `git log <fixed-point>..HEAD --oneline`. Copy every `#123`, `Closes #45` and `Refs #67`.
2. Fetch each one: `gh issue view <n> --json number,title,body,labels,comments`. If that prints "Could not resolve to a PullRequest", it is a PR: use `gh pr view <n> --json number,title,body,labels,comments`.
3. If no commit names an issue, look in `docs/PROJECT_BOARD.md` (source `docs/ontology/board.json`) for the card that matches the change. Cards name their issue numbers, and `docs/IMPLEMENTATION_PLAN.md` holds the triage table of issues with a verdict for each. Six cards have no issue: K1, K2, K3, K36, K37, K38. For those, the card is the spec.
4. If that fails, search: `gh issue list --state all --search "<branch name or feature words>"`.
5. The spec is the issue body plus any path it names. Standing specs in this repo: `docs/SPEC.md` (requirements F1, F2, ...), `docs/DESIGN.md`, `docs/IMPLEMENTATION_PLAN.md`, and `docs/DECISION.md` for the on-device decision model.
6. If nothing is found, stop and ask Chi where the spec is. Do not invent one.

## Conventions

- **Create an issue**: `gh issue create --title "..." --body "..."`. Use a heredoc for multi-line bodies.
- **Read an issue**: `gh issue view <n> --json number,title,body,labels,comments`.
- **List issues**: `gh issue list --state open --json number,title,body,labels,comments --jq '[.[] | {number, title, body, labels: [.labels[].name], comments: [.comments[].body]}]'` with the `--label` and `--state` filters you need.
- **Make an issue a sub-issue of a parent**: `gh issue create --parent <parent> ...`, or `gh issue edit <parent> --add-sub-issue <child>` (`gh` 2.94+). Without sub-issues, put `Part of #<parent>` at the top of the child body.
- **Blocking**: use GitHub's native issue dependencies. `gh issue create --blocked-by <n>,<n> ...` or `gh issue edit <child> --add-blocked-by <blocker>` (`gh` 2.94+). Otherwise put `Blocked by: #<n>, #<n>` at the top of the child body. A ticket is unblocked when every blocker is closed.
- **Count open blockers**: `gh api repos/Alphav00/lattice-edge/issues/<n> --jq .issue_dependencies_summary.blocked_by`.
- **Comment on an issue**: `gh issue comment <n> --body "..."`.
- **Apply or remove labels**: `gh issue edit <n> --add-label "..."` / `--remove-label "..."`.
- **Close**: `gh issue comment <n> --body "..."`, then `gh issue close <n>`.

Open work also appears on `docs/PROJECT_BOARD.md`, which is generated from `docs/ontology/board.json` by `scripts/build_ontology.py`. Edit the JSON, not the Markdown.

Write only to `Alphav00/lattice-edge`. Never write to another repo.

## Pull requests as a triage surface

**PRs as a request surface: no.** _(Set to `yes` if this repo treats external PRs as feature requests.)_

Issues and PRs share one number space here, so a bare `#489` may be either. Resolve with `gh pr view 489` and fall back to `gh issue view 489`. Read a PR with `gh pr view <n> --comments` and its diff with `gh pr diff <n>`.

## When a skill says "publish to the issue tracker"

Create an issue in `Alphav00/lattice-edge`.

## When a skill says "fetch the relevant ticket"

Read it as in **Read an issue** above.
