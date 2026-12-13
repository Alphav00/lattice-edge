#!/usr/bin/env bash
# Checks the three strike-back AppFunctions on an Android 16+ Pixel.
#
#   scripts/appfunctions-check.sh                    # opt-in is on: expect the calls to run
#   scripts/appfunctions-check.sh --expect-disabled  # opt-in is off: expect the Disabled error
#
# The app must be installed. The script never changes the opt-in for you.
set -euo pipefail

PKG="dev.lattice.edge"
HOST="com.example.appfunctionscheck"
SERVICE="dev.lattice.edge.defense.DefenseAppFunctions"

expect_disabled=0
for arg in "$@"; do
  case "$arg" in
    --expect-disabled) expect_disabled=1 ;;
    -h|--help) sed -n '2,8p' "$0"; exit 0 ;;
    *) echo "Unknown option: $arg" >&2; exit 2 ;;
  esac
done

command -v adb >/dev/null || { echo "adb is not on PATH."; exit 2; }
adb get-state >/dev/null 2>&1 || { echo "No device. Turn on USB debugging and connect the Pixel."; exit 2; }

sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if [ -z "$sdk" ] || [ "$sdk" -lt 36 ]; then
  echo "Need Android 16 (API 36) or later. This device is API ${sdk:-unknown}."
  exit 2
fi
adb shell cmd app_function help >/dev/null 2>&1 || {
  echo "The app_function service is not on this device."
  exit 2
}

echo "== Registered functions =="
list=$(adb shell cmd app_function list-app-functions --package "$PKG")
echo "$list"
for name in blockAppFromAi closeCloudAccess stopCurrentRun; do
  echo "$list" | grep -q "$name" || { echo "Missing function: $name"; exit 1; }
done

call() {
  local name="$1" params="$2"
  echo
  echo "== $name =="
  adb shell cmd app_function execute-app-function \
    --package "$PKG" \
    --function "$SERVICE#$name" \
    --parameters "$params"
}

if [ "$expect_disabled" -eq 1 ]; then
  for name in blockAppFromAi closeCloudAccess stopCurrentRun; do
    # A valid parameter, so the platform's own check cannot hide the app's Disabled error.
    if [ "$name" = blockAppFromAi ]; then
      params="{\"hostPackage\":\"$HOST\"}"
    else
      params='{}'
    fi
    out=$(call "$name" "$params" 2>&1) || true
    echo "$out"
    if ! echo "$out" | grep -qi "disabled"; then
      echo "FAIL: $name did not return the Disabled error."
      exit 1
    fi
  done
  echo
  echo "PASS: the opt-in is off and all three calls are Disabled."
  exit 0
fi

call blockAppFromAi "{\"hostPackage\":\"$HOST\"}"
call closeCloudAccess '{}'
call stopCurrentRun '{}'

echo
echo "Read each result: applied is true, except stopCurrentRun when no run is open."
echo "Debug panel: defense done:block-host, done:close-cloud, done:stop-run."
