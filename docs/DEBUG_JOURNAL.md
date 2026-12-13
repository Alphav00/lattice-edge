# On-phone journal

The Debug panel (Status > Debug) keeps only the last 100 events, so a few days of use push the
history out. The journal keeps the same events, plus a phone-state line after each reply, for up to
14 days, in a folder you can copy to the PC with adb. It is on by default and stays on the phone.

## What is written

One file per UTC day: `events-2026-12-13.jsonl`, in `/sdcard/Android/data/dev.lattice.edge/files/telemetry/`.
One JSON object per line:

| field | meaning |
|---|---|
| `v` | format version (1) |
| `s` | app start id; every start has a new one |
| `t` | time, milliseconds since 1970, UTC |
| `k` | kind: `session_start`, `device`, `route`, `first_token`, `done`, `turn_stats`, `fallback`, `error`, `engine_state`, `crash_native`, `anr`, ... (the Debug panel's kinds) |
| `e` | engine name, when there is one |
| `ms` | duration, when there is one |
| `d` | detail words and numbers, at most 300 characters |

`session_start` carries the app build, phone model and Android version. A `device` line follows every
`turn_stats` line: free memory, battery level and temperature, charging, thermal status.

**Not written on purpose:** prompt, reply, memory or screen text. The events hold timings, names and
counts; engine **error text** is kept (cut to 300 characters) and can rarely echo a fragment of input,
for example from a native or JSON error. As a second fence the journal masks card, ID and code-like digit
runs, e-mail addresses, and URL passwords and query strings (`JournalFormat`, built on `ScreenRedactor.mask`).
When a day's file reaches 1 MB a `journal_full` line marks the gap.

## Limits

14 days, 8 MB in all, 1 MB for one day's file (`JournalPolicy`). The newest day always stays. Cloud backup
and device transfer exclude the folder (`data_extraction_rules.xml`). **Uninstalling the app deletes the
journal**, so pull it before the one-time reinstall in `docs/device-update.md`.

Status > Debug > "Keep a journal for backup" turns it off; "Clear journal" deletes the files.

## Copy it to the PC

```
powershell -ExecutionPolicy Bypass -File scripts\pull-journal.ps1
```

Needs adb on PATH and one phone with USB debugging authorized. It copies into
`%USERPROFILE%\lattice-edge-backups\journal\` (change with `-BackupRoot`), never deletes or shortens a
backed-up day, appends the sha256 of each copied file to `pull-log.tsv`, and writes `summary.txt`
(events per kind, app starts, reply times, errors, fallbacks and process exits). `-WithCrashInfo` adds
`dumpsys activity exit-info` for the app. A copy of a day that does not extend the backed-up one (after a
reinstall or Clear on the same day) is saved beside it as `events-DAY.jsonl.<time>`, never over it.
Without a debug build nothing else is needed: adb's shell can read an app's `Android/data` folder on
Android 13 to 15. **Not yet checked on Android 16 (the Pixel 10)**: if the script reports no files after
the app has run, adb is blocked there and the app needs to write somewhere else; that is the first thing to test.

**The journal is private.** The repository is public: keep the backup folder out of issues and pull requests.
