<#
.SYNOPSIS
  End-to-end test run for Lattice Edge on a connected Pixel. Procedure: docs/E2E_PIXEL.md.

.DESCRIPTION
  Stages, in order. A FAIL in a stage marked [gate] stops the run before anything that
  could lose data on the phone.
    0  Preflight          adb found, one authorized Pixel, battery and storage read   [gate]
    1  Baseline           versionCode/versionName; dumpsys and pm path must agree    [gate]
    2  Backup             app data copied off the phone with run-as tar (models opt-in) [gate]
    3  Get APK            from CI (main), a local Gradle build, or a file you pass      [gate]
                          (-Source Build: failing host unit tests stop here too)
    4  Signer + version   cert digest matches the BLD PC debug key, no downgrade        [gate]
    5  Install            adb install -r (never uninstalls), data still present after   [gate]
    6  Instrumented       androidTest APK run with am instrument (no Gradle uninstall)
    7  Launch smoke       cold start, pid stable, screenshot, UI dump, no FATAL
    8  Keyboard           IME registered/enabled; with -SwitchIme, opens it on a field (K1);
                          companion overlay's screen guard registered, overlay grant read
    8c First token        debug build's TTFT bench: each engine pinned (fallback off) plus one
                          AUTO route, -TtftRuns times each; screenshot per run; ttft.md table
    9  Log scan           FATAL / ANR / native crash lines for dev.lattice.edge
    10 Manual cases       model smoke M1-M3, keyboard K1-K24, companion overlay V1-V7,
                          chat context C1-C2, memory MS1-MS4, reactions R1-R5 and RX1-RX2, scratch pad SP1-SP3,
                          wiki WK1-WK3, screens U1-U9,
                          voice T1, T3, T6, NPU N1, decision model D1-D9; asked with -Interactive
  Writes report.md, results.json, logcat, screenshots and the backup to one run folder, then
  copies the screenshots, report.md and ttft.md to "Desktop\Lattice Edge E2E <run>" (-NoDesktopCopy to skip).
  Exit code: 0 when no stage FAILED, 1 otherwise, 2 when stopped at a gate.

  Works in Windows PowerShell 5.1 and PowerShell 7 (Windows, macOS, Linux).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e.ps1
  powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e.ps1 -Branch claude/my-feature   # CI build of an unmerged PR branch
  powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e.ps1 -Source Build -SwitchIme -Interactive
  powershell -ExecutionPolicy Bypass -File scripts\pixel-e2e.ps1 -Source Installed
#>
[CmdletBinding()]
param(
  [string]$Serial = '',
  [ValidateSet('Ci', 'Build', 'Apk', 'Installed')]
  [string]$Source = 'Ci',
  [string]$Apk = '',
  [string]$TestApk = '',
  [string]$OutRoot = '',
  [switch]$SkipBackup,
  [switch]$BackupModels,
  [switch]$SwitchIme,
  [switch]$Interactive,
  [string]$ExpectedCertDigest = '',
  [string]$Repo = 'Alphav00/lattice-edge',
  [string]$Branch = 'main',
  [string]$TestPackage = 'dev.lattice.edge.test',
  [int]$LaunchWaitSec = 8,
  [switch]$SkipTtft,
  [string]$TtftEngines = 'NANO,GEMMA,GGUF,AUTO',
  [int]$TtftRuns = 3,
  [int]$TtftTimeoutSec = 120,
  [switch]$NoDesktopCopy
)

$ErrorActionPreference = 'Continue'   # native stderr must not throw in Windows PowerShell 5.1
$Pkg = 'dev.lattice.edge'
$MainActivity = "$Pkg/.ui.MainActivity"
$ImeId = "$Pkg/.ime.LatticeImeService"
$CrashPkgPattern = 'ev\.lattice\.edge'   # matches the full name and the 15-char comm "ev.lattice.edge"
# BLD PC debug key (docs/device-update.md step 4). Pass -ExpectedCertDigest with the full
# 64-hex value to check every character; by default the known prefix and suffix are checked.
$CertPrefix = '892bb2ac'
$CertSuffix = 'f919e0'

$OnWindows = ($PSVersionTable.PSEdition -eq 'Desktop') -or ($IsWindows -eq $true)
$RepoRoot = Split-Path -Parent $PSScriptRoot
if (-not $OutRoot) { $OutRoot = [IO.Path]::Combine($HOME, 'lattice-edge-e2e-runs') }
$RunId = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')
$RunDir = [IO.Path]::Combine($OutRoot, $RunId)
New-Item -ItemType Directory -Force -Path $RunDir | Out-Null
$LogFile = [IO.Path]::Combine($RunDir, 'run.log')

$script:Results = New-Object System.Collections.Generic.List[object]
$script:Facts = [ordered]@{ run = $RunId; source = $Source; host = [Environment]::MachineName }
$script:Stopped = $false

# ---------------------------------------------------------------- helpers
function Write-Log([string]$msg) {
  $line = '{0}  {1}' -f (Get-Date).ToString('HH:mm:ss'), $msg
  Write-Host $line
  Add-Content -Path $LogFile -Value $line
}

function Add-Result([string]$Id, [string]$Name, [string]$Status, [string]$Detail = '') {
  $script:Results.Add([pscustomobject]@{ id = $Id; name = $Name; status = $Status; detail = $Detail })
  $color = switch ($Status) { 'PASS' { 'Green' } 'FAIL' { 'Red' } 'WARN' { 'Yellow' } default { 'Gray' } }
  Write-Host ('[{0}] {1} {2}  {3}' -f $Status, $Id, $Name, $Detail) -ForegroundColor $color
  Add-Content -Path $LogFile -Value ('[{0}] {1} {2}  {3}' -f $Status, $Id, $Name, $Detail)
}

function Stop-AtGate([string]$Id, [string]$Name, [string]$Detail) {
  Add-Result $Id $Name 'FAIL' $Detail
  Write-Log "STOPPED at gate $Id. Nothing after this stage ran, so the phone was not changed further."
  $script:Stopped = $true
  throw 'gate'
}

# Full path of a runnable program on PATH, or $null. Only applications count: this script's
# own `Adb` function would otherwise shadow adb.exe (names are case-insensitive). On Windows
# the extension must be in PATHEXT: an extensionless file such as a copied `gh` binary is
# found by Get-Command but PowerShell refuses to run it ("Cannot run a document").
function Resolve-Exe([string]$name) {
  $cands = @(Get-Command $name -CommandType Application -All -ErrorAction SilentlyContinue)
  if ($OnWindows) {
    $exts = @(($env:PATHEXT -split ';') | Where-Object { $_ } | ForEach-Object { $_.ToLowerInvariant() })
    $cands = @($cands | Where-Object { $exts -contains ([IO.Path]::GetExtension($_.Source).ToLowerInvariant()) })
  }
  if ($cands.Count -gt 0) { return $cands[0].Source }
  return $null
}

function Find-SdkTool([string]$name) {
  $onPath = Resolve-Exe $name
  if ($onPath) { return $onPath }
  $roots = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT,
    [IO.Path]::Combine($HOME, 'Android', 'Sdk'), [IO.Path]::Combine($HOME, 'Library', 'Android', 'sdk'))
  if ($env:LOCALAPPDATA) { $roots += [IO.Path]::Combine($env:LOCALAPPDATA, 'Android', 'Sdk') }
  foreach ($r in $roots) {
    if (-not $r) { continue }
    foreach ($sub in @('platform-tools')) {
      foreach ($ext in @('.exe', '')) {
        $p = [IO.Path]::Combine($r, $sub, "$name$ext")
        if (Test-Path $p) { return $p }
      }
    }
    $bt = [IO.Path]::Combine($r, 'build-tools')
    if (Test-Path $bt) {
      $dirs = Get-ChildItem $bt -Directory | Sort-Object { try { [version]($_.Name -replace '-.*$', '') } catch { [version]'0.0' } } -Descending
      foreach ($d in $dirs) {
        foreach ($ext in @('.bat', '.exe', '')) {
          $p = [IO.Path]::Combine($d.FullName, "$name$ext")
          if (Test-Path $p) { return $p }
        }
      }
    }
  }
  return $null
}

# Text adb call: returns lines, sets $script:AdbRc. A simple function (no param block) so
# arguments such as -r, -t, -d reach adb as text instead of binding as PowerShell parameters.
function Adb {
  $all = @()
  if ($Serial) { $all += @('-s', $Serial) }
  $all += $args
  $out = & $script:AdbExe @all 2>&1 | ForEach-Object { "$_" }
  $script:AdbRc = $LASTEXITCODE
  return $out
}

function AdbShell([string]$cmd) { return Adb shell $cmd }

# Binary adb output straight to a file. PowerShell pipes corrupt binary data, so on Windows
# Start-Process hands adb the file as its stdout, and elsewhere /bin/sh does the redirect.
# $adbArgs is passed to adb as written: quote any argument with spaces in it.
function Save-AdbBinary([string]$adbArgs, [string]$dest) {
  if (Test-Path $dest) { Remove-Item $dest -Force }
  if ($OnWindows) {
    $p = Start-Process -FilePath $script:AdbExe -ArgumentList "-s $Serial $adbArgs" `
      -RedirectStandardOutput $dest -NoNewWindow -Wait -PassThru
    if ($p.ExitCode -ne 0) { return $false }
  } else {
    $env:LE_ADB = $script:AdbExe; $env:LE_SERIAL = $Serial; $env:LE_DEST = $dest
    & /bin/sh -c "`"`$LE_ADB`" -s `"`$LE_SERIAL`" $adbArgs > `"`$LE_DEST`""
    $rc = $LASTEXITCODE
    Remove-Item Env:LE_ADB, Env:LE_SERIAL, Env:LE_DEST -ErrorAction SilentlyContinue
    if ($rc -ne 0) { return $false }
  }
  return (Test-Path $dest) -and ((Get-Item $dest).Length -gt 0)
}

# Lists a tar archive; returns $null when it is not a readable archive.
function Test-TarArchive([string]$path) {
  # On Windows use the built-in bsdtar: GNU tar from Git for Windows, often first on PATH,
  # reads a "C:\" path as host:path and fails with "Cannot connect to C: resolve failed".
  $tar = 'tar'
  if ($OnWindows -and $env:SystemRoot) {
    $sysTar = [IO.Path]::Combine($env:SystemRoot, 'System32', 'tar.exe')
    if (Test-Path $sysTar) { $tar = $sysTar }
  }
  $l = & $tar -tf $path 2>&1 | ForEach-Object { "$_" }
  if ($LASTEXITCODE -ne 0 -or @($l).Count -eq 0) { return $null }
  return @($l)
}

function Pull([string]$remote, [string]$local) {
  Adb pull $remote $local | Out-Null
  return ($script:AdbRc -eq 0) -and (Test-Path $local)
}

function Get-InstalledVersion {
  $d = AdbShell "dumpsys package $Pkg"
  $vc = ($d | Select-String -Pattern 'versionCode=(\d+)' | Select-Object -First 1)
  if (-not $vc) { return $null }
  $vn = ($d | Select-String -Pattern 'versionName=(\S+)' | Select-Object -First 1)
  $lu = ($d | Select-String -Pattern 'lastUpdateTime=(.+)$' | Select-Object -First 1)
  return [pscustomobject]@{
    code = [int]$vc.Matches[0].Groups[1].Value
    name = $(if ($vn) { $vn.Matches[0].Groups[1].Value } else { '' })
    updated = $(if ($lu) { $lu.Matches[0].Groups[1].Value.Trim() } else { '' })
  }
}

function Get-ApkVersionCode([string]$apkPath) {
  $aapt = Find-SdkTool 'aapt2'
  if (-not $aapt) { $aapt = Find-SdkTool 'aapt' }
  if (-not $aapt) { return $null }
  $b = & $aapt dump badging $apkPath 2>&1 | ForEach-Object { "$_" }
  $m = $b | Select-String -Pattern "versionCode='(\d+)'" | Select-Object -First 1
  if ($m) { return [int]$m.Matches[0].Groups[1].Value }
  return $null
}

function Find-LatestFile([string]$dir, [string]$filter) {
  if (-not (Test-Path $dir)) { return $null }
  $f = Get-ChildItem -Path $dir -Filter $filter -Recurse -File | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($f) { return $f.FullName }
  return $null
}

function Get-AppPid { return ((AdbShell "pidof $Pkg") -join ' ').Trim() }

function Get-UiDump([string]$name) {
  AdbShell 'rm -f /sdcard/le-e2e-window.xml' | Out-Null
  $o = AdbShell "uiautomator dump /sdcard/le-e2e-window.xml"
  if (($o -join ' ') -notmatch 'dumped to') { return $null }
  $local = [IO.Path]::Combine($RunDir, "$name.xml")
  if (Test-Path $local) { Remove-Item $local -Force }
  $ok = Pull '/sdcard/le-e2e-window.xml' $local
  AdbShell 'rm -f /sdcard/le-e2e-window.xml' | Out-Null
  if ($ok) { return $local }
  return $null
}

function Save-Screenshot([string]$name) {
  AdbShell "screencap -p /sdcard/le-e2e-shot.png" | Out-Null
  $local = [IO.Path]::Combine($RunDir, "$name.png")
  $ok = Pull '/sdcard/le-e2e-shot.png' $local
  AdbShell 'rm -f /sdcard/le-e2e-shot.png' | Out-Null
  if ($ok) { return $local }
  return $null
}

# ---------------------------------------------------------------- stages
function Stage0-Preflight {
  $script:AdbExe = Find-SdkTool 'adb'
  if (-not $script:AdbExe) { Stop-AtGate 'S0' 'adb found' 'adb not on PATH or in ANDROID_HOME/platform-tools' }
  $ver = (& $script:AdbExe version 2>&1 | Select-Object -First 1) -join ''
  $script:Facts.adb = "$ver"

  $lines = & $script:AdbExe devices -l 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match '^\S+\s+(device|unauthorized|offline)\b' }
  if ($Serial) { $lines = $lines | Where-Object { $_ -match ('^' + [regex]::Escape($Serial) + '\s') } }
  $unauth = $lines | Where-Object { $_ -match '\sunauthorized\b' }
  $ready = @($lines | Where-Object { $_ -match '\sdevice\b' -and $_ -match 'model:Pixel' })
  if ($ready.Count -eq 0 -and $unauth) {
    Stop-AtGate 'S0' 'Pixel connected' 'device is unauthorized: accept the USB debugging prompt on the phone'
  }
  if ($ready.Count -eq 0) { Stop-AtGate 'S0' 'Pixel connected' 'no authorized Pixel in adb devices -l' }
  if ($ready.Count -gt 1) { Stop-AtGate 'S0' 'Pixel connected' "more than one Pixel; pass -Serial ($(($ready | ForEach-Object { ($_ -split '\s+')[0] }) -join ', '))" }
  $script:Serial = ($ready[0] -split '\s+')[0]

  $model = ((AdbShell 'getprop ro.product.model') -join '').Trim()
  $sdk = ((AdbShell 'getprop ro.build.version.sdk') -join '').Trim()
  $rel = ((AdbShell 'getprop ro.build.version.release') -join '').Trim()
  $fp = ((AdbShell 'getprop ro.build.fingerprint') -join '').Trim()
  $bat = (AdbShell 'dumpsys battery') | Select-String -Pattern '^\s*level:\s*(\d+)' | Select-Object -First 1
  $level = $(if ($bat) { [int]$bat.Matches[0].Groups[1].Value } else { -1 })
  $df = (AdbShell 'df -h /data') | Select-Object -Last 1
  $script:Facts.serial = $Serial; $script:Facts.model = $model; $script:Facts.android = "$rel (API $sdk)"
  $script:Facts.fingerprint = $fp; $script:Facts.battery = $level; $script:Facts.data_df = "$df"
  Add-Result 'S0' 'Pixel connected' 'PASS' "$model, Android $rel (API $sdk), serial $Serial"
  if ($level -ge 0 -and $level -lt 20) { Add-Result 'S0b' 'Battery' 'WARN' "$level% (below 20%; long model runs may be throttled)" }
  else { Add-Result 'S0b' 'Battery' 'PASS' "$level%" }
}

function Stage1-Baseline {
  $v = Get-InstalledVersion
  $dumpRc = $script:AdbRc
  $script:Before = $v
  # A second opinion from the package manager. If dumpsys came back empty for a moment (adb
  # hiccup, changed output), "not installed" would skip the backup and install over the app
  # with no copy of its data. When the two disagree, or adb failed, stop here.
  $pm = @(AdbShell "pm path $Pkg" | ForEach-Object { $_.Trim() } | Where-Object { $_ })
  $pmRc = $script:AdbRc
  $pmInstalled = @($pm | Where-Object { $_ -match '^package:' }).Count -gt 0
  $pmOther = @($pm | Where-Object { $_ -notmatch '^package:' })
  $state = ((Adb get-state) -join '').Trim()
  if ($state -ne 'device') {
    Stop-AtGate 'S1' 'Installed version read' "adb get-state says '$state', not 'device'; reconnect and run again"
  }
  if ($v -and -not $pmInstalled) {
    Stop-AtGate 'S1' 'Installed version read' "dumpsys shows versionCode $($v.code) but pm path shows no package (rc $($pmRc), $($pm -join ' ')); run again"
  }
  if (-not $v -and $pmInstalled) {
    Stop-AtGate 'S1' 'Installed version read' "pm path shows the app ($($pm -join ' ')) but dumpsys gave no versionCode (rc $dumpRc); run again"
  }
  if (-not $v -and $pmOther.Count -gt 0) {
    Stop-AtGate 'S1' 'Installed version read' "dumpsys gave no versionCode and pm path printed '$($pmOther -join ' ')'; cannot tell if the app is installed"
  }
  if ($v) {
    $script:Facts.before = "$($v.code) ($($v.name)), updated $($v.updated)"
    Add-Result 'S1' 'Installed version read' 'PASS' $script:Facts.before
  } else {
    $script:Facts.before = 'not installed'
    Add-Result 'S1' 'Installed version read' 'WARN' 'dev.lattice.edge is not installed on the phone'
  }
}

# Paths that must be in the data backup of an app that has been used: the chat database and
# the settings DataStore (docs/device-update.md step 3 names both).
$RequiredBackupPaths = @('databases/lattice-edge.db', 'files/datastore')

function Stage2-Backup {
  $script:BackupOk = $false
  if (-not $script:Before) { Add-Result 'S2' 'Backup app data' 'SKIP' 'app not installed (dumpsys and pm path agree)'; return }
  if ($SkipBackup) { Add-Result 'S2' 'Backup app data' 'SKIP' '-SkipBackup given'; return }
  AdbShell "am force-stop $Pkg" | Out-Null
  $top = AdbShell "run-as $Pkg ls -a ."
  if (($top -join ' ') -match 'not debuggable|unknown package|run-as:') {
    Stop-AtGate 'S2' 'Backup app data' "run-as refused ($(($top -join ' ').Trim())); install a debug build or pass -SkipBackup"
  }
  Set-Content -Path ([IO.Path]::Combine($RunDir, 'app-dir-listing.txt')) -Value (AdbShell "run-as $Pkg ls -laR databases shared_prefs no_backup files")
  $topNames = $top | ForEach-Object { $_.Trim() } | Where-Object { $_ -and $_ -notin @('.', '..', 'cache', 'code_cache', 'files', 'lib') }
  $fileNames = (AdbShell "run-as $Pkg ls files") | ForEach-Object { $_.Trim() } |
    Where-Object { $_ -and $_ -ne 'models' -and $_ -notmatch 'No such file' } | ForEach-Object { "files/$_" }
  $paths = @($topNames) + @($fileNames)
  if ($paths.Count -eq 0) {
    Stop-AtGate 'S2' 'Backup app data' 'run-as found no data folders to copy. If the app was never opened, pass -SkipBackup; otherwise run again'
  }
  $tarPath = [IO.Path]::Combine($RunDir, 'lattice-edge-data.tar')
  # Each path in single quotes for the phone's shell, so names with spaces stay one argument.
  $quoted = ($paths | ForEach-Object { "'" + ($_ -replace "'", "'\''") + "'" }) -join ' '
  $ok = Save-AdbBinary "exec-out `"run-as $Pkg tar cf - $quoted`"" $tarPath
  $listing = $null
  if ($ok) { $listing = Test-TarArchive $tarPath }
  if (-not $listing) {
    Stop-AtGate 'S2' 'Backup app data' "tar did not produce a readable archive ($tarPath)"
  }
  Set-Content -Path ($tarPath + '.list.txt') -Value $listing
  # adb exec-out does not return the phone-side tar exit code, so a tar that skipped a path
  # still gives a readable archive. Every path asked for, and the required ones, must be in it.
  $want = @($paths) + @($RequiredBackupPaths | Where-Object { $_ -notin $paths })
  $absent = @($want | Where-Object {
      $pat = '^' + [regex]::Escape($_.TrimEnd('/')) + '(/|$)'
      -not ($listing | Where-Object { $_ -match $pat } | Select-Object -First 1)
    })
  if ($absent.Count -gt 0) {
    Stop-AtGate 'S2' 'Backup app data' "backup is missing: $($absent -join ', '). Nothing was installed; check the app on the phone, or pass -SkipBackup only if it holds nothing to keep"
  }
  $script:BackupDbs = @($listing | Where-Object { $_ -match '^databases/[^/]+\.db$' })
  $script:BackupOk = $true
  Add-Result 'S2' 'Backup app data' 'PASS' "$($listing.Count) entries, $([math]::Round((Get-Item $tarPath).Length / 1MB, 1)) MB, dbs: $($script:BackupDbs -join ', ')"
  if ($BackupModels) {
    $mTar = [IO.Path]::Combine($RunDir, 'lattice-edge-models.tar')
    $mOk = Save-AdbBinary "exec-out `"run-as $Pkg tar cf - files/models`"" $mTar
    $mList = $null
    if ($mOk) { $mList = Test-TarArchive $mTar }
    if ($mList) {
      Set-Content -Path ($mTar + '.list.txt') -Value $mList
      Add-Result 'S2m' 'Backup models' 'PASS' "$($mList.Count) entries, $([math]::Round((Get-Item $mTar).Length / 1MB)) MB"
    } else { Stop-AtGate 'S2m' 'Backup models' "tar did not produce a readable archive ($mTar)" }
  }
}

function Resolve-TestApk {
  if (-not $TestApk) { return }
  if (-not (Test-Path $TestApk)) { Stop-AtGate 'S3' 'Get APK' "-TestApk not found: '$TestApk'" }
  $script:TestApkPath = (Resolve-Path $TestApk).Path
}

function Stage3-GetApk {
  switch ($Source) {
    'Installed' {
      # -TestApk still applies: run a locally built androidTest APK against the installed app.
      Resolve-TestApk
      Add-Result 'S3' 'Get APK' 'SKIP' 'testing the build already on the phone'
      return
    }
    'Apk' {
      if (-not $Apk -or -not (Test-Path $Apk)) { Stop-AtGate 'S3' 'Get APK' "-Apk path missing or not found: '$Apk'" }
      $script:AppApk = (Resolve-Path $Apk).Path
      Resolve-TestApk
      Add-Result 'S3' 'Get APK' 'PASS' $script:AppApk
    }
    'Ci' {
      $gh = Resolve-Exe 'gh'
      if (-not $gh) { Stop-AtGate 'S3' 'Get APK' 'gh CLI not found; install it or use -Source Build' }
      # main builds on push; other branches build only on their pull request. --event keeps a
      # pull request whose head branch is also called main (from a fork) out of the main pick.
      $ghEvent = $(if ($Branch -eq 'main') { 'push' } else { 'pull_request' })
      # stderr goes to its own file so a gh notice cannot break the JSON on stdout.
      $ghErr = [IO.Path]::Combine($RunDir, 'gh-stderr.txt')
      $json = & $gh run list -R $Repo --workflow android --branch $Branch --event $ghEvent --status success --limit 1 --json databaseId,headSha,createdAt 2> $ghErr | ForEach-Object { "$_" }
      $ghRc = $LASTEXITCODE
      $errTxt = $(if (Test-Path $ghErr) { ((Get-Content $ghErr) -join ' ').Trim() } else { '' })
      if ($ghRc -ne 0) { Stop-AtGate 'S3' 'Get APK' "gh run list failed (exit $ghRc): $errTxt (try: gh auth login)" }
      $run = $null
      try { $run = ($json -join "`n") | ConvertFrom-Json | Select-Object -First 1 }
      catch { Stop-AtGate 'S3' 'Get APK' "gh run list output is not JSON: $(($json -join ' ').Trim()) $errTxt" }
      if (-not $run) { Stop-AtGate 'S3' 'Get APK' "no successful android run on branch '$Branch' (CI builds a branch only while it has an open pull request)" }
      $dl = [IO.Path]::Combine($RunDir, 'apk')
      $o = & $gh run download $run.databaseId -R $Repo -n lattice-edge-debug-apk -D $dl 2>&1 | ForEach-Object { "$_" }
      $script:AppApk = Find-LatestFile $dl '*.apk'
      if (-not $script:AppApk) { Stop-AtGate 'S3' 'Get APK' "download failed: $($o -join ' ')" }
      $script:Facts.ci_run = "$Branch run $($run.databaseId) @ $($run.headSha.Substring(0, 7)) ($($run.createdAt))"
      Add-Result 'S3' 'Get APK' 'PASS' "CI run $($script:Facts.ci_run)"
      Resolve-TestApk
    }
    'Build' {
      $gw = $(if ($OnWindows) { [IO.Path]::Combine($RepoRoot, 'gradlew.bat') } else { [IO.Path]::Combine($RepoRoot, 'gradlew') })
      $gLog = [IO.Path]::Combine($RunDir, 'gradle.log')
      Push-Location $RepoRoot
      try {
        Write-Log 'Gradle: :core:test testDebugUnitTest (host unit tests)'
        & $gw --no-daemon :core:test testDebugUnitTest *>&1 | ForEach-Object { "$_" } | Set-Content -Path $gLog -Encoding UTF8
        $uRc = $LASTEXITCODE
        if ($uRc -ne 0) {
          # A failing unit test stops the run before anything is installed, as -Source Ci only takes green runs.
          Stop-AtGate 'S3u' 'Host unit tests' "failed (exit $uRc); see gradle.log and $RepoRoot\core\build\reports\tests and $RepoRoot\app\build\reports\tests"
        }
        Add-Result 'S3u' 'Host unit tests' 'PASS' ':core:test testDebugUnitTest'
        Write-Log 'Gradle: assembleDebug assembleDebugAndroidTest'
        & $gw --no-daemon assembleDebug assembleDebugAndroidTest *>&1 | ForEach-Object { "$_" } | Add-Content -Path $gLog -Encoding UTF8
        $rc = $LASTEXITCODE
      } finally { Pop-Location }
      if ($rc -ne 0) { Stop-AtGate 'S3' 'Get APK' 'assembleDebug failed; see gradle.log' }
      $script:AppApk = Find-LatestFile ([IO.Path]::Combine($RepoRoot, 'app', 'build', 'outputs', 'apk', 'debug')) '*.apk'
      $script:TestApkPath = Find-LatestFile ([IO.Path]::Combine($RepoRoot, 'app', 'build', 'outputs', 'apk', 'androidTest', 'debug')) '*.apk'
      $sha = ((& git -C $RepoRoot rev-parse --short HEAD 2>&1) -join '').Trim()
      $script:Facts.build_commit = $sha
      Add-Result 'S3' 'Get APK' 'PASS' "local build at $sha"
    }
  }
}

function Stage4-Verify {
  if ($Source -eq 'Installed') { Add-Result 'S4' 'Signer and version' 'SKIP' 'no new APK'; return }
  $apksigner = Find-SdkTool 'apksigner'
  if (-not $apksigner) { Stop-AtGate 'S4' 'Signer matches BLD key' 'apksigner not found in Android SDK build-tools' }
  $certs = & $apksigner verify --print-certs $script:AppApk 2>&1 | ForEach-Object { "$_" }
  if ($LASTEXITCODE -ne 0) {
    Stop-AtGate 'S4' 'Signer matches BLD key' "apksigner verify failed (exit $LASTEXITCODE): $(($certs | Select-Object -First 3) -join ' ')"
  }
  $m = $certs | Select-String -Pattern 'certificate SHA-256 digest:\s*([0-9a-fA-F]+)' | Select-Object -First 1
  if (-not $m) { Stop-AtGate 'S4' 'Signer matches BLD key' "apksigner gave no digest: $($certs -join ' ')" }
  $digest = $m.Matches[0].Groups[1].Value.ToLower()
  $script:Facts.cert = $digest
  $match = $(if ($ExpectedCertDigest) { $digest -eq $ExpectedCertDigest.ToLower() } else { $digest.StartsWith($CertPrefix) -and $digest.EndsWith($CertSuffix) })
  if (-not $match) { Stop-AtGate 'S4' 'Signer matches BLD key' "digest $digest is not the BLD PC debug key; install would fail (docs/build-signing.md)" }
  Add-Result 'S4' 'Signer matches BLD key' 'PASS' "$($digest.Substring(0, 8)) to $($digest.Substring($digest.Length - 6))"

  $newCode = Get-ApkVersionCode $script:AppApk
  $script:Facts.new_version = $newCode
  if ($null -eq $newCode) { Add-Result 'S4v' 'No downgrade' 'WARN' 'aapt2 not found; versionCode not compared' }
  elseif ($script:Before -and $newCode -lt $script:Before.code) {
    $hint = $(if ($Source -eq 'Build') { ' A local build has versionCode 1. For androidTest on this phone, use -Source Installed -TestApk (docs/E2E_PIXEL.md)' } else { '' })
    Stop-AtGate 'S4v' 'No downgrade' "APK versionCode $newCode is lower than the phone's $($script:Before.code); pick a newer build.$hint"
  } else { Add-Result 'S4v' 'No downgrade' 'PASS' "APK $newCode vs phone $(if ($script:Before) { $script:Before.code } else { 'none' })" }
}

function Stage5-Install {
  if ($Source -eq 'Installed') { Add-Result 'S5' 'Install over' 'SKIP' 'no new APK'; return }
  if ($script:Before -and -not $SkipBackup -and -not $script:BackupOk) {
    Stop-AtGate 'S5' 'Install over' 'the app is installed but no verified backup was made in stage 2; not installing'
  }
  if (-not $script:Before) {
    # Stage 1 said "not installed". Ask once more right before installing.
    $pm2 = ((AdbShell "pm path $Pkg") -join ' ')
    if ($pm2 -match 'package:') { Stop-AtGate 'S5' 'Install over' "the app is on the phone now ($pm2) but was not backed up; run again" }
  }
  $o = Adb install -r $script:AppApk
  $txt = $o -join ' '
  if ($txt -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') {
    Stop-AtGate 'S5' 'Install over' 'UPDATE_INCOMPATIBLE: signed with another key. The one-time uninstall + restore is docs/device-update.md step 6 and needs Chi''s yes; this script never uninstalls.'
  }
  if ($txt -notmatch 'Success') { Stop-AtGate 'S5' 'Install over' $txt.Trim() }
  $after = Get-InstalledVersion
  $script:Facts.after = "$($after.code) ($($after.name))"
  Add-Result 'S5' 'Install over' 'PASS' "now $($script:Facts.after)"
  if ($script:BackupDbs) {
    $dbNow = (AdbShell "run-as $Pkg ls databases") | ForEach-Object { 'databases/' + $_.Trim() }
    $missing = @($script:BackupDbs | Where-Object { $_ -notin $dbNow })
    if ($missing.Count -gt 0) { Stop-AtGate 'S5d' 'Data kept after install' "missing: $($missing -join ', '); restore from lattice-edge-data.tar in this run folder (docs/device-update.md step 6)" }
    else { Add-Result 'S5d' 'Data kept after install' 'PASS' ($script:BackupDbs -join ', ') }
  }
}

function Stage6-Instrumented {
  # The only logcat clear in the run: stage 9 scans everything from stages 6 to 8.
  Adb logcat -c | Out-Null
  if (-not $script:TestApkPath) {
    Add-Result 'S6' 'Instrumented tests (androidTest)' 'SKIP' 'no test APK (CI does not publish one; use -Source Build or -TestApk)'
    return
  }
  # Not connectedDebugAndroidTest: that Gradle task uninstalls the app after the run, which wipes its data.
  $o = Adb install -r -t $script:TestApkPath
  if (($o -join ' ') -notmatch 'Success') { Add-Result 'S6' 'Instrumented tests (androidTest)' 'FAIL' "test APK install: $($o -join ' ')"; return }
  $out = AdbShell "am instrument -w -r $TestPackage/androidx.test.runner.AndroidJUnitRunner"
  Set-Content -Path ([IO.Path]::Combine($RunDir, 'instrumented.txt')) -Value $out
  $txt = $out -join "`n"
  $ok = [regex]::Match($txt, 'OK \((\d+) tests?\)')
  if ($ok.Success -and [int]$ok.Groups[1].Value -gt 0) { Add-Result 'S6' 'Instrumented tests (androidTest)' 'PASS' "$($ok.Groups[1].Value) tests" }
  elseif ($ok.Success) { Add-Result 'S6' 'Instrumented tests (androidTest)' 'FAIL' 'OK (0 tests): the runner found no tests; see instrumented.txt' }
  else {
    $sum = [regex]::Match($txt, 'Tests run: (\d+),\s+Failures: (\d+)')
    $d = $(if ($sum.Success) { "run $($sum.Groups[1].Value), failed $($sum.Groups[2].Value)" } else { 'no result line' })
    Add-Result 'S6' 'Instrumented tests (androidTest)' 'FAIL' "$d; see instrumented.txt"
  }
}

function Stage7-Launch {
  if (-not (Get-InstalledVersion)) { Add-Result 'S7' 'Launch smoke' 'FAIL' 'app not installed'; return }
  AdbShell "am force-stop $Pkg" | Out-Null
  $o = AdbShell "am start -W -n $MainActivity"
  $txt = $o -join ' '
  $tt = [regex]::Match($txt, 'TotalTime:\s*(\d+)')
  if ($txt -match 'Error:|Exception') { Add-Result 'S7' 'Cold start' 'FAIL' $txt.Trim(); return }
  Add-Result 'S7' 'Cold start' 'PASS' $(if ($tt.Success) { "TotalTime $($tt.Groups[1].Value) ms" } else { 'started' })
  $pid1 = Get-AppPid
  Start-Sleep -Seconds $LaunchWaitSec
  $pid2 = Get-AppPid
  if (-not $pid2) { Add-Result 'S7p' 'Process alive' 'FAIL' "no pid after $LaunchWaitSec s (first pid '$pid1')" }
  elseif ($pid1 -and $pid1 -ne $pid2) { Add-Result 'S7p' 'Process alive' 'FAIL' "pid changed $pid1 -> $pid2 (restarted)" }
  else { Add-Result 'S7p' 'Process alive' 'PASS' "pid $pid2 stable for $LaunchWaitSec s" }
  $shot = Save-Screenshot 'launch'
  $dump = Get-UiDump 'launch-ui'
  if ($dump -and ((Get-Content $dump -Raw) -match "package=`"$Pkg`"")) {
    Add-Result 'S7u' 'App window on screen' 'PASS' 'launch.png, launch-ui.xml'
  } else { Add-Result 'S7u' 'App window on screen' 'FAIL' 'UI dump has no dev.lattice.edge node (screen locked?); see launch.png' }
  Set-Content -Path ([IO.Path]::Combine($RunDir, 'meminfo.txt')) -Value (AdbShell "dumpsys meminfo $Pkg")
}

function Stage8-Keyboard {
  $all = (AdbShell 'ime list -a -s') | ForEach-Object { $_.Trim() }
  if ($all -notcontains $ImeId) { Add-Result 'S8' 'Keyboard registered' 'FAIL' "$ImeId not in ime list -a"; return }
  Add-Result 'S8' 'Keyboard registered' 'PASS' $ImeId
  $enabled = (AdbShell 'ime list -s') | ForEach-Object { $_.Trim() }
  $isEnabled = $enabled -contains $ImeId
  if ($isEnabled) { Add-Result 'S8e' 'Keyboard enabled' 'PASS' '' }
  else { Add-Result 'S8e' 'Keyboard enabled' 'WARN' 'off: Settings > System > Keyboard > On-screen keyboard > Lattice Edge' }
  if (-not $SwitchIme) { Add-Result 'S8k' 'Keyboard opens on a field (K1 auto part)' 'SKIP' 'pass -SwitchIme to let the script switch keyboards and switch back'; return }

  $prev = ((AdbShell 'settings get secure default_input_method') -join '').Trim()
  $weEnabled = $false
  try {
    if (-not $isEnabled) { AdbShell "ime enable $ImeId" | Out-Null; $weEnabled = $true }
    AdbShell "ime set $ImeId" | Out-Null
    $crashBefore = @((Adb logcat -d -b crash) | Select-String -Pattern $CrashPkgPattern).Count
    AdbShell "am start -n $MainActivity" | Out-Null
    Start-Sleep -Seconds 3
    $dump = Get-UiDump 'ime-field-ui'
    $field = $null
    if ($dump) {
      try {
        [xml]$x = Get-Content $dump -Raw
        $field = $x.SelectNodes('//node[@class="android.widget.EditText"]') | Select-Object -First 1
      } catch { $field = $null }
    }
    if (-not $field) { Add-Result 'S8k' 'Keyboard opens on a field (K1 auto part)' 'FAIL' 'no text field found on the app''s first screen'; return }
    $b = [regex]::Match([string]$field.bounds, '\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
    if (-not $b.Success) { Add-Result 'S8k' 'Keyboard opens on a field (K1 auto part)' 'FAIL' "text field has no readable bounds: '$($field.bounds)'"; return }
    $cx = [int](([int]$b.Groups[1].Value + [int]$b.Groups[3].Value) / 2)
    $cy = [int](([int]$b.Groups[2].Value + [int]$b.Groups[4].Value) / 2)
    AdbShell "input tap $cx $cy" | Out-Null
    Start-Sleep -Seconds 3
    $im = AdbShell 'dumpsys input_method'
    Set-Content -Path ([IO.Path]::Combine($RunDir, 'input_method.txt')) -Value $im
    $shown = ($im -join "`n") -match 'mInputShown=true|mIsInputViewShown=true'
    # mCurMethodId up to Android 14ish; newer dumps (seen on Android 17) print mCurImeId.
    $ours = ($im -join "`n") -match ('(mCurMethodId|mCurImeId)=' + [regex]::Escape($ImeId))
    Save-Screenshot 'keyboard' | Out-Null
    $crashAfter = @((Adb logcat -d -b crash) | Select-String -Pattern $CrashPkgPattern).Count
    $crash = $crashAfter -gt $crashBefore
    if ($shown -and $ours -and -not $crash) { Add-Result 'S8k' 'Keyboard opens on a field (K1 auto part)' 'PASS' 'keyboard.png' }
    else { Add-Result 'S8k' 'Keyboard opens on a field (K1 auto part)' 'FAIL' "shown=$shown ours=$ours crash=$([bool]$crash); see keyboard.png, input_method.txt" }
  } finally {
    if ($prev -and $prev -ne 'null') { AdbShell "ime set $prev" | Out-Null }
    if ($weEnabled) { AdbShell "ime disable $ImeId" | Out-Null }
    Write-Log "Keyboard restored to $prev"
  }
}

function Stage8b-Overlay {
  $d = (AdbShell "dumpsys package $Pkg") -join "`n"
  if ($d -match [regex]::Escape('.overlay.ValGuardService')) { Add-Result 'S8v' 'Screen guard service registered' 'PASS' 'overlay.ValGuardService' }
  else { Add-Result 'S8v' 'Screen guard service registered' 'FAIL' 'overlay.ValGuardService not in dumpsys package (build older than the companion overlay?)' }
  $op = ((AdbShell "appops get $Pkg SYSTEM_ALERT_WINDOW") -join ' ').Trim()
  Add-Result 'S8o' 'Display over other apps' 'INFO' $(if ($op) { $op } else { 'no appops entry (never granted)' })
}

# First-token timing (debug builds): the app's TtftBenchActivity pins each engine through the real
# router with fallback off and times the first token. No taps: the script only starts it, takes a
# screenshot after each run, and reads files/ttft-bench.json.
function Stage8c-Ttft {
  if ($SkipTtft) { Add-Result 'S8t' 'First-token timing' 'SKIP' '-SkipTtft given'; return }
  $d = (AdbShell "dumpsys package $Pkg") -join "`n"
  if ($d -notmatch [regex]::Escape('.bench.TtftBenchActivity')) {
    Add-Result 'S8t' 'First-token timing' 'SKIP' 'this build has no bench.TtftBenchActivity (older than the TTFT bench, or a release build)'; return
  }
  $targets = @($TtftEngines -split ',' | ForEach-Object { $_.Trim().ToUpper() } | Where-Object { $_ })
  $total = $targets.Count * $TtftRuns
  AdbShell 'input keyevent KEYCODE_WAKEUP' | Out-Null
  AdbShell "run-as $Pkg rm -f files/ttft-bench.json" | Out-Null
  $o = AdbShell "am start -W -n $Pkg/.bench.TtftBenchActivity --es engines $($targets -join ',') --ei runs $TtftRuns --ei timeoutSec $TtftTimeoutSec"
  if (($o -join ' ') -match 'Error') { Add-Result 'S8t' 'First-token timing' 'FAIL' "could not start the bench: $(($o -join ' ').Trim())"; return }
  Write-Log "TTFT bench started: $($targets -join ', ') x $TtftRuns runs, up to $TtftTimeoutSec s each"
  $script:StartTtft = Get-Date
  $deadline = (Get-Date).AddSeconds($total * ($TtftTimeoutSec + 15) + 60)
  $shots = 0; $json = $null
  while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    # Only the app's own lines, and only targets this run asked for: logcat text never shapes a file name otherwise.
    $appPid = Get-AppPid
    $done = @(if ($appPid) {
      Adb logcat -d --pid=$appPid -s 'LatticeTtft:I' | Where-Object {
        $mm = [regex]::Match($_, 'LatticeTtft: +([A-Z]+) #(\d{1,2}) '); $mm.Success -and ($targets -ccontains $mm.Groups[1].Value)
      }
    })
    while ($shots -lt $done.Count) {
      $m = [regex]::Match($done[$shots], 'LatticeTtft: +([A-Z]+) #(\d{1,2}) ')
      $shots++
      Save-Screenshot ('ttft-{0:D2}-{1}-{2}' -f $shots, $m.Groups[1].Value.ToLower(), [int]$m.Groups[2].Value) | Out-Null
      Write-Log "  $(($done[$shots - 1] -replace '^.*LatticeTtft: +', '').Trim())"
    }
    $txt = (AdbShell "run-as $Pkg cat files/ttft-bench.json") -join "`n"
    if ($txt.TrimStart().StartsWith('{')) { $json = $txt; break }
    if (-not (Get-AppPid)) { break }
  }
  Save-Screenshot 'ttft-done' | Out-Null
  AdbShell 'input keyevent KEYCODE_BACK' | Out-Null
  if (-not $json) {
    $why = $(if (-not (Get-AppPid)) { 'the app process died during the bench (see logcat)' } else { "no result after $([int]($deadline - $script:StartTtft).TotalSeconds) s" })
    Add-Result 'S8t' 'First-token timing' 'FAIL' "$why; $shots of $total runs reported"; return
  }
  $utf8 = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllText([IO.Path]::Combine($RunDir, 'ttft.json'), $json, $utf8)
  $res = @(($json | ConvertFrom-Json).results)
  $md = New-Object System.Collections.Generic.List[string]
  $md.Add('| Target | Run | Outcome | Answered by | First token (ms) | Total (ms) | Detail |'); $md.Add('|---|---|---|---|---|---|---|')
  foreach ($r in $res) {
    $det = (@($r.detail) + @($r.fallbacks) | Where-Object { $_ }) -join '; '
    $md.Add("| $($r.target) | $($r.run) | $($r.outcome) | $($r.answeredBy) | $($r.ttftMs) | $($r.totalMs) | $($det -replace '\|', '/') |")
  }
  [IO.File]::WriteAllText([IO.Path]::Combine($RunDir, 'ttft.md'), ($md -join "`n") + "`n", $utf8)
  foreach ($t in $targets) {
    $runs = @($res | Where-Object { $_.target -eq $t })
    $ok = @($runs | Where-Object { $_.outcome -eq 'ok' -and $null -ne $_.ttftMs })
    $ms = @($ok | ForEach-Object { [long]$_.ttftMs } | Sort-Object)
    $stats = $(if ($ms.Count) { "first token min $($ms[0]) / median $($ms[[int][math]::Floor(($ms.Count - 1) / 2)]) / max $($ms[-1]) ms" } else { 'no first token' })
    $bad = @($runs | Where-Object { $_.outcome -ne 'ok' } | ForEach-Object { "#$($_.run) $($_.outcome): $($_.detail)" }) -join '; '
    $by = @($ok | ForEach-Object { $_.answeredBy } | Sort-Object -Unique) -join ','
    $status = $(if ($runs.Count -eq 0) { 'FAIL' } elseif ($ok.Count -eq $runs.Count) { 'PASS' } elseif ($ok.Count -gt 0) { 'WARN' } else { 'FAIL' })
    $detail = "$($ok.Count)/$($runs.Count) ok, $stats$(if ($t -eq 'AUTO' -and $by) { ", answered by $by" })$(if ($bad) { "; $bad" })"
    Add-Result "S8t-$t" "First token: $t" $status $detail
  }
}

# Screenshots, report and TTFT table only (never the backup tar or logcat) to a folder on the Desktop.
function Copy-ToDesktop {
  if ($NoDesktopCopy) { return }
  $desk = [Environment]::GetFolderPath('Desktop')
  if (-not $desk -or -not (Test-Path $desk)) { Write-Log 'No Desktop folder found; nothing copied'; return }
  $dest = [IO.Path]::Combine($desk, "Lattice Edge E2E $RunId")
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  Get-ChildItem -Path $RunDir -File | Where-Object { $_.Extension -eq '.png' -or $_.Name -in @('report.md', 'ttft.md') } |
    Copy-Item -Destination $dest -Force
  Write-Host "Screenshots and report copied to $dest"
}

function Stage9-Logs {
  $main = [IO.Path]::Combine($RunDir, 'logcat.txt')
  $crash = [IO.Path]::Combine($RunDir, 'logcat-crash.txt')
  Set-Content -Path $main -Value (Adb logcat -d -v threadtime)
  Set-Content -Path $crash -Value (Adb logcat -d -b crash -v threadtime)
  $hits = @()
  $hits += Select-String -Path $main, $crash -Pattern 'FATAL EXCEPTION' -Context 0, 3 |
    Where-Object { ($_.Context.PostContext -join ' ') -match [regex]::Escape($Pkg) }
  $hits += Select-String -Path $main, $crash -Pattern "ANR in $([regex]::Escape($Pkg))"
  # libc names the process by its kernel comm, which keeps only the last 15 characters
  # ("ev.lattice.edge"), so match that suffix. debuggerd's tombstone header has the full name.
  $hits += Select-String -Path $main, $crash -Pattern 'Fatal signal \d+' | Where-Object { $_.Line -match $CrashPkgPattern }
  $hits += Select-String -Path $main, $crash -Pattern ">>> $([regex]::Escape($Pkg)) <<<"
  if ($hits.Count -gt 0) {
    Set-Content -Path ([IO.Path]::Combine($RunDir, 'crash-lines.txt')) -Value ($hits | ForEach-Object { $_.ToString() })
    Add-Result 'S9' 'No crash/ANR in logcat' 'FAIL' "$($hits.Count) hit(s); see crash-lines.txt"
  } else { Add-Result 'S9' 'No crash/ANR in logcat' 'PASS' 'logcat.txt, logcat-crash.txt' }
}

# Manual cases: docs/KEYBOARD_SPEC.md section 8.2 plus the model smoke from docs/device-update.md step 7.
$ManualCases = @(
  @('M1', 'Model loads', 'Settings: pick a runtime, load the model. Pass: engine state Ready.'),
  @('M2', 'Chat reply', 'Send one short prompt in Chat. Pass: a reply appears; pid unchanged; no stray tokens.'),
  # N1/N2 removal charter (plan/epic2/native/PN-charter.md section 4). Run on the N0 baseline build first, then on
  # the removal build, same rows. N0 baseline = the build Chi has now (its APK stays in Drive). Rollback = back up
  # (Settings > Backup > Export), then install -r the N0 APK and import the backup. Never uninstall: that wipes data.
  @('NR1', 'Charter R1: local model selection', 'Settings > Models: switch Auto, Nano, LiteRT-LM and GGUF in turn, send hi on each. Pass: each replies on the phone (route chip names it); the pick is still set after you force-stop and reopen the app.'),
  @('NR2', 'Charter R2: keyboard', 'In Messages: Refine, then Apply; close and reopen the keyboard and Apply right away. Pass: diff first, field unchanged until Apply, Apply writes once, no crash.'),
  @('NR3', 'Charter R3: tool approvals', 'Ask Gemma to set a 1 minute timer and to fetch a page (fetch_url). Pass: each asks first; Deny really denies (nothing runs); an approval works once, the next call asks again.'),
  @('NR4', 'Charter R4: memory recall', 'Tell the chat to remember a fact, then recall it in a new chat; Memory > Wiki: save a page, search for a word in it. Pass: the fact comes back; the search finds the wiki entry.'),
  @('NR5', 'Charter R5: screen privacy', 'Use the screen in answers OFF: ask Val about the page in front. Pass: Debug shows no screen text in the prompt. Then ON with the Lattice screen guard off: the assist fallback still answers.'),
  @('NR6', 'Charter R6: image input', 'Chat on Gemma: attach a photo and ask what is in it. Pass: it answers on the phone; Debug shows no web or MCP tool offered that turn; no network request (airplane mode works).'),
  @('NR7', 'Charter R7: conversation persistence', 'Create 3 chats with a few turns each. Force-stop and reopen; then install -r the qa APK over the app and reopen. Pass: all 3 chats and their messages are still there.'),
  @('NR8', 'Charter R8: long context', 'Load the 200-turn fixture chat (or paste a long history) and send a message. Pass: it answers under the token target with no crash, the route chip never names a server, and Debug shows the trim count.'),
  @('NV1', 'Charter V1: speak a reply', 'Settings > Voice: provider Neural (with the model imported) or System. Tap Speak on a reply. Pass: it reads aloud on the phone, also in airplane mode.'),
  @('NV2', 'Charter V2: stop mid-reply', 'Start a long reply being read, tap Stop. Pass: speech stops at once and does not restart.'),
  @('NV3', 'Charter V3: a new reply interrupts the old one', 'While one reply is being read, send a new turn with Read replies aloud on. Pass: the old reading stops and only the new reply is read.'),
  @('NV4', 'Charter V4: the neural voice failing falls back', 'Remove or break the neural model (or pick Neural with none imported) and tap Speak. Pass: Android voice speaks instead; Settings > Voice says so; no error loop.'),
  @('NV5', 'Charter V5: audio levels move the Hub', 'Open the Hub while a reply is read aloud. Pass: the voice channel readout reads ON-DEVICE and the level display moves with the speech.'),
  @('NV6', 'Charter V6: voice settings save', 'Change the voice, speech rate and Android TTS engine in Settings > Voice, force-stop, reopen. Pass: all three are still set; Test speaks with them.'),
  @('NS1', 'Removal: no Open WebUI or Chatterbox left', 'Open Settings (all four tabs), Status (all tabs), Chat model picker and the keyboard drawer. Pass: no Open WebUI, Chatterbox, Home server, Allow cloud or Remote pill anywhere; Status Voice shows ON-DEVICE.'),
  @('NS2', 'Removal: search token setting', 'Settings > Privacy > Tools and agents: enter a SearXNG address and the two CF-Access values, Save token, Test search; then Remove token. Pass: Test search answers with a result line (or a plain error), the token fields show Saved and then empty; the token is never shown back.'),
  @('NS3', 'Removal: upgrade keeps settings', 'On a phone that had Open WebUI configured: install -r this build over it (never uninstall). Pass: the app opens, chats, prompts and memories are all there, the model choice reads Auto (or a local model), the voice reads Neural or System, and Settings shows no old server fields.'),
  @('K1', 'Enable', 'Focus a Messages field with Lattice Edge as keyboard. Pass: QWERTY + pills, no crash.'),
  @('K2', 'Password fail-closed', 'Type ZQXJ7 in a Wi-Fi password, a WebView password, a numberPassword field. Pass: plain QWERTY only, no mode strip, ZQXJ7 absent from logcat and app files.'),
  @('K3', 'Incognito flag', 'Same as K2 in the Chrome Incognito address bar.'),
  @('K4', 'Tighten local', 'Airplane mode, type a paragraph, tap Tighten. Pass: diff, on-device badge, field unchanged until Apply, Undo restores.'),
  @('K5', 'Cancel leaves field', 'Run Polish, tap X. Pass: field unchanged.'),
  @('K6', 'Stale guard', 'Run, edit the field before Apply. Pass: Apply refused with the stale message.'),
  @('K8', 'Library', 'Create, pin, search by tag, run a prompt; kill app, reopen. Pass: card present, use count +1.'),
  @('K9', 'Macro preview', 'Toggle AUDIT then DECONSTRUCT, then reverse. Pass: same preview text and hash.'),
  @('K10', 'BUFFER_ONLY', 'Run with BUFFER_ONLY. Pass: no Apply, buffer chip shown, clipboard unchanged.'),
  @('K11', 'Fallback badge', 'Force a Nano error. Pass: badge says fallback from Gemini Nano.'),
  @('K12', 'Theme', 'Dark then light. Pass: keyboard colours match design tokens.'),
  @('K13', 'Drawer', 'Pull the drag pill up in Messages, cycle all six views. Pass: the field is never covered.'),
  @('K14', 'Scope rule', 'No selection, tap Tighten. Pass: the whole message is the diff source; Tone/Translate offer the Current Sentence pill. A message or selection over 8000 characters is refused ("Selection too long" / "Message too long"), never cut.'),
  @('K15', 'Tone/Length determinism', 'Same dial picks twice. Pass: same prompt hash.'),
  @('K16', 'Translate gate', 'View 5: run. Pass: no Apply in view 5; Preview Diff opens the diff deck, only its Apply writes.'),
  @('K18', 'Per-package view', 'View 2 in Messages, switch to Gmail and back. Pass: Messages reopens view 2; password field still plain.'),
  @('V1', 'Companion overlay off by default', 'Fresh install or after update: no floating bubble until Status > Val everywhere is on and Display over other apps is allowed.'),
  @('V2', 'Companion ask', 'Val everywhere on: tap the bubble, ask a short question (Gemma or GGUF; Nano refuses from the overlay). Pass: answer in the panel, Copy works, Back closes the panel.'),
  @('V3', 'Companion hides on password', 'Lattice screen guard on in Accessibility. Focus a password field. Pass: bubble and panel hide, and come back after leaving the field.'),
  # Merged after build 460 (the last full phone run), up to main 74dee78.
  @('K21', 'Private mode covers the keyboard (#191)', 'Private on (Settings > Privacy tab). Run Polish. Pass: chip reads Private, the run is on-device; Debug ime_run shows private=on.'),
  @('K22', 'Macro key icons (#192)', 'Open the macro keys. Pass: each of the 12 keys shows a small icon before its label, same order and height; icons follow on/off state in dark and light.'),
  @('C1', 'Long chat is trimmed, not refused (#143)', 'Airplane mode, Gemma, a chat longer than the 8192-token window (or 4096 when C3 shows the smaller window loaded). Send one more turn. Pass: a reply arrives, no crash, and Status > Debug log has a trimmed row: N messages left out or cut.'),
  @('C2', 'Gemma conversation reuse (#142)', 'Same chat, GPU: send turn 2 and turn 6. Pass: logcat tag GemmaEngine says reused on the follow-up turns; stop a reply mid-way, send again: it says rebuilt and answers normally. Switching chats also rebuilds.'),
  # PR 249: 8192-token window and 8000-character keyboard cap.
  @('C3', 'Gemma loads the 8192 window (PR 249)', 'Settings > Models: Gemma on NPU, then GPU; restart the app between them and send hi. Pass: a reply on each; logcat tag GemmaEngine shows no retry line, or shows retrying at 4096 on the same backend before any other backend; Settings > System > Limits reads LiteRT-LM window 8192 (4096 if the larger one fails to load).'),
  @('C4', 'Gemma rewrites 8000 characters (PR 249)', 'Airplane mode, keyboard engine On-device with Gemma, a field of exactly 8000 characters. Run Tighten. Pass: the diff covers the start and the end of the field, Apply writes the whole result, no trimmed row in Status > Debug log; 8001 characters is refused (Message too long), never cut.'),
  @('C5', 'GGUF rewrites 8000 characters (PR 249)', 'Airplane mode, a GGUF model loaded, keyboard engine On-device, Gemma off. Same 8000-character field, run Tighten. Pass: a reply within the fallback wait, the diff covers the start and the end; logcat tag lattice_gguf shows n_ctx=8192 (or n_ctx_train when that is smaller).'),
  @('C6', 'Nano skipped for an 8000-character source (PR 249)', 'The keyboard never calls Nano (AICore blocks it there, #34), so this runs in Chat. Airplane mode, Gemini Nano available and picked, paste the 8000-character text and ask for a rewrite. Pass: the route chip reads Gemma or GGUF, never Nano, and the reply covers the start of the text; a 1500-character text still runs on Nano.'),
  @('MS1', 'Memory Store screens (#178)', 'Settings > Memory: add a record, edit it, delete it, Undo, delete again, restore it from Deleted, make a backup. Pass: each step shows the result and survives a restart.'),
  @('MS2', 'Purge needs a slide (#190)', 'Memory > Deleted > Purge. Pass: one tap on the red rail does nothing; a full slide purges; Cancel leaves the record.'),
  @('MS3', 'Memories reach chat (#186)', 'Add user/name = a test name. Ask "what is my name?" offline. Pass: the reply uses it and the route chip reads memory: N. Tag it local-only, then ask a question that makes Gemma want web search: the web_search tool is not offered that turn (Debug tool_call shows none).'),
  @('MS4', 'Identity line setting (#189)', 'Settings: change the identity line, ask Gemma who it is talking to. Pass: the on-device reply follows the new line.'),
  @('R1', 'React to a reply (#196)', 'Chat: tap React on an assistant reply, pick thumbs-up. Restart the app. Pass: the chip is still under the reply; tapping the chip removes it.'),
  @('R2', 'First-use meaning sheet (#196)', 'React with an emoji not in Memory > Reactions. Pass: the reaction is saved at once and a sheet asks its meaning (three suggestions, free text, effect, Skip). Skip it, then react with the same emoji on two more replies and skip each time: after the third skip it is not asked again.'),
  @('R3', 'Lexicon screen (#196)', 'Memory > Reactions: edit a meaning, turn Keep on this phone on for one entry, delete another. Pass: changes stay after restart; a deleted default does not come back.'),
  @('R4', 'Retry effect (#196)', 'React with the retry emoji on the newest reply. Pass: the question is sent again and a new reply appears below; the old reply stays. On an older reply, or while a reply streams, Retry is disabled with a reason.'),
  @('R5', 'Reactions reach the model (#196)', 'Settings: Tell the model about reactions = Lexicon + last (the default). React thumbs-down, send a new turn. Pass: the route chip memory count includes the lexicon; Debug shows counts only, no emoji meaning.'),
  @('U1', 'Status tabs (#187, #248)', 'Status tab. Pass: a tab strip reads Engines, Voice, Network, Route, Companion, Debug (swipe the strip sideways to reach Debug); Engines, Voice, Network and Route each show a one-word state under the label with real values; tapping a tab shows only that pane; Refresh and Copy log sit above the gesture bar.'),
  @('U2', 'Settings tabs (#188, #248)', 'Settings. Pass: four tabs, Privacy, Models, Voice, System. Privacy holds Private mode, Memory, Use the screen in answers and the tools toggles; Models holds the on-device model cards, Fallback and Generation; Voice holds the voice card; System holds Limits, the system prompt card, Theme and battery. A newly opened tab starts at its top; the Private toggle matches the Chat pill.'),
  @('U3', 'Hub tab and Aero theme (#193)', 'Open the Hub tab with the theme on Dark, Light and Aero. Pass: route, engine and fallback read correctly after a chat turn; the glimmer and rings scroll without visible stutter.'),
  @('T1', 'TTS engine picker (#127)', 'Settings > Voice: switch the system TTS engine, read a reply aloud. Pass: the new engine speaks.'),
  @('V4', 'Val quick-macro chips (#117)', 'Val panel: tap the Compress chip, ask a short question. Pass: the answer follows the macro; tap the chip again to clear it. A typed ask with no chip is never blocked by the gate.'),
  @('M3', 'Any .litertlm model (#118)', 'Settings: import a second .litertlm file and pick it. Pass: on the Status Engines tab, the LITERT-LM tile shows its file name; after a chat turn, the Last route trace reads LITERT-LM (file); a non-gemma file gets no tools.'),
  @('T3', 'Speak in Chat and Val (#120)', 'Tap Speak on a Chat reply and in Val''s panel. Pass: it reads aloud; typing, a new turn or closing the panel stops it; nothing plays during a call.'),
  @('T6', 'Neural voice loads with a locale (#248)', 'Settings > Voice: choose the neural voice with the Kokoro bundle in models/tts, then Speak a reply in Chat. Repeat with any other neural bundle that is installed. Pass: the app does not close; the voice speaks, or Settings shows the load failure and the system voice speaks; Status > Debug has no crash event.'),
  @('K24', 'Current Sentence on an unpunctuated last sentence (#165)', 'Type "thanks, see you at 3" with no full stop, cursor inside it, run Tone with Current Sentence scope. Pass: the sentence is taken; no Can''t read the full sentence message.'),
  @('U4', 'Link that no app opens (#180)', 'In a Chat reply, open a link no app can handle. Pass: a short message says No app can open this link.'),
  @('U5', 'Tactile Instrument theme (#169, #179, #185)', 'Walk Chat, Status, Settings, Memory and the keyboard in Dark and Light. Pass: colours, shapes and type follow the theme; touch targets are at least 48dp; nothing unreadable.'),
  @('U6', 'Chat settings sheet (#248)', 'Chat: the header has two rows (route mode and Private, then the model picker, Decide and Chat settings). Tap Chat settings. Pass: the sheet shows Fallback for this chat and Reply (Think, Sampling); turning Use the app default off shows the fallback controls and the rule applies to this chat only; Think toggles to Think off; Sampling opens the sampling dialog; Done closes the sheet.'),
  @('SP1', 'Scratch pad notes (#208)', 'Memory > Scratch pad: add a note, edit it, search for a word in it, delete it, tap Undo, delete again and restore it from Deleted. Pass: each step shows the result and survives a restart; a deleted note is in Deleted, never gone.'),
  @('SP2', 'Pin a reply (#208)', 'Memory > Reactions: give an emoji the Pin effect, then react with it on an assistant reply. Pass: Chat says Pinned to the scratch pad; the note is there with its source word reading pin. Remove the reaction and react again: Chat says Already on the scratch pad and no second note appears.'),
  @('SP3', 'Private notes stay on the phone (#208)', 'Scratch pad: add a note with Private on and a recognisable phrase of 12 or more characters. Ask Gemma about it: it recalls it. Ask something that needs web search: the phrase is not in the search query (Debug tool_call shows args=N chars only; the tool is not offered that turn).'),
  @('WK1', 'Wiki pages (#208)', 'Memory > Wiki: create a page with a title and a body that contains [[other-page]]. Open it. Pass: Links on this page lists other-page with Create page; creating it opens an editor, and saving it turns the entry into Open. Page > History opens the record history and Back returns to the page.'),
  @('WK2', 'Wiki page in chat (#208)', 'Wiki, with Memory on: save one page with Use in chat on and one with it off. Ask Gemma about each. Pass: only the first one is known (title plus the start of its body); with Keep on this phone on, web search and MCP tools stay off for that turn.'),
  @('WK3', 'Promote a note to the wiki (#208)', 'Scratch pad: open a note, tap Promote to wiki. Pass: the wiki editor opens prefilled; Save page creates the page and the note stays on the scratch pad.'),
  @('RX1', 'Explain effect (#208)', 'Give an emoji the Explain effect, react with it on the newest reply. Pass: Explain your last answer. is sent as a new turn and a new reply follows; the old reply stays. On an older reply, or while a reply streams, Explain is disabled with a reason.'),
  @('RX2', 'Propose memory effect (#208)', 'Give an emoji the Propose memory effect, react with it on a reply. Pass: the New memory screen opens prefilled and labelled From assistant reply, and says nothing is saved until you tap Check and save; after Check and save the record is in the Memory list.'),
  @('D1', 'Decision model download and Try it (#253)', 'Settings > Models, Decision model card: tap Download (about 485 MB; stay on Wi-Fi). Pass: progress, then Model file embeddinggemma-2-740m.litertlm with its size; Try it shows JSON with a pick (eat, work or rest), a ranked list and a confidence, the first time within about 30 seconds and later within a few seconds. The chat model in the LiteRT-LM card is unchanged.'),
  @('D2', 'Decision model import (#253)', 'Delete the decision model, then Import file and pick embeddinggemma-2-740m.litertlm. Pass: Imported the decision model with a size; Try it works again; the LiteRT-LM card still names the same chat model.'),
  @('D3', 'decide tool from Gemma (#253)', 'Chat on Gemma with On-device tools on: ask Use the decide tool. I am hungry with 20 minutes before a meeting. Options: eat (a snack or sandwich, food) and rest (a nap, sleep). Pass: a decide tool call appears with a JSON result and Gemma reports the pick and its confidence. Delete the model and ask again: the tool answers that the model is not installed and Gemma says so.'),
  @('D4', 'Decide switch in Chat (#253)', 'Chat: tap Decide so it shows Decide on, then ask Should I take the new job or stay where I am. Pass: the reply lists options, criteria, the downside and one recommendation with a confidence. Tap Decide again: the next reply is a plain answer. A new chat starts with Decide off.'),
  @('D5', 'Decide screen tabs and bars', 'Settings > Models, Decision model card: tap Open Decide. Tap Reset and confirm so the run starts from the defaults (3 levels, slider at 70%). Yes / No tab: situation I have a dentist appointment at 9 tomorrow and have not confirmed it; statement This needs my attention today; tap Decide. Pass: the answer comes first (Yes or No), Yes and No bars that add up to 100%, a confidence, a chip with ms, CPU and EmbeddingGemma 2. Tap JSON: probability_yes matches the Yes bar. Choice and Score tabs: Decide gives one bar per option or level, the winner marked.'),
  @('D6', 'Decide threshold slider and saved inputs', 'Yes / No tab after a run: drag Yes from across the Yes bar percentage. Pass: the verdict flips at the line drawn on the Yes bar without a new run; the slider starts at 70% every time the screen opens (move it to 50%, tap Close, reopen Decide: it reads 70% again, the tab and typed options stay). Edit an option, add a level, switch to the Score tab, close the app from recents and reopen Decide. Pass: it opens on the Score tab with the edits kept; no photo is kept.'),
  @('D7', 'Decide photo from camera and gallery', 'Yes / No tab: tap Camera, photograph a printed page; statement The photo shows printed text; Decide. Pass: the photo shows with its size (768 on the long side), the chip says photo, and the answer is Yes. Gallery: pick any photo, Remove photo clears it. If the model cannot read photos, a plain sentence says so and text decisions still work.'),
  @('D8', 'Decide screen entry from Chat and back', 'Chat: turn Decide on in a new chat. Pass: the empty chat shows Open the Decide screen, which opens it; the system back gesture and Close return to the chat; a dock tab closes it and opens that tab.'),
  @('D9', 'Decide Reset button', 'Decide screen with edits on it: a typed situation, an edited option, a fourth score level, a photo, an answer on the card. Tap Reset: a dialog says what it clears; Cancel changes nothing. Tap Reset, then Reset again in the dialog. Pass: the situation, options and levels are back to their defaults (3 levels), the photo and the answer card are gone, the slider reads 70%, and the tab you were on is still selected. Reset is greyed out while a Decide run is in progress.'),
  @('N1', 'NPU hardening (#146)', 'Gemma on NPU, temperature 0.3: chat a few turns. Pass: replies, no crash; Status notes sampling settings not applied. If NPU init fails, the next load shows NPU skipped: it failed before on this model and system build, and goes to GPU; choosing NPU again in Settings clears that and retries.'),
  @('V5', 'Screen context off by default (#197)', 'After the update, Val everywhere on: open Settings > Privacy tab and find Use the screen in answers. Pass: it is off; an ask from the panel shows no Using this screen line and Status > Debug log has no screen row.'),
  @('V6', 'Screen context stays on the phone (#197)', 'Turn on Use the screen in answers and the Lattice screen guard in Accessibility. Open Chrome on a page with a distinctive sentence. Turn on web search with a SearXNG address. Ask Val what is on the screen. Pass: the panel says Using this screen (Chrome). On-device.; the answer uses the page; no web or MCP tool is offered that turn; Debug log shows screen source=a11y nodes=N chars=M with no page text or app name. Private mode on gives the same result.'),
  @('V7', 'Screen context refused where it must be (#197)', 'Setting still on. Ask Val with a password field focused, then from a password manager or Google Wallet, then with the screen guard turned off. Pass: the panel says Screen context is off while a sensitive field is open, then Screen context is off for this app, then Screen context unavailable. Turn on the screen guard in Accessibility.; each ask still gets an answer, without screen text.'),
  @('U7', 'Hub telemetry (#198)', 'Aero theme, send a chat turn, read a reply aloud, open the Hub tab. Pass: the Telemetry panel has Route, Voice and Memory channel buttons; Route shows FIRST TOKEN and REPLY TIME in ms or s for that turn, and the trimmed count when C1 trimmed it; Memory STORED ENTRIES matches the Memory screen; edge sheen, globe and scope move without visible stutter (adb shell dumpsys gfxinfo dev.lattice.edge shows the janky frame share).'),
  @('U8', 'Hub reduced motion and TalkBack (#198)', 'Turn Remove animations on in Accessibility (or Animator duration scale off), reopen the app, open the Hub. Pass: sheen, globe and scope stand still and LIVE or IDLE still shows. With TalkBack: each channel button reads Route channel, Voice channel or Memory channel; each well reads its name and value (none yet before a reply); the scope is skipped.'),
  @('U9', 'Hub UI kit insets and Close (#242)', 'Settings > System > Developer: tap Open the UI kit gallery. On the phone with gesture navigation, pass: Hub UI and Close sit fully below the status bar and clear any display cutout, Close returns to Settings, and the system Back gesture closes the kit instead of leaving the app. Scroll to the end: the last item sits above the navigation bar. Rotate to landscape and repeat, then swipe between tabs.')
)

function Stage10-Manual {
  foreach ($c in $ManualCases) {
    if (-not $Interactive) { Add-Result $c[0] $c[1] 'MANUAL' $c[2]; continue }
    Write-Host ''
    Write-Host ("{0} {1}: {2}" -f $c[0], $c[1], $c[2]) -ForegroundColor Cyan
    $a = (Read-Host '  p = pass, f = fail, s = skip (Enter = skip)').Trim().ToLower()
    $st = switch ($a) { 'p' { 'PASS' } 'f' { 'FAIL' } default { 'SKIP' } }
    $note = ''
    if ($st -eq 'FAIL') { $note = Read-Host '  What did you see?' }
    Add-Result $c[0] $c[1] $st $note
  }
}

function Write-Report {
  $fail = @($script:Results | Where-Object { $_.status -eq 'FAIL' }).Count
  $pass = @($script:Results | Where-Object { $_.status -eq 'PASS' }).Count
  $verdict = $(if ($script:Stopped) { 'STOPPED AT GATE' } elseif ($fail -gt 0) { 'FAIL' } else { 'PASS' })
  $script:Facts.verdict = $verdict
  $md = New-Object System.Collections.Generic.List[string]
  $md.Add("# Lattice Edge Pixel E2E: $verdict")
  $md.Add('')
  $md.Add("Run $RunId. $pass passed, $fail failed. Procedure: docs/E2E_PIXEL.md.")
  $md.Add('')
  $md.Add('| Fact | Value |'); $md.Add('|---|---|')
  foreach ($k in $script:Facts.Keys) { $md.Add("| $k | $(([string]$script:Facts[$k]) -replace '\|', '/') |") }
  $md.Add('')
  $md.Add('| Id | Check | Result | Detail |'); $md.Add('|---|---|---|---|')
  foreach ($r in $script:Results) { $md.Add("| $($r.id) | $($r.name) | $($r.status) | $(($r.detail -replace '\|', '/') -replace "`r?`n", ' ') |") }
  $md.Add('')
  $md.Add('This folder holds personal data (chat database backup, logcat, device serial). Keep it on this PC. The repo is public: for each FAIL, open one GitHub issue with what was done, what was seen and what was expected, and paste only the matching rows from the table above after reading them. Never attach the tar, logcat or this folder (docs/E2E_PIXEL.md, Reading the result).')
  # UTF-8 without BOM (Set-Content -Encoding UTF8 adds one in Windows PowerShell 5.1).
  $utf8 = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllText([IO.Path]::Combine($RunDir, 'report.md'), ($md -join "`n") + "`n", $utf8)
  $json = ([pscustomobject]@{ facts = $script:Facts; results = $script:Results }) | ConvertTo-Json -Depth 5
  [IO.File]::WriteAllText([IO.Path]::Combine($RunDir, 'results.json'), $json, $utf8)
  Write-Host ''
  Write-Host "Verdict: $verdict ($pass passed, $fail failed). Report: $([IO.Path]::Combine($RunDir, 'report.md'))" -ForegroundColor $(if ($verdict -eq 'PASS') { 'Green' } else { 'Red' })
}

# ---------------------------------------------------------------- main
Write-Log "Lattice Edge Pixel E2E, run folder $RunDir"
try {
  Stage0-Preflight
  Stage1-Baseline
  Stage2-Backup
  Stage3-GetApk
  Stage4-Verify
  Stage5-Install
  Stage6-Instrumented
  Stage7-Launch
  Stage8-Keyboard
  Stage8b-Overlay
  Stage8c-Ttft
  Stage9-Logs
  Stage10-Manual
} catch {
  if ("$_" -ne 'gate') { Add-Result 'ERR' 'Script error' 'FAIL' "$_ at line $($_.InvocationInfo.ScriptLineNumber)" }
} finally {
  Write-Report
  Copy-ToDesktop
}
if ($script:Stopped) { exit 2 }
if (@($script:Results | Where-Object { $_.status -eq 'FAIL' }).Count -gt 0) { exit 1 }
exit 0
