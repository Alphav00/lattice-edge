<#
.SYNOPSIS
  Waits for the Pixel to connect over adb and runs scripts/pixel-e2e.ps1 each time it does.

.DESCRIPTION
  "Connected" means `adb devices -l` lists a Pixel in the `device` state (USB debugging
  authorized). A Pixel that shows up `unauthorized` gets a reminder, not a run.
  One run per connection: unplugging and plugging back in starts a new run, unless the last
  run for that phone started less than -MinGapMinutes ago (so a USB glitch does not re-run).
  Every option except -PollSeconds and -MinGapMinutes is passed on to pixel-e2e.ps1 as given,
  for example -Source Build, -SwitchIme or -Source Apk -Apk <file>. The watcher has no -Serial
  (it passes the serial that connected) and no -Interactive (it runs unattended).

  To start it at every logon, see docs/E2E_PIXEL.md, "Run it on every connect".

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e-watch.ps1
  powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e-watch.ps1 -Source Build -SwitchIme
#>
[CmdletBinding()]
param(
  [int]$PollSeconds = 5,
  [int]$MinGapMinutes = 10,
  [ValidateSet('Ci', 'Build', 'Apk', 'Installed')]
  [string]$Source = 'Ci',
  [string]$Apk = '',
  [string]$TestApk = '',
  [string]$OutRoot = '',
  [switch]$SkipBackup,
  [switch]$BackupModels,
  [switch]$SwitchIme,
  [string]$ExpectedCertDigest = '',
  [string]$Repo = '',
  [string]$Branch = '',
  [string]$TestPackage = '',
  [int]$LaunchWaitSec = 0,
  [switch]$SkipTtft,
  [string]$TtftEngines = '',
  [int]$TtftRuns = 0,
  [int]$TtftTimeoutSec = 0,
  [switch]$NoDesktopCopy
)

$ErrorActionPreference = 'Continue'
$e2e = [IO.Path]::Combine($PSScriptRoot, 'pixel-e2e.ps1')
$adb = (Get-Command adb -ErrorAction SilentlyContinue)
if ($adb) { $adb = $adb.Source }
else {
  foreach ($r in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, [IO.Path]::Combine($HOME, 'Android', 'Sdk'), $(if ($env:LOCALAPPDATA) { [IO.Path]::Combine($env:LOCALAPPDATA, 'Android', 'Sdk') }))) {
    if (-not $r) { continue }
    foreach ($n in @('adb.exe', 'adb')) {
      $p = [IO.Path]::Combine($r, 'platform-tools', $n)
      if (Test-Path $p) { $adb = $p; break }
    }
    if ($adb) { break }
  }
}
if (-not $adb) { Write-Error 'adb not found (PATH, ANDROID_HOME, ~/Android/Sdk)'; exit 1 }

# Forward what was given on the command line, minus the watcher's own options.
$pass = @{}
foreach ($k in $PSBoundParameters.Keys) {
  if ($k -in @('PollSeconds', 'MinGapMinutes')) { continue }
  $pass[$k] = $PSBoundParameters[$k]
}
if (-not $pass.ContainsKey('Source')) { $pass.Source = $Source }
if ($Source -eq 'Apk' -and -not $Apk) { Write-Error '-Source Apk needs -Apk <file>'; exit 1 }

$present = @{}   # serial -> $true while connected and already handled
$lastRun = @{}   # serial -> [datetime] of last run start
$warned = @{}
Write-Host "Watching for a Pixel every $PollSeconds s. Ctrl+C to stop."

while ($true) {
  $lines = & $adb devices -l 2>&1 | ForEach-Object { "$_" }
  $now = @{}
  foreach ($l in $lines) {
    if ($l -notmatch '^(\S+)\s+(device|unauthorized)\b') { continue }
    $serial = $Matches[1]; $state = $Matches[2]
    $now[$serial] = $true
    # adb lists no model: for an unauthorized device, so this check comes before the Pixel filter.
    if ($state -eq 'unauthorized') {
      if (-not $warned[$serial]) { Write-Host "$(Get-Date -Format HH:mm:ss)  $serial is unauthorized: accept the USB debugging prompt on the phone."; $warned[$serial] = $true }
      continue
    }
    if ($l -notmatch 'model:Pixel') { continue }
    if ($present[$serial]) { continue }
    $present[$serial] = $true
    if ($lastRun[$serial] -and ((Get-Date) - $lastRun[$serial]).TotalMinutes -lt $MinGapMinutes) {
      Write-Host "$(Get-Date -Format HH:mm:ss)  $serial reconnected within $MinGapMinutes min of the last run; skipping."
      continue
    }
    Write-Host "$(Get-Date -Format HH:mm:ss)  $serial connected; starting the E2E run."
    & $e2e -Serial $serial @pass
    $lastRun[$serial] = Get-Date   # stamped at the end, so the gap counts from when the run finished
    Write-Host "$(Get-Date -Format HH:mm:ss)  run finished with exit code $LASTEXITCODE. Waiting for the next connect."
  }
  foreach ($k in @($present.Keys)) { if (-not $now[$k]) { $present.Remove($k) } }
  foreach ($k in @($warned.Keys)) { if (-not $now[$k]) { $warned.Remove($k) } }
  Start-Sleep -Seconds $PollSeconds
}
