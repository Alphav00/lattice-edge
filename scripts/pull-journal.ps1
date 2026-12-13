<#
.SYNOPSIS
  Copies the Pixel's Lattice Edge journal to the PC and keeps a growing backup.

.DESCRIPTION
  The app writes one file per UTC day (events-YYYY-MM-DD.jsonl) to
  /sdcard/Android/data/dev.lattice.edge/files/telemetry/ . This script pulls that folder with adb
  (no root, no debug build) into <BackupRoot>\journal\ . Files are only ever added or replaced by a
  newer copy of the same day, never deleted, so days the phone has already pruned (it keeps 14 days
  or 8 MB) stay in the backup. It then writes a short summary (summary.txt) and a pull-log.tsv line
  with the sha256 of every file copied.

  Each line is JSON: v, s (app start id), t (ms since epoch, UTC), k (kind), e (engine), ms, d (detail).
  It holds timings, engine and model-file names, counts, error words and phone state, never message text.

  THE JOURNAL IS PRIVATE. Keep the backup folder off GitHub: do not paste it into an issue or a pull
  request (the repository is public). -WithCrashInfo adds adb's own record of how the app's process
  ended; it is also private to this phone.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\pull-journal.ps1
  powershell -ExecutionPolicy Bypass -File scripts\pull-journal.ps1 -WithCrashInfo -Serial 1A2B3C
#>
[CmdletBinding()]
param(
  [string]$BackupRoot = (Join-Path $env:USERPROFILE 'lattice-edge-backups'),
  [string]$Serial = '',
  [string]$Package = 'dev.lattice.edge',
  [switch]$WithCrashInfo
)
$ErrorActionPreference = 'Stop'

# Not named Adb: a function called Adb would shadow adb and call itself.
function Invoke-Adb {
  if ($Serial) { & adb.exe -s $Serial @args } else { & adb.exe @args }
}

if (-not (Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue)) { throw 'adb is not on PATH. Install Android platform-tools first.' }

$devices = @((& adb.exe devices) | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if (-not $Serial -and $devices.Count -ne 1) {
  throw "Expected exactly one phone in the 'device' state, found $($devices.Count). Plug in one phone, accept the USB debugging prompt, or pass -Serial."
}

$remote = "/sdcard/Android/data/$Package/files/telemetry"
$listing = @(Invoke-Adb shell "ls $remote 2>/dev/null") | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^events-\d{4}-\d{2}-\d{2}\.jsonl$' }
if ($listing.Count -eq 0) {
  throw "No journal files in $remote . Either the app has not written any yet (open it, check Status > Debug: 'Keep a journal for backup' is on, send a message, run this again), or this Android version does not let adb read Android/data (not yet checked on Android 16). In that case tell Claude: the app can write somewhere else."
}

$journalDir = Join-Path $BackupRoot 'journal'
New-Item -ItemType Directory -Force -Path $journalDir | Out-Null
$stamp = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
$logPath = Join-Path $BackupRoot 'pull-log.tsv'

$copied = 0
foreach ($name in $listing) {
  $dest = Join-Path $journalDir $name
  $tmp = "$dest.part"
  Invoke-Adb pull "$remote/$name" $tmp | Out-Null
  if (-not (Test-Path $tmp)) { throw "adb pull did not produce $name" }
  # A day file only grows, so a pulled copy that starts with every byte of the backup's copy is the newer one.
  # Anything else (the phone's file is shorter, or was restarted by a reinstall or Clear) is kept beside it, never over it.
  if (Test-Path $dest) {
    $old = [IO.File]::ReadAllBytes($dest)
    $new = [IO.File]::ReadAllBytes($tmp)
    $isPrefix = $new.Length -ge $old.Length
    if ($isPrefix) { for ($i = 0; $i -lt $old.Length; $i++) { if ($old[$i] -ne $new[$i]) { $isPrefix = $false; break } } }
    if ($isPrefix -and $new.Length -eq $old.Length) { Remove-Item $tmp; continue }
    if (-not $isPrefix) {
      $dest = Join-Path $journalDir ($name + '.' + (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'))
    }
  }
  Move-Item -Force $tmp $dest
  $hash = (Get-FileHash -Algorithm SHA256 $dest).Hash.ToLower()
  Add-Content -Path $logPath -Value "$stamp`t$name`t$((Get-Item $dest).Length)`t$hash"
  $copied++
}

if ($WithCrashInfo) {
  $crashDir = Join-Path $BackupRoot 'crash-info'
  New-Item -ItemType Directory -Force -Path $crashDir | Out-Null
  $file = Join-Path $crashDir ("exit-info-" + (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ') + '.txt')
  Invoke-Adb shell "dumpsys activity exit-info $Package" | Set-Content -Path $file -Encoding UTF8
}

# Summary of everything in the backup: events per kind, sessions, errors and fallbacks, turn times.
$events = New-Object System.Collections.Generic.List[object]
$bad = 0
foreach ($f in (Get-ChildItem $journalDir -Filter 'events-*.jsonl' | Sort-Object Name)) {
  foreach ($line in [IO.File]::ReadLines($f.FullName)) {
    if (-not $line.Trim()) { continue }
    try { $events.Add(($line | ConvertFrom-Json)) } catch { $bad++ }
  }
}
$byKind = $events | Group-Object k | Sort-Object Count -Descending
$sessions = @($events | Select-Object -ExpandProperty s -Unique)
$first = if ($events.Count) { [DateTimeOffset]::FromUnixTimeMilliseconds(($events | Measure-Object t -Minimum).Minimum).UtcDateTime.ToString('u') } else { '-' }
$last = if ($events.Count) { [DateTimeOffset]::FromUnixTimeMilliseconds(($events | Measure-Object t -Maximum).Maximum).UtcDateTime.ToString('u') } else { '-' }
$done = @($events | Where-Object { $_.k -eq 'done' -and $null -ne $_.ms })
$out = New-Object System.Collections.Generic.List[string]
$out.Add("Lattice Edge journal summary, made $stamp")
$out.Add("Events: $($events.Count) in $($sessions.Count) app start(s), $first to $last (UTC). Lines skipped as unreadable: $bad")
$out.Add('')
$out.Add('Events by kind:')
foreach ($g in $byKind) { $out.Add(("  {0,-18} {1}" -f $g.Name, $g.Count)) }
if ($done.Count) {
  $ms = @($done | ForEach-Object { [double]$_.ms } | Sort-Object)
  $median = $ms[[int][math]::Floor(($ms.Count - 1) / 2)]
  $out.Add('')
  $out.Add("Finished replies: $($done.Count), median $([int]$median) ms, slowest $([int]$ms[-1]) ms")
}
$out.Add('')
$out.Add('Errors, fallbacks and process exits (newest 40):')
$notable = @($events | Where-Object { $_.k -in 'error', 'fallback', 'crash', 'crash_native', 'anr', 'low_memory', 'signaled', 'init_failure', 'excessive_resources' } | Sort-Object t -Descending | Select-Object -First 40)
if (-not $notable.Count) { $out.Add('  none') }
foreach ($e in $notable) {
  $when = [DateTimeOffset]::FromUnixTimeMilliseconds([int64]$e.t).UtcDateTime.ToString('MM-dd HH:mm:ss')
  $out.Add(("  {0}  {1}  {2}  {3}" -f $when, $e.k, $e.e, $e.d))
}
$out | Set-Content -Path (Join-Path $BackupRoot 'summary.txt') -Encoding UTF8

Write-Host "Copied $copied of $($listing.Count) day file(s) to $journalDir"
Write-Host "Summary: $(Join-Path $BackupRoot 'summary.txt')"
Write-Host 'This folder is private: do not post it to GitHub issues or pull requests.'
