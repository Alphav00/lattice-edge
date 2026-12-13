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

**Never written:** prompt, reply, memory or screen text. The events already hold none; as a second fence
the journal masks card, ID and code-like digit runs, e-mail addresses, and URL passwords and query strings
(`JournalFormat`, built on `ScreenRedactor.mask`).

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
`dumpsys activity exit-info` for the app. Without a debug build nothing else is needed: the folder is
readable by adb on Pixel phones through Android 15; if a future Android blocks it, the script says no files were found.

**The journal is private.** The repository is public: keep the backup folder out of issues and pull requests.
