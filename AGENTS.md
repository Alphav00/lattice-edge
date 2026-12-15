# Agents

Agents: one `batch/*` branch, `scripts/batch.ps1 dryrun -Full` green, one PR, Chi approves pushes.

- Start one batch branch from `origin/main` with `scripts/batch.ps1 start <name>`.
- Commit each build step locally. Run `scripts/batch.ps1 dryrun -Full` and make every gate pass before you ask to ship.
- Push and open a PR only after Chi says yes in chat. Open one PR per batch and never merge it.
- While another `batch/*` or `claude/*` PR is open, fold this change into that branch or close it first. CI fails a second agent PR.
