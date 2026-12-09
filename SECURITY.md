# Security Policy

## Supported Versions

Security fixes are applied to the `main` branch of `Alphav00/lattice-edge`.

| Branch / Release | Supported |
| --- | --- |
| `main` (latest) | Yes |
| Historical commits / branches | No |

## Reporting a Vulnerability

Please **do not** report security vulnerabilities through public GitHub issues, pull requests, or discussions.

Instead, report vulnerabilities privately using GitHub Private Vulnerability Reporting:

- [Open a private security advisory](https://github.com/Alphav00/lattice-edge/security/advisories/new)

Include:

1. A description of the vulnerability and affected component (`:app`, `:core`, IME gate, or CI workflow).
2. Steps to reproduce or a minimal proof of concept.
3. Any potential impact on device data, credential isolation, or network boundaries.

## Security Invariants

- **Fail-closed IME sensitivity gate:** Password, OTP, and never-AI fields must never be read, buffered, or transmitted to local or cloud models.
- **Ephemeral keyboard cloud requests:** Keyboard mode requests to Open WebUI must remain ephemeral with server-side chat persistence and tools disabled.
- **Cryptographic macro bundle verification:** Macro bundles are verified against pinned Ed25519 public keys (`k1`, `k2`); private signing keys are never stored in this repository.
- **No plaintext secrets or tenant IDs:** API tokens, keystores, and OIDC federation identifiers must be stored in GitHub Actions secrets/variables or encrypted local keystores, never in tracked source files.
