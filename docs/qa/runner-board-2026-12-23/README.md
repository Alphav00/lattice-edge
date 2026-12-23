# Runner Board QA Evidence — SUMMARIZE Test (`run-1798028829272`)

Wireless ADB Runner Board end-to-end test evidence for `summarize-page` v1 on Pixel 10 (`frankel`).

## Build & Run Metadata

- **Package**: `dev.lattice.edge`
- **Version**: `versionName=1.0.3`, `versionCode=1193`
- **SDK**: `minSdk=31`, `targetSdk=37`
- **Last Update Time**: `2026-12-23 02:48:23`
- **Device**: Pixel 10 (`product:frankel`, `model:Pixel_10`)
- **Run ID**: `run-1798028829272`
- **Graph**: `summarize-page` v1
- **Graph SHA-256**: `a3a9de5342bfb4d7af3c850f4b41bd2861afdbfb0d5c0b369056d51dbfd5dab5`
- **Input URL**: `https://example.com`
- **Device Run Log Path**: `files/runner/22135802f1d1e872.log`
- **Evidence Source Directory (BLD)**: `/home/ubuntu/runner_board_test_20261223/`

## Step-by-Step Timeline (`runner_22135802f1d1e872_final.log`)

| Seq | Node | Status | Event | Clock (ms) | Summary / Output |
| ---: | --- | --- | --- | ---: | --- |
| 0 | `@run` | `READY` | `RUN` | `1798028829275` | `=https://example.com` (`graph=summarize-page v1 sha=a3a9de5342bfb4d7af3c850f4b41bd2861afdbfb0d5c0b369056d51dbfd5dab5 log=v2`) |
| 1 | `url` | `DONE` | `RESULT` | `1798028829314` | `=https://example.com` (`input`) |
| 2 | `fetch` | `HELD` | `HELD` | `1798028829315` | `seat fetch_url unreachable; dropped back to hold` |
| 3 | `fetch` | `DONE` | `CONFIRMED` | `1798029046713` | Manual paste: `Example Domain: This domain is for use in documentation examples without needing permission.` (`pasted by Chi tokens=0 cost_micro=0`) |
| 4 | `ask` | `DONE` | `RESULT` | `1798029046717` | `prompt` — rendered instructions + fetched body without `https://example.com` |
| 5 | `summarize` | `HELD` | `HELD` | `1798029046719` | `seat cloud unreachable; dropped back to hold` |
| 6 | `summarize` | `DONE` | `CONFIRMED` | `1798029104444` | Drafted via Gemma on GPU, saved as `pasted by Chi tokens=0 cost_micro=0` |
| 7 | `audit` | `HELD` | `HELD` | `1798029104448` | `seat cloud unreachable; dropped back to hold` |
| 8 | `audit` | `DONE` | `CONFIRMED` | `1798029125405` | Manual paste: `pass` (`pasted by Chi tokens=0 cost_micro=0`) |
| 9 | `check` | `DONE` | `RESULT` | `1798029125407` | `branch` (`=pass`) |
| 10 | `result` | `DONE` | `RESULT` | `1798029125409` | `sink: summary passed audit` (`=pass`) |
| 11 | `@run` | `DONE` | `DONE` | `1798029125410` | Run completed |

Prior related run confirmed on BLD (`runner_1b07685d64d73216.log`): `run-1798012718768` (`=imgsrc.ru`, same graph SHA-256 `a3a9de5342bfb4d7af3c850f4b41bd2861afdbfb0d5c0b369056d51dbfd5dab5`) also failed at `fetch` with `seat fetch_url unreachable; dropped back to hold` before `stopped: user_stop` (`clk=1798027324132`).

## Gemma Draft Details (B2 `summarize`)

- Used **DRAFT WITH GEMMA** on GPU (`speculative true`): ~99 reply tokens + ~0 thinking tokens, 21.5 tok/s, 764 ms TTFT, 5360 ms total.
- Because the `ask` node prompt template drops the URL from `url` and places instructions in `{{input}}`, Gemma produced:
  - `* The content concerns documentation examples for a specific domain.`
  - `* It is intended for use in documentation examples without requiring permission.`
  - `* The instructions explicitly state to keep every number exact.`
  - `* The output should be summarized in five short bullet points.`
  - `* The page address is omitted as it was not provided in the material.`
- Saving the drafted step logged `pasted by Chi tokens=0 cost_micro=0` instead of attributing Gemma/GPU token telemetry.
- During streamed drafting on B2, `logcat_b2_gemma.txt` recorded 29 `GoogleInputMethodService.onStartInput()` calls between `07:31:08.294` and `07:31:12.879` (~160 ms apart, including 10 calls within the first 1.5 s), each paired with a `PackageConfigPersister` warning: `App-specific configuration not found for packageName: dev.lattice.edge and userId: 0`.

## Decide-Model Check

The `summarize-page` v1 graph (`runner_run-1798028829272.graph.json`) defines nodes strictly as:
`url` (`input`) → `fetch` (`tool`, seat `fetch_url`) → `ask` (`prompt`) → `summarize` (`model`, seat `cloud`) → `audit` (`model`, seat `cloud`) → `check` (`branch` on `audit`) → `result` (`sink`).
There is **no `decide` node** in the graph, and the decide model is never invoked during the run.

## Findings Summary

| Severity | Finding |
| --- | --- |
| MAJOR 1 | `seat fetch_url unreachable` blocks B1 `fetch` on every `summarize-page` run (confirmed on `run-1798028829272` and prior `imgsrc.ru` run `run-1798012718768`). |
| MAJOR 2 | `seat cloud unreachable` blocks B2 `summarize` and B3 `audit` (also referenced in `release-loop-template` and `ship-app-or-game-template`). |
| MAJOR 3 | A2 `ask` prompt template drops URL from A1 `url` and leaks instructions into `{{input}}`, causing Gemma draft to summarize instructions and omit `https://example.com`. |
| MAJOR 4 | `summarize-page` graph has no `decide` node and never invokes the decide model. |
| MINOR 1 | `DRAFT WITH GEMMA` logs step as `pasted by Chi tokens=0 cost_micro=0` instead of attributing Gemma/GPU tokens. |
| MINOR 2 | Redundant `GoogleInputMethodService.onStartInput()` calls (~160 ms apart; 10 within first 1.5 s, 29 total) during streamed drafting on B2. |
| NIT 1 | Tapping a `HELD`/Wait step on a "Stopped by you" run (B1) shows no Run/Resume/Retry button (only `<- My quests`). |
| NIT 2 | Repeated `PackageConfigPersister` warning `App-specific configuration not found for packageName: dev.lattice.edge and userId: 0` on every `onStartInput`. |

## Screenshots

- ![01_board_before.png](01_board_before.png)
- ![02_before_start.png](02_before_start.png)
- ![03_after_start_5s.png](03_after_start_5s.png)
- ![04_after_b1_save.png](04_after_b1_save.png)
- ![05_after_b2_gemma.png](05_after_b2_gemma.png)
- ![06_after_b2_save.png](06_after_b2_save.png)
- ![07_final_board_done.png](07_final_board_done.png)

## SHA-256 Verification Table (All 14 Evidence Files)

| File | Bytes | SHA-256 |
| --- | ---: | --- |
| `01_board_before.png` | 186427 | `41019cc6dbf76bdeccb6aa8df23481bf1a841199420e4672c3d9b2fccf1848ac` |
| `02_before_start.png` | 209463 | `30a012348eb025782635e7bdde6d4d3a169bc26a1f3ce50c902a639c9583fc02` |
| `03_after_start_5s.png` | 215870 | `9f0348579152701c7df73fbdaa3b737ed875dfb3339d271a460fa9b29b1865ba` |
| `04_after_b1_save.png` | 252894 | `3f80b355f658fe3b41d6980e8f86947e3e31b1e54802f2ef93559369e1cdda32` |
| `05_after_b2_gemma.png` | 315576 | `dc35445c4d8fa10969864d65ad2a2dbad9891af5461bd1623aa9e68b1016482f` |
| `06_after_b2_save.png` | 265287 | `da35a15c141c302eacdf3c58d444ef340fc61da03f3e6f78b6fde0bc6ef83efa` |
| `07_final_board_done.png` | 217744 | `ec130133a9448af4a1d2bd73c7fd5a5511b48866f418b41ac1d845ee18022d30` |
| `logcat_01.txt` | 208207 | `f79147977c803f8ec877a022d5deb15fe91fe70dd8ad2559720e973291ed4950` |
| `logcat_b2_gemma.txt` | 198742 | `fd8931375bc41be781af2d45871656f2e53a85b36326dfc657cc3814c430b05f` |
| `debug-events.tsv` | 7613 | `e5a47612a00dfd068779798ee91da25c28b56a0940c0287745c154d21dc95657` |
| `runner_22135802f1d1e872.log` | 806 | `2c44b75df73bc4e0c997018432a0599f004040ce2b008922a0a42740ec79c59b` |
| `runner_22135802f1d1e872_after_b1.log` | 1954 | `3ca6c5c68ba833dffbca133233661c7907ebc4c63b487312cc50206a9c581bbb` |
| `runner_22135802f1d1e872_final.log` | 3988 | `33aec5a60605e97ebb5d70e3a8f493b732e923cfced9b4a42af8fa2dcc0ca1e8` |
| `runner_run-1798028829272.graph.json` | 1584 | `1d6b4b58ac8c81c4b2f529c8282413e8cf57875ca2980418a1c46d4adeb05f39` |
