# AppFunctions checklist (Android 16 Pixel)

Use this after a change to the strike-back functions. The script is
[`scripts/appfunctions-check.sh`](../scripts/appfunctions-check.sh).

## Before you start

- An Android 16 (API 36) Pixel, USB debugging on, and `adb devices` shows it.
- The debug build is installed:
  `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
- The Lattice Edge keyboard is installed and enabled. It is needed for `stopCurrentRun` and for
the cloud switch check.

## 1. Opt-in on

1. Open Lattice Edge > Settings > Consent.
2. Turn on "Strike-back functions for system agents".
3. Run `scripts/appfunctions-check.sh`.
4. The list shows three IDs:
   - `dev.lattice.edge.defense.DefenseAppFunctions#blockAppFromAi`
   - `dev.lattice.edge.defense.DefenseAppFunctions#closeCloudAccess`
   - `dev.lattice.edge.defense.DefenseAppFunctions#stopCurrentRun`
5. Each call returns `"applied": true`, except `stopCurrentRun` when no run is open. That call
   returns `false` and says the keyboard has no run.

## 2. Check each effect

| Call | What to look for |
| --- | --- |
| `blockAppFromAi` | The Debug panel shows `defense` / `done:block-host`. In the blocked app, a text field makes the keyboard refuse: the drawer stays closed and no AI action runs. |
| `closeCloudAccess` | The Debug panel shows `done:close-cloud`. In the keyboard's Buffer tab, "Allow cloud everywhere" is off. A cloud run that was open stops. |
| `stopCurrentRun` | Start a refine in a text field, then run the script. The keyboard shows "Stopped: security action", and the Debug panel shows `done:stop-run`. |

The block uses `com.example.appfunctionscheck`. That package does not need to be installed; the
row only refuses it if an app with that name is ever focused. To remove it, open Settings >
Consent > "Apps blocked from AI" and tap Remove.

## 3. The Disabled error

1. Turn "Strike-back functions for system agents" off.
2. Run `scripts/appfunctions-check.sh --expect-disabled`.
3. Each call returns the message "Strike-back functions are off. Turn them on in Lattice Edge,
   Settings, Consent." as a Disabled error.
4. Check that nothing changed: the cloud switch is as it was, no block was added, no run stopped.

The system may still list the three functions while the opt-in is off. That is expected: the
platform can see them, but the app refuses every call.

## 4. Clean up

Turn the opt-in off when the check is done. `closeCloudAccess` turns cloud access off, so turn it
back on if you use it. A block row is harmless, but remove any real app you blocked while testing:
do not test with an app that holds real text.

## What can fail

- `cmd: Can't find service: app_function`: the device is not Android 16, or the build is too old.
- `Function not found`: the installed APK is older than the code. Reinstall the debug build.
- A call works while the opt-in is off: the gate regressed. Do not ship.
