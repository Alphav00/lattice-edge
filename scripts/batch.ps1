<#
  batch.ps1 - group minor fixes so CI (GitHub Actions android.yml) runs once per cycle.

  Every push to a PR branch or main starts a full CI build. This script keeps
  tweaks LOCAL on one batch branch, lets you inspect them with a dry run that
  spends no CI, and pushes only when you run `ship`.

    .\scripts\batch.ps1 start [name]   # new branch batch/<date>-<name> from origin/main
    git commit -am "fix: <summary>"    # repeat for each small fix (no push = no build)
    .\scripts\batch.ps1 dryrun         # diff + the cheap CI gates, locally (~seconds)
    .\scripts\batch.ps1 dryrun -Full   # + unit tests and x86_64 APK installed on the emulator
    .\scripts\batch.ps1 ship           # ONE push + one PR = one CI run for the whole batch
#>
param(
    [Parameter(Position = 0)][ValidateSet('start', 'dryrun', 'ship', 'status')][string]$Cmd = 'status',
    [Parameter(Position = 1)][string]$Name = 'fixes',
    [switch]$Full
)
$ErrorActionPreference = 'Stop'
Set-Location (git rev-parse --show-toplevel)
$Adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'

function Step($t) { Write-Host "`n== $t" -ForegroundColor Cyan }
function Run($label, [scriptblock]$b) {
    Write-Host "-> $label" -NoNewline
    $ErrorActionPreference = 'Continue'   # PS 5.1 treats native stderr as an error under 'Stop'
    $out = & $b 2>&1; $ok = $LASTEXITCODE -eq 0
    if ($ok) { Write-Host '  PASS' -ForegroundColor Green } else { Write-Host '  FAIL' -ForegroundColor Red; $out | Select-Object -Last 15 | Write-Host }
    return $ok
}

function Show-Batch {
    git fetch --quiet origin main
    $branch = git branch --show-current
    Step "Batch '$branch' vs origin/main"
    git log --oneline origin/main..HEAD
    $base = git merge-base origin/main HEAD
    git diff --stat $base HEAD
    $dirty = git status --porcelain --untracked-files=no
    if ($dirty) { Write-Host "Uncommitted (not in the batch yet):" -ForegroundColor Yellow; $dirty }
}

switch ($Cmd) {
    'start' {
        git fetch --quiet origin main
        $b = "batch/$(Get-Date -Format yyyy-MM-dd)-$Name"
        git switch -c $b origin/main
        Write-Host "On $b. Commit fixes freely; nothing builds until 'ship'."
    }
    'status' { Show-Batch }
    'dryrun' {
        Show-Batch
        Step 'Cheap CI gates (same scripts as .github/workflows, run locally)'
        $results = @(
            (Run 'ZP-01..06 zero-placeholder gate' { python scripts/verify_zp_gate.py }),
            (Run 'Macro gate (G-07/G-10)'          { python scripts/verify_macro_gate.py }),
            (Run 'PR gatekeeper self-test'         { python scripts/verify_pr_gatekeeper.py --self-test }),
            (Run 'Ontology artifact up to date'    { python scripts/build_ontology.py --check }),
            (Run 'Design tokens + keyboard schema' { python -c @"
import json, jsonschema
v = lambda s, d: list(jsonschema.Draft202012Validator(json.load(open(s))).iter_errors(json.load(open(d))))
e = v('docs/design-tokens.schema.json','docs/design-tokens.json') + v('docs/keyboard.schema.json','docs/keyboard-layout.json')
[print(x.json_path, x.message) for x in e]; raise SystemExit(1 if e else 0)
"@ }),
            (Run 'Hex docs (GRIMOIRE + SOUL monitor)' { python tools/check_hex_docs.py })
        )
        if ($Full) {
            Step 'Full: unit tests + emulator install (still no CI)'
            $results += Run 'Unit tests + x86_64 debug APK' { .\gradlew.bat :core:test testDebugUnitTest assembleDebug -PwithX86=true }
            $apk = Get-ChildItem app\build\outputs\apk\debug\*.apk -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($apk -and (& $Adb devices) -match 'emulator-\d+\s+device') {
                $results += Run "Install $($apk.Name) on emulator" { & $Adb -e install -r $apk.FullName }
            } else { Write-Host 'No running emulator or APK; skipped install.' -ForegroundColor Yellow }
        }
        $fail = ($results | Where-Object { -not $_ }).Count
        Step ("Dry run: {0} passed, {1} failed. Nothing was pushed." -f ($results.Count - $fail), $fail)
        if ($fail) { exit 1 }
    }
    'ship' {
        $branch = git branch --show-current
        if ($branch -notlike 'batch/*') { throw "Not on a batch/* branch ($branch)." }
        if (git status --porcelain --untracked-files=no) { throw 'Commit or stash changes first.' }
        Show-Batch
        if ((Read-Host "`nPush '$branch' and open ONE PR (uses one CI run)? [y/N]") -ne 'y') { Write-Host 'Not shipped.'; break }
        git push -u origin $branch
        gh pr create --base main --head $branch --fill
    }
}
