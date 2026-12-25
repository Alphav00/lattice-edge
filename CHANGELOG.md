# Lattice Edge changelog (release 2026-12-17)
All changes on the local branch `integration/2026-12-17`, built on main 479709e (2026-12-16). Nothing here is on GitHub yet; it ships as ONE pull request after every audit passes, Chi's phone run passes on the final build, and Chi says yes.
Format: Keep a Changelog (Added / Changed / Fixed / Removed / Known issues / Not phone-tested). Each build's own changelog sits in its Drive folder. Step numbers refer to that build's PHONE-SCRIPT.md.

## [Unreleased] (head 16aad4b, next build)
### Added
- Status > Event log "tools" line: which tools each reply was offered and why any were held back (Features tools-why). Steps T1-T4, at the top of the next script.
### Fixed
- Screen and Decide pictures are freed only after Gemini Nano is done with them (Features bitmap lease; answers the 7 Gemini findings behind the phase 2 and Decide-why rejections). Regression check: sections G and O.
### Removed (done, Bugs N1 + N2)
- Open WebUI and Chatterbox are removed. Web search gets its own sign-in setting.

## [ebb4f25] 2026-12-18
See CHANGELOG-ebb4f25.md. Hex Pilot slice 2 (plan card, approval code, screen check, Dissent); HexCore bubble see-through with no dot; UI U21 phone fixes.

## [5e9e38c] 2026-12-18
See CHANGELOG-5e9e38c.md. Hex Pilot slice 1; new Status screen; privacy fix (photo chats get no web tools); start-up profile; hardening r2-r4.

## [1e57fa7] 2026-12-18
See CHANGELOG-1e57fa7.md. Measured fallback waits; hardening r1; new chat header (under review); Hex on the Hub only; smoother screens.

## [e58b080 and earlier] 2026-12-17 20:00Z to 2026-12-18 06:33Z (heads 8bb878b to e58b080, 36 merge steps)
### Added
- QA harness: an on-phone test runner and backup/restore for test sprints (AUDIT_PASS r2).
- Built-in tools: fetch_url and web_search (via Chi's SearXNG), memory search over the wiki and lexicon, pictures described on the phone (Features phases 1-2).
- Chat controls: Stop, context size, regenerate, edit and delete; long chats pruned and summarised on the phone.
- Background model: a second Gemma conversation learns between turns; memory suggestions you keep or drop (AUDIT_PASS r2).
- Form filling on screen: HexCore fills fields after permission and visibly flies to each (AUDIT_PASS).
- Decide says why: a one-sentence reason after the answer.
- Assist panel opens listening; screen reading falls back to the screen guard when Android sends no screen.
- "Measure two models at once" (debug), for the two-model plan.
- Hex Lab: Hex colours and motion per theme; Settings > Memory tab; collapsible Settings cards; release-like `qa` build (R8 shrinking).
### Changed
- UI polish U1-U15: one spacing grid (raw dp literals 1006 on main to 607), theme signatures (HellScape cut corners and ember glow, Cold Occult hollow prism), one card heading style, one date format, one engine name table ("LiteRT-LM" for the on-device engine), plain words throughout (MiniMax audit round 2: 27 findings).
### Fixed
- GGUF import gate and re-fit notice; memory check before a cold model load (#145); decision model import (#266); keyboard Apply right after opening (#262); debug adb import and full-request recording (#267, #357).

## Before this release (main, PRs #1-#360, 2026-11-30 to 2026-12-16)
See plan/changelog/REVIEW-2026-11-30-to-2026-12-18.md for the full history.
