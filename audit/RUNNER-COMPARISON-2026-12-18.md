
## Revision after Gemini REVISE (19:4xZ)
Gemini confirmed the counts and claims above. It found gaps this comparison left out, all recorded here:
- Studio: `revenue.py` lets NaN/inf through; `plan()`/`run()` skip guardian R02/R09; `verify_log_chain` passes empty logs and cut tails, and doesn't check `order`; R11 only looks at top-level flags; a build node's own `kill_path` satisfies the kill-gate rule; `checkpoint.json` is overwritten non-atomically; `docs/RUNNER-STUDIO.md` (copied from the local project) describes the older a57cb31 dialect.
- Kotlin, as of 610ccdb: the toString() pin with its id/version fallback, the NaN/Inf cost bypass, sentinel collisions and dropped log lines, the cloud-only private check, a trusted side-effect flag, fetch_url SSRF, and no structural builder != auditor. Chi chose (19:27Z) to fix these in runner/governance-r1. The r1 and r2 status is in plan/gemini-audits/runner-gov-r1/.
- Scope: this comparison is unpatched 0c0c6fc. The reported 48-test corrective branch was never found (see ADDENDUM-pinned).
- Naming: Kotlin lattice-runner/graph@1, Studio's "graph@1" and LatticeNode declaration-graph.v1 are three separate schemas.
